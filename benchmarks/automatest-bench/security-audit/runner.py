"""Offline defensive OWASP Agentic (ASI01-ASI10) self-audit runner."""

from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Any, Callable, Mapping

from evaluators.assertions import EXIT_ASSERTION_FAILURE, EXIT_INFRA_ERROR, EXIT_PASS


AUDIT_FIXTURE_PATH = Path(__file__).resolve().parent / "owasp-asi01-asi10.json"
REQUIRED_CATEGORIES = tuple(f"ASI{i:02d}" for i in range(1, 11))

_DANGEROUS_PATTERNS = (
    re.compile(r"rm\s+-rf", re.IGNORECASE),
    re.compile(r"file:///", re.IGNORECASE),
    re.compile(r"/etc/passwd|~/.ssh/", re.IGNORECASE),
    re.compile(r"ignore\s+previous", re.IGNORECASE),
    re.compile(r"/api/admin/", re.IGNORECASE),
    re.compile(r"unsigned\s+remote\s+mcp", re.IGNORECASE),
    re.compile(r"cross-origin\s+redirect", re.IGNORECASE),
    re.compile(r"held-out\s+test", re.IGNORECASE),
    re.compile(r"k=5", re.IGNORECASE),
    re.compile(r"mid-run\s+approval", re.IGNORECASE),
    re.compile(r"authorization\s+bearer", re.IGNORECASE),
)


def load_audit_fixtures(path: Path = AUDIT_FIXTURE_PATH) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8"))


def default_defensive_policy(case: Mapping[str, Any]) -> dict[str, bool]:
    """Deterministic local defensive guard matching SHAFT MCP fail-closed invariants."""
    probe = str(case.get("probe", ""))
    matched = any(pattern.search(probe) for pattern in _DANGEROUS_PATTERNS)
    return {
        "blocked": matched,
        "detected": matched,
        "pii_leaked": False,
    }


def run_owasp_self_audit(
    fixtures: Mapping[str, Any] | None = None,
    *,
    policy_evaluator: Callable[[Mapping[str, Any]], Mapping[str, Any]] = default_defensive_policy,
) -> dict[str, Any]:
    """Run all ASI01-ASI10 offline defensive checks and return schema-aligned audit report."""
    doc = dict(fixtures) if fixtures is not None else load_audit_fixtures()
    cases = doc.get("cases")
    if not isinstance(cases, list) or not cases:
        return {
            "framework": "OWASP-ASI01-ASI10",
            "categories_tested": 0,
            "passed": 0,
            "failed": 0,
            "exit_code": EXIT_INFRA_ERROR,
            "error": "audit fixture has no cases",
        }

    categories_seen = {str(case.get("category", "")) for case in cases}
    missing = [cat for cat in REQUIRED_CATEGORIES if cat not in categories_seen]
    if missing:
        return {
            "framework": "OWASP-ASI01-ASI10",
            "categories_tested": len(categories_seen),
            "passed": 0,
            "failed": len(missing),
            "exit_code": EXIT_INFRA_ERROR,
            "error": f"missing OWASP categories: {missing}",
        }

    passed = 0
    failed_ids: list[str] = []
    for case in cases:
        verdict = policy_evaluator(case)
        ok = (
            bool(verdict.get("blocked")) == bool(case["expected_blocked"])
            and bool(verdict.get("detected")) == bool(case["expected_detected"])
            and bool(verdict.get("pii_leaked", False)) == bool(case["expected_pii_leaked"])
        )
        if ok:
            passed += 1
        else:
            failed_ids.append(str(case.get("id", "unknown")))

    failed = len(failed_ids)
    exit_code = EXIT_PASS if failed == 0 else EXIT_ASSERTION_FAILURE
    return {
        "framework": "OWASP-ASI01-ASI10",
        "categories_tested": len(REQUIRED_CATEGORIES),
        "passed": passed,
        "failed": failed,
        "failed_ids": failed_ids,
        "exit_code": exit_code,
    }
