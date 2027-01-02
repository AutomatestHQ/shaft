#!/usr/bin/env python3
"""SpotBugs + FindSecBugs nightly trend and SARIF category stamper (#6999).

Counts BugInstances per module from every ``<module>/target/spotbugsXml.xml``
and compares them with ``.github/spotbugs-baseline.json``. Exit 2 (regression)
lets the nightly open or update one ``ci-spotbugs`` issue; ``--write`` lowers
the baseline after fixes. ``--prepare-sarif DIR`` copies each module's
``spotbugsSarif.json`` into ``DIR/<module>.sarif`` with a distinct per-module
``automationDetails.id`` (``spotbugs/<module>/``) so GitHub Code Scanning does
not reject multi-module uploads for sharing one category. Prints a markdown
report.
"""
from __future__ import annotations

import argparse
import json
import sys
import xml.etree.ElementTree as ET  # nosec B405 - local build output only
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BASELINE = ROOT / ".github/spotbugs-baseline.json"


def module_counts(root: Path) -> dict[str, int]:
    counts: dict[str, int] = {}
    for report in sorted(root.glob("*/target/spotbugsXml.xml")):
        tree = ET.parse(report)  # nosec B314 - trusted local build output
        counts[report.parent.parent.name] = len(tree.getroot().findall("BugInstance"))
    return counts


def regressions(current: dict[str, int], baseline: dict[str, int]) -> list[str]:
    return sorted(f"{m}: {n} > baseline {baseline.get(m, 0)}"
                  for m, n in current.items() if n > baseline.get(m, 0))


def prepare_sarif(root: Path, output_dir: Path) -> list[Path]:
    """Copy per-module SARIF files into ``output_dir`` with unique per-module categories."""
    output_dir.mkdir(parents=True, exist_ok=True)
    written: list[Path] = []
    for report in sorted(root.glob("*/target/spotbugsSarif.json")):
        module = report.parent.parent.name
        payload = json.loads(report.read_text(encoding="utf-8"))
        runs = payload.get("runs")
        if isinstance(runs, list):
            for idx, run in enumerate(runs):
                if isinstance(run, dict):
                    suffix = f"/{idx}" if idx > 0 else ""
                    run["automationDetails"] = {"id": f"spotbugs/{module}{suffix}/"}
        dest = output_dir / f"{module}.sarif"
        dest.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")
        written.append(dest)
    return written


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument("--write", action="store_true")
    parser.add_argument("--prepare-sarif", type=Path, default=None)
    args = parser.parse_args(argv)
    if args.prepare_sarif is not None:
        written = prepare_sarif(args.root, args.prepare_sarif)
        print(f"Prepared {len(written)} per-module SARIF files in {args.prepare_sarif}")
        return 0
    current = module_counts(args.root)
    if args.write:
        BASELINE.write_text(json.dumps(current, indent=2, sort_keys=True) + "\n", encoding="utf-8")
        return 0
    baseline = json.loads(BASELINE.read_text(encoding="utf-8"))
    print("## SpotBugs + FindSecBugs (nightly)\n\n| Module | Findings | Baseline |\n| --- | --- | --- |")
    for module in sorted(current):
        print(f"| {module} | {current[module]} | {baseline.get(module, 0)} |")
    failures = regressions(current, baseline)
    if failures:
        print("\n**Regressions:**\n" + "\n".join(f"- {line}" for line in failures))
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
