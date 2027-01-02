#!/usr/bin/env python3
"""Fail when a workflow test step can stay green on test failures (issue #6870).

shaft-engine's Surefire profile sets testFailureIgnore=true, and E2E steps use continue-on-error so reports
still publish. Either way the job only goes red if a later step asserts the results. This guard requires one.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

import yaml

try:
    from scripts.ci.shard_test_selector import (
        resolve_unit_test_selector,
        unselected_unit_test_classes,
    )
except ImportError:  # pragma: no cover - direct script invocation
    from shard_test_selector import (
        resolve_unit_test_selector,
        unselected_unit_test_classes,
    )

ROOT = Path(__file__).resolve().parents[2]
_MAVEN_TEST = re.compile(r"\bmvnw?\b[^\n]*\s(test|verify)\b")
_MAVEN_CMD = re.compile(r"\bmvnw?\b")
_QUOTED_SEGMENT = re.compile(r"'[^']*'|\"[^\"]*\"")
_COMMENT_START = re.compile(r"(?:^|[\s;])#")
_NON_WINDOWS_CONJUNCT = re.compile(
    r"^runner\.os\s*(?:==\s*'(?:linux|macos)'|!=\s*'windows')$"
)
_UNQUOTED_DOTTED_MAVEN_PROP = re.compile(r"(?:^|\s)(-D[A-Za-z0-9_-]+\.[A-Za-z0-9_.-]+(?:=[^\s;`|&]+)?)")
_MATRIX_KEY = re.compile(r"matrix\.([A-Za-z0-9_-]+)")
_GRADLE_TEST = re.compile(r"\bgradlew?\b[^\n]*\stest\b")
_ASSERTION = re.compile(
    r"post-test-report|testng-results\.xml|surefire-reports|failsafe-reports|TEST-\*\.xml|summary\.json"
)
# Steps that are deliberately non-gating; each entry is "workflow:job:step name".
ALLOWED: frozenset[str] = frozenset()


def ignores_failures(root: Path, run: str) -> bool:
    """Whether a Maven test command reaches a module whose Surefire config sets testFailureIgnore."""
    selected = re.search(r"-pl\s+(\S+)", run)
    modules = selected.group(1).split(",") if selected else ["."]
    for module in modules:
        pom = root / module.strip("'\"") / "pom.xml"
        if pom.is_file() and "<testFailureIgnore>true</testFailureIgnore>" in pom.read_text(encoding="utf-8"):
            return True
    return False


def _step_text(step: dict) -> str:
    return " ".join(str(step.get(key, "")) for key in ("uses", "run", "with"))


def job_findings(root: Path, workflow: str, job_name: str, steps: list) -> list[str]:
    """Findings for one job's steps."""
    findings = []
    for index, step in enumerate(steps):
        if not isinstance(step, dict):
            continue
        run = str(step.get("run") or "")
        runs_tests = bool(_MAVEN_TEST.search(run) or _GRADLE_TEST.search(run)) and "skipTests" not in run
        if not runs_tests:
            continue
        masked = step.get("continue-on-error") is True or (_MAVEN_TEST.search(run) and ignores_failures(root, run))
        if not masked or f"{workflow}:{job_name}:{step.get('name')}" in ALLOWED:
            continue
        later = " ".join(_step_text(item) for item in steps[index + 1:] if isinstance(item, dict))
        if not _ASSERTION.search(later):
            findings.append(f"{workflow}: job {job_name}, step {step.get('name')!r} can pass with failing tests; "
                            "add a later result assertion (e.g. ./.github/actions/post-test-report)")
    return findings




def _wired_script_test_modules(root: Path) -> set[str]:
    """Return all tests.scripts.test_* modules wired in workflows or harness_pr_gate.py."""
    wired: set[str] = set()
    wf_dir = root / ".github/workflows"
    if wf_dir.is_dir():
        for wf in sorted(wf_dir.glob("*.yml")):
            doc = yaml.safe_load(wf.read_text(encoding="utf-8")) or {}
            for job in (doc.get("jobs") or {}).values():
                if not isinstance(job, dict):
                    continue
                for step in job.get("steps") or []:
                    if isinstance(step, dict):
                        run_txt = str(step.get("run") or "")
                        wired.update(re.findall(r"tests\.scripts\.(test_[A-Za-z0-9_]+)", run_txt))
    gate_py = root / "scripts/ci/harness_pr_gate.py"
    if gate_py.is_file():
        wired.update(re.findall(r"tests\.scripts\.(test_[A-Za-z0-9_]+)", gate_py.read_text(encoding="utf-8")))
    return wired


def pr_gate_path_filter_findings(root: Path = ROOT) -> list[str]:
    """Assert every literal tests/scripts/test_*.py in pr-gate.yml paths-filter exists and is wired."""
    pr_gate = root / ".github/workflows/pr-gate.yml"
    if not pr_gate.is_file():
        return []
    doc = yaml.safe_load(pr_gate.read_text(encoding="utf-8")) or {}
    changes_steps = ((doc.get("jobs") or {}).get("changes") or {}).get("steps") or []
    filters_raw = ""
    for step in changes_steps:
        if isinstance(step, dict) and step.get("id") == "filter":
            filters_raw = str((step.get("with") or {}).get("filters") or "")
            break
    if not filters_raw:
        return []
    filters_doc = yaml.safe_load(filters_raw) or {}
    wired = _wired_script_test_modules(root)
    findings: list[str] = []
    seen: set[str] = set()
    for group_patterns in filters_doc.values():
        if not isinstance(group_patterns, list):
            continue
        for pat in group_patterns:
            s = str(pat).strip()
            if not s.startswith("tests/scripts/test_") or not s.endswith(".py") or "*" in s or "?" in s:
                continue
            if s in seen:
                continue
            seen.add(s)
            if not (root / s).is_file():
                findings.append(f"pr-gate.yml: paths-filter references non-existent test {s!r}")
                continue
            if Path(s).stem not in wired:
                findings.append(f"pr-gate.yml: paths-filter test {s!r} is not wired to any CI runner or harness check")
    return findings

def _job_may_run_on_windows(job: dict) -> bool:
    """Whether a workflow job can execute on a Windows runner (default shell: pwsh)."""
    runs_on = job.get("runs-on")
    runs_on_text = str(runs_on or "").lower()
    if "windows" in runs_on_text:
        return True
    key_match = _MATRIX_KEY.search(runs_on_text)
    if not key_match:
        return False
    matrix = (job.get("strategy") or {}).get("matrix") or {}
    if not isinstance(matrix, dict):
        return True
    include_items = matrix.get("include")
    if isinstance(include_items, list) and any("windows" in str(item).lower() for item in include_items):
        return True
    os_values = matrix.get(key_match.group(1))
    if isinstance(os_values, list):
        return any("windows" in str(item).lower() for item in os_values)
    return True


def _strip_outer_parens(expr: str) -> str:
    s = expr.strip()
    while s.startswith("(") and s.endswith(")"):
        depth = 0
        in_quote = False
        wraps = True
        for idx, ch in enumerate(s):
            if ch == "'":
                in_quote = not in_quote
            elif not in_quote:
                depth += 1 if ch == "(" else (-1 if ch == ")" else 0)
                if depth == 0 and idx < len(s) - 1:
                    wraps = False
                    break
        if not wraps or depth != 0:
            break
        s = s[1:-1].strip()
    return s


def _split_top_level_and(expr: str) -> list[str]:
    parts: list[str] = []
    depth = 0
    in_quote = False
    start = 0
    idx = 0
    while idx < len(expr):
        ch = expr[idx]
        if ch == "'":
            in_quote = not in_quote
        elif not in_quote:
            if ch == "(":
                depth += 1
            elif ch == ")":
                depth -= 1
            elif depth == 0 and expr[idx:idx + 2] == "&&":
                parts.append(expr[start:idx])
                idx += 2
                start = idx
                continue
        idx += 1
    parts.append(expr[start:])
    return parts


def _step_excludes_windows(step_if: str) -> bool:
    """Whether a step `if:` expression restricts execution strictly to non-Windows runners."""
    normalized = step_if.strip()
    if normalized.startswith("${{") and normalized.endswith("}}"):
        normalized = normalized[3:-2].strip()
    normalized = _strip_outer_parens(normalized.replace('"', "'").lower())
    if "||" in normalized:
        return False
    return any(
        _NON_WINDOWS_CONJUNCT.fullmatch(_strip_outer_parens(part)) is not None
        for part in _split_top_level_and(normalized)
    )


def windows_powershell_maven_property_findings(
    workflow: str,
    job_name: str,
    job: dict,
    workflow_defaults: dict | None = None,
) -> list[str]:
    """Fail when a Windows/matrix PowerShell Maven step has unquoted dotted -D flags (issue #8885).

    PowerShell splits unquoted `-Dfoo.bar=true` into `-Dfoo` and `.bar=true`, causing Maven to
    fail with `Unknown lifecycle phase ".bar=true"`.
    """
    if not _job_may_run_on_windows(job):
        return []
    wf_shell = str(((workflow_defaults or {}).get("run") or {}).get("shell") or "").strip().lower()
    default_shell = str(((job.get("defaults") or {}).get("run") or {}).get("shell") or wf_shell).strip().lower()
    findings: list[str] = []
    for step in job.get("steps") or []:
        if not isinstance(step, dict):
            continue
        shell = str(step.get("shell") or default_shell).strip().lower()
        if shell and shell not in ("pwsh", "powershell"):
            continue
        if _step_excludes_windows(str(step.get("if") or "")):
            continue
        run = str(step.get("run") or "")
        if not _MAVEN_CMD.search(run):
            continue
        # Join PowerShell backtick / backslash line continuations so multiline mvn invocations stay intact.
        logical_lines: list[str] = []
        buf = ""
        for raw_line in run.splitlines():
            stripped_quotes = _QUOTED_SEGMENT.sub("_", raw_line)
            code_part = _COMMENT_START.split(stripped_quotes, maxsplit=1)[0].rstrip()
            if code_part.endswith(("`", "\\")):
                buf += code_part[:-1] + " "
            else:
                logical_lines.append(buf + code_part)
                buf = ""
        if buf:
            logical_lines.append(buf)
        bad_flags: list[str] = []
        for line in logical_lines:
            if not _MAVEN_CMD.search(line):
                continue
            bad_flags.extend(_UNQUOTED_DOTTED_MAVEN_PROP.findall(line))
        if bad_flags:
            findings.append(
                f"{workflow}: job {job_name}, step {step.get('name')!r} passes unquoted dotted Maven "
                f"-D flags to PowerShell ({', '.join(bad_flags)}); single-quote each flag"
            )
    return findings


def _check_pr_gate_selector_source(root: Path, run: str) -> list[str]:
    test_root = root / "shaft-engine/src/test/java"
    scope_match = re.search(r"--scope-file(?:\s+|=)([^\s)]+)", run)
    root_match = re.search(r"--test-root(?:\s+|=)([^\s)]+)", run)
    if scope_match and root_match:
        scope_path = root / scope_match.group(1).strip("'\"")
        if not scope_path.is_file():
            return [
                f"pr-gate.yml: 'Run shaft-engine unit tests' references missing --scope-file {scope_match.group(1)!r}"
            ]
        resolved_root = root / root_match.group(1).strip("'\"")
        if resolved_root.is_dir() and test_root.is_dir():
            selector = resolve_unit_test_selector(scope_path, resolved_root)
            missing = unselected_unit_test_classes(selector, test_root)
            if missing:
                return [
                    "pr-gate.yml: 'Run shaft-engine unit tests' resolved selector omits shardable unit tests: "
                    + ", ".join(missing)
                ]
        return []
    selector_match = re.search(r"'(-Dtest=[^']*)'", run)
    if selector_match is None:
        return [
            "pr-gate.yml: 'Run shaft-engine unit tests' is missing a --scope-file/--test-root pair "
            "or a single-quoted '-Dtest=...' selector (#8949, #8971)"
        ]
    if test_root.is_dir():
        missing = unselected_unit_test_classes(selector_match.group(1), test_root)
        if missing:
            return [
                "pr-gate.yml: 'Run shaft-engine unit tests' -Dtest selector omits shardable unit tests: "
                + ", ".join(missing)
            ]
    return []


def shaft_engine_selector_guard_findings(root: Path = ROOT) -> list[str]:
    """Fail closed when pr-gate.yml's shaft-engine unit-test selector drops its guard or omits tests (#8949, #8971)."""
    pr_gate = root / ".github/workflows/pr-gate.yml"
    if not pr_gate.is_file():
        return []
    doc = yaml.safe_load(pr_gate.read_text(encoding="utf-8")) or {}
    unit_job = (doc.get("jobs") or {}).get("unit-tests")
    if not isinstance(unit_job, dict):
        return []
    step = next(
        (
            item
            for item in (unit_job.get("steps") or [])
            if isinstance(item, dict) and item.get("name") == "Run shaft-engine unit tests"
        ),
        None,
    )
    if step is None:
        return []
    run = str(step.get("run") or "")
    findings: list[str] = []
    if re.search(r"--verify-test-root(?:\s+|=)shaft-engine/src/test/java(?:\s|[\"')]|$)", run) is None:
        findings.append(
            "pr-gate.yml: 'Run shaft-engine unit tests' must pass "
            "--verify-test-root shaft-engine/src/test/java to scripts/ci/shard_test_selector.py "
            "so omitted *UnitTest.java files fail closed (#8949)"
        )
    if re.search(r'-Dtest=["\']?\$\(', run) or 'SHARD_TESTS="$(python3 scripts/ci/shard_test_selector.py' not in run:
        findings.append(
            "pr-gate.yml: 'Run shaft-engine unit tests' must capture shard_test_selector.py output "
            "in a shell variable before invoking Maven so bash set -e does not swallow selector failures (#8949)"
        )
    findings.extend(_check_pr_gate_selector_source(root, run))
    return findings


def validate(root: Path = ROOT) -> list[str]:
    """Return every masked test step or unquoted Windows PowerShell Maven property across .github/workflows."""
    findings = []
    for path in sorted((root / ".github/workflows").glob("*.yml")):
        document = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
        workflow_defaults = document.get("defaults") if isinstance(document.get("defaults"), dict) else None
        for job_name, job in (document.get("jobs") or {}).items():
            if isinstance(job, dict):
                findings.extend(job_findings(root, path.name, job_name, job.get("steps") or []))
                findings.extend(
                    windows_powershell_maven_property_findings(path.name, job_name, job, workflow_defaults)
                )
    findings.extend(pr_gate_path_filter_findings(root))
    findings.extend(shaft_engine_selector_guard_findings(root))
    return findings


def main() -> int:
    """Exit 1 when any workflow test step can stay green on failures."""
    findings = validate()
    for finding in findings:
        print(f"::error::{finding}")
    if not findings:
        print("Workflow test gating OK: every masked test step has a later result assertion.")
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main())
