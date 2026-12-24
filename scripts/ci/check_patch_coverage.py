#!/usr/bin/env python3
"""One-command local patch-coverage pre-push gate (#8607).

Wraps ``scripts/ci/jacoco_diff_coverage.py`` for Java hunks and optionally
evaluates Cobertura/``coverage.py`` XML reports for Python hunks against
``git diff <base>...HEAD`` so ``codecov/patch`` shortfalls are caught locally
in <5s before pushing.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import xml.etree.ElementTree as ET  # nosec B405 - trusted local coverage output only.
from dataclasses import dataclass
from pathlib import Path
from typing import Any

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

import jacoco_diff_coverage as jdc  # noqa: E402

DEFAULT_THRESHOLD = 80.0
_HUNK_RE = re.compile(r"^@@ -\d+(?:,(\d+))? \+(\d+)(?:,(\d+))? @@")
_COND_COV_RE = re.compile(r"\((\d+)/(\d+)\)")


@dataclass(frozen=True)
class PatchMetrics:
    """Line + branch coverage totals across changed executable lines."""

    lines_covered: int = 0
    lines_missed: int = 0
    branches_covered: int = 0
    branches_missed: int = 0

    @property
    def covered(self) -> int:
        return self.lines_covered + self.branches_covered

    @property
    def total(self) -> int:
        return self.covered + self.lines_missed + self.branches_missed

    @property
    def coverage_pct(self) -> float:
        return 100.0 if self.total == 0 else (100.0 * self.covered / self.total)


def parse_diff_lines_for_ext(diff_text: str, suffix: str) -> dict[str, set[int]]:
    """Parse ``git diff -U0`` output into ``{rel_path: {added_or_modified_lines}}``."""
    changed: dict[str, set[int]] = {}
    current: str | None = None
    old_rem = 0
    new_rem = 0
    for line in diff_text.splitlines():
        if line.startswith("diff --git "):
            current = None
            old_rem = 0
            new_rem = 0
            continue
        if old_rem > 0 or new_rem > 0:
            if line.startswith("+") and new_rem > 0:
                new_rem -= 1
                continue
            if line.startswith("-") and old_rem > 0:
                old_rem -= 1
                continue
            if line.startswith(" ") and old_rem > 0 and new_rem > 0:
                old_rem -= 1
                new_rem -= 1
                continue
            if line.startswith("\\"):
                continue
            old_rem = 0
            new_rem = 0
        if line.startswith("+++ "):
            raw = line[4:].strip()
            rel = raw[2:] if raw.startswith("b/") else None
            current = rel if rel and rel.endswith(suffix) else None
            continue
        match = _HUNK_RE.match(line)
        if match:
            old_rem = int(match.group(1) if match.group(1) is not None else "1")
            start = int(match.group(2))
            new_rem = int(match.group(3) if match.group(3) is not None else "1")
            if current and new_rem > 0:
                changed.setdefault(current, set()).update(range(start, start + new_rem))
    return changed


def collect_diff_text(root: Path, base: str) -> str:
    """Compute unified ``-U0`` git diff text against ``base``."""
    if ".." in base:
        diff_text = jdc._git(root, "diff", "-U0", "--no-color", base)
    else:
        merge_base = (jdc._git(root, "merge-base", base, "HEAD") or "").strip()
        diff_text = jdc._git(root, "diff", "-U0", "--no-color", merge_base or base)
    if diff_text is None:
        raise RuntimeError(f"Unable to compute git diff against base ref {base!r}")
    return diff_text


def evaluate_jacoco_explicit(
    xml_path: Path,
    changed_java: dict[str, set[int]],
) -> tuple[PatchMetrics, list[dict[str, Any]]]:
    """Evaluate changed Java lines against an explicit JaCoCo XML report."""
    parsed = jdc.parse_jacoco_xml(xml_path)
    stats = jdc.BoundaryStats("java")
    uncovered: list[jdc.UncoveredLine] = []
    for rel_path, lines in sorted(changed_java.items()):
        parts = rel_path.split("/")
        if len(parts) < 5 or parts[1:4] != ["src", "main", "java"]:
            continue
        pkg_name = "/".join(parts[4:-1])
        src_name = parts[-1]
        jdc._accumulate_file_lines(
            rel_path, lines, parsed.get((pkg_name, src_name), {}), stats, uncovered
        )
    metrics = PatchMetrics(
        stats.lines_covered, stats.lines_missed, stats.branches_covered, stats.branches_missed
    )
    uncovered_dicts = [
        {"file": u.file, "line": u.line, "detail": u.detail()} for u in uncovered
    ]
    return metrics, uncovered_dicts


def evaluate_python_xml(
    xml_path: Path,
    changed_py: dict[str, set[int]],
) -> tuple[PatchMetrics, list[dict[str, Any]]]:
    """Evaluate changed Python lines against a Cobertura/``coverage.py`` XML report."""
    root_elem = ET.parse(xml_path).getroot()  # nosec B314 - trusted local build output.
    line_map: dict[str, dict[int, tuple[int, int, int]]] = {}
    for cls in root_elem.iter("class"):
        filename = (cls.get("filename") or "").replace("\\", "/").lstrip("./")
        entries = line_map.setdefault(filename, {})
        for line_elem in cls.findall("./lines/line"):
            nr = int(line_elem.get("number", "0"))
            hits = int(line_elem.get("hits", "0"))
            cb = mb = 0
            if line_elem.get("branch") == "true":
                cond = _COND_COV_RE.search(line_elem.get("condition-coverage") or "")
                if cond:
                    cb = int(cond.group(1))
                    mb = max(0, int(cond.group(2)) - cb)
            entries[nr] = (hits, cb, mb)

    lc = lm = bc = bm = 0
    uncovered: list[dict[str, Any]] = []
    for rel_path, lines in sorted(changed_py.items()):
        file_lines = line_map.get(rel_path) or line_map.get(rel_path.lstrip("./")) or {}
        for nr in sorted(lines):
            if nr not in file_lines:
                continue
            hits, cb, mb = file_lines[nr]
            if hits > 0:
                lc += 1
            else:
                lm += 1
            bc += cb
            bm += mb
            if hits == 0 or mb > 0:
                state = "covered" if hits > 0 else "missed"
                detail = (
                    f"line={state}, branches={cb}/{cb + mb} (missed={mb})"
                    if (cb + mb) > 0
                    else f"line={state}"
                )
                uncovered.append({"file": rel_path, "line": nr, "detail": detail})
    return PatchMetrics(lc, lm, bc, bm), uncovered


def evaluate_patch_coverage(
    root: Path,
    *,
    base: str = "origin/main",
    jacoco_xml: Path | None = None,
    python_xml: Path | None = None,
    threshold: float = DEFAULT_THRESHOLD,
    diff_text: str | None = None,
) -> dict[str, Any]:
    """Compute combined Java + optional Python patch coverage against ``threshold``."""
    uncovered: list[dict[str, Any]] = []
    missing_modules: list[str] = []
    below_threshold_boundaries: list[str] = []
    lc = lm = bc = bm = 0

    if jacoco_xml is not None:
        raw_diff = collect_diff_text(root, base) if diff_text is None else diff_text
        changed_java = parse_diff_lines_for_ext(raw_diff, ".java")
        jm, j_unc = evaluate_jacoco_explicit(jacoco_xml, changed_java)
        lc, lm, bc, bm = jm.lines_covered, jm.lines_missed, jm.branches_covered, jm.branches_missed
        uncovered.extend(j_unc)
    elif diff_text is None:
        report = jdc.evaluate_diff_coverage(root, base=base, threshold=threshold)
        missing_modules = list(report.missing_modules)
        below_threshold_boundaries = list(report.below_threshold_boundaries)
        for stats in report.boundaries.values():
            lc += stats.lines_covered
            lm += stats.lines_missed
            bc += stats.branches_covered
            bm += stats.branches_missed
        uncovered.extend(
            {"file": u.file, "line": u.line, "detail": u.detail()}
            for u in report.uncovered_lines
        )

    if python_xml is not None:
        raw_diff = collect_diff_text(root, base) if diff_text is None else diff_text
        changed_py = parse_diff_lines_for_ext(raw_diff, ".py")
        pm, p_unc = evaluate_python_xml(python_xml, changed_py)
        lc += pm.lines_covered
        lm += pm.lines_missed
        bc += pm.branches_covered
        bm += pm.branches_missed
        uncovered.extend(p_unc)

    metrics = PatchMetrics(lc, lm, bc, bm)
    passed = (
        not missing_modules
        and not below_threshold_boundaries
        and (metrics.total == 0 or metrics.coverage_pct >= threshold)
    )
    return {
        "threshold": float(threshold),
        "passed": passed,
        "coveragePct": round(metrics.coverage_pct, 2),
        "covered": metrics.covered,
        "total": metrics.total,
        "linesCovered": metrics.lines_covered,
        "linesMissed": metrics.lines_missed,
        "branchesCovered": metrics.branches_covered,
        "branchesMissed": metrics.branches_missed,
        "missingModules": missing_modules,
        "belowThresholdBoundaries": below_threshold_boundaries,
        "uncoveredLines": uncovered,
    }


def main(argv: list[str] | None = None) -> int:
    """CLI entrypoint for local patch-coverage verification."""
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=Path.cwd(), help="Repository root")
    parser.add_argument("--base", default="origin/main", help="Git base ref (default: origin/main)")
    parser.add_argument("--jacoco", type=Path, default=None, help="Explicit JaCoCo XML report path")
    parser.add_argument("--python-xml", type=Path, default=None, help="Optional coverage.py Cobertura XML path")
    parser.add_argument("--threshold", type=float, default=DEFAULT_THRESHOLD, help="Minimum patch coverage %%")
    parser.add_argument("--json", action="store_true", dest="as_json", help="Emit JSON output")
    args = parser.parse_args(argv)

    try:
        result = evaluate_patch_coverage(
            args.root.resolve(),
            base=args.base,
            jacoco_xml=args.jacoco,
            python_xml=args.python_xml,
            threshold=args.threshold,
        )
    except (RuntimeError, OSError, ET.ParseError) as exc:
        print(f"patch-coverage: {exc}", file=sys.stderr)
        return 2

    if args.as_json:
        print(json.dumps(result, indent=2))
    else:
        status = "PASS" if result["passed"] else "FAIL"
        print(
            f"patch-coverage {status}: {result['coveragePct']:.2f}% "
            f"({result['covered']}/{result['total']}; "
            f"lines={result['linesCovered']}/{result['linesCovered'] + result['linesMissed']}, "
            f"branches={result['branchesCovered']}/{result['branchesCovered'] + result['branchesMissed']}) "
            f"target={result['threshold']:.2f}%"
        )
        for mod in result["missingModules"]:
            print(f"  missing JaCoCo report for module: {mod}", file=sys.stderr)
        for boundary in result["belowThresholdBoundaries"]:
            print(f"  boundary below threshold: {boundary}", file=sys.stderr)
        for item in result["uncoveredLines"]:
            print(f"  uncovered {item['file']}:{item['line']} ({item['detail']})")

    if result["missingModules"]:
        return 2
    return 0 if result["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
