#!/usr/bin/env python3
"""
Flaky-test and hard-failure summary report (#7005).

Surefire reruns a failing test once
(-Dsurefire.rerunFailingTestsCount=1); a test that passes on retry is recorded
as <flakyFailure>/<flakyError>. Surface each one as a warning and in the step
summary instead of letting it go green silently, and also summarize hard
<failure>/<error> testcases plus corrupt XML files when a module test leg fails.
Exit 0: flakes are reported, not blocking; a test that fails every attempt
still fails the build in Maven.
"""
from __future__ import annotations

import sys
import xml.etree.ElementTree as ET  # nosec B405 - local build output only
from pathlib import Path


def _iter_valid_reports(report_dir: Path) -> list[ET.Element]:
    roots: list[ET.Element] = []
    for report in sorted(report_dir.glob("TEST-*.xml")):
        try:
            roots.append(ET.parse(report).getroot())  # nosec B314 - trusted local build output
        except ET.ParseError as exc:
            print(f"::warning title=Corrupt Surefire XML::{report.name}: {exc}")
    return roots


def flaky_tests(report_dir: Path) -> list[str]:
    return _flaky_from_roots(_iter_valid_reports(report_dir))


def failed_tests(report_dir: Path) -> list[str]:
    return _failed_from_roots(_iter_valid_reports(report_dir))


def _flaky_from_roots(roots: list[ET.Element]) -> list[str]:
    found: list[str] = []
    for root in roots:
        for case in root.iter("testcase"):
            if case.find("flakyFailure") is not None or case.find("flakyError") is not None:
                found.append(f"{case.get('classname')}#{case.get('name')}")
    return found


def _failed_from_roots(roots: list[ET.Element]) -> list[str]:
    failures: list[str] = []
    for root in roots:
        for case in root.iter("testcase"):
            node = case.find("failure")
            if node is None:
                node = case.find("error")
            if node is not None:
                raw_msg = node.get("message") or ""
                if not raw_msg and node.text:
                    lines = [ln.strip() for ln in node.text.splitlines() if ln.strip()]
                    raw_msg = lines[0] if lines else ""
                summary = " ".join(raw_msg.split())[:160]
                ident = f"{case.get('classname')}#{case.get('name')}"
                failures.append(f"{ident}: {summary}" if summary else ident)
    return failures


def render(module: str, flaky: list[str], hard_failures: list[str] | None = None) -> str:
    sections: list[str] = []
    if not flaky:
        sections.append(f"### Flaky tests ({module})\nNone: no test passed only on retry.\n")
    else:
        lines = [f"### Flaky tests ({module}): {len(flaky)} passed only on retry", ""]
        lines += [f"- `{name}`" for name in flaky]
        lines += ["", "Fix the test or tag it `quarantine` with an owner issue (#7005)."]
        sections.append("\n".join(lines) + "\n")
    if hard_failures:
        flines = [f"### Failed tests ({module}): {len(hard_failures)} failed after retry", ""]
        flines += [f"- `{entry}`" for entry in hard_failures]
        sections.append("\n".join(flines) + "\n")
    return "\n".join(sections)


def main(argv: list[str]) -> int:
    module = argv[1] if len(argv) > 1 else "."
    report_dir = Path(module, "target", "surefire-reports")
    roots = _iter_valid_reports(report_dir)
    flaky = _flaky_from_roots(roots)
    hard_failures = _failed_from_roots(roots)
    for name in flaky:
        print(f"::warning title=Flaky test::{name} passed only on retry ({module})")
    for failure in hard_failures:
        print(f"::error title=Failed test ({module})::{failure}")
    print(render(module, flaky, hard_failures), end="")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
