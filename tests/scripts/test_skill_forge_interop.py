#!/usr/bin/env python3
"""Unit tests for scripts/ci/skill_forge_interop.py."""

from __future__ import annotations

import hashlib
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from scripts.ci import skill_forge_interop  # noqa: E402

EXPECTED_CAPTURE_SCHEMA_SHA256 = (
    "fce759b019f169d5e6bf024033db2d73dbc10c9a227c3119fec64573453c4213"
)
SCRIPT_PATH = REPO_ROOT / "scripts/ci/skill_forge_interop.py"


class SkillForgeInteropTests(unittest.TestCase):
    def test_export_catalog_router_and_specialists(self) -> None:
        catalog = skill_forge_interop.export_catalog(REPO_ROOT)
        self.assertEqual(catalog["schema"], "SkillForgeCatalogInteropV1")
        self.assertEqual(catalog["chaos_uri_prefix"], "chaos://shaft/shaft-skills/")

        router = catalog["router"]
        self.assertEqual(router["name"], "shaft-developer")
        self.assertEqual(router["bytes"], 872)
        self.assertTrue(router["l1_within_budget"])
        self.assertLessEqual(router["description_chars"], 160)
        self.assertTrue(router["l2_within_budget"])

        self.assertGreater(catalog["specialist_count"], 0)
        self.assertEqual(catalog["specialist_count"], len(catalog["specialists"]))
        self.assertTrue(catalog["routing_eval"]["available"])
        self.assertGreater(catalog["routing_eval"]["case_count"], 0)

    def test_eval_candidate_passing(self) -> None:
        candidate = {
            "id": "demo-skill",
            "description": "Use when verifying demo assertions and reporting results.",
            "risk_score": 10,
            "privacy_leak_score": 0,
            "decision": "adopt-pattern",
            "findings": [],
        }
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "candidate.json"
            path.write_text(json.dumps(candidate), encoding="utf-8")
            result = skill_forge_interop.eval_candidate(path, REPO_ROOT)
        self.assertEqual(result["status"], "pass")
        self.assertEqual(result["defects"], [])
        self.assertEqual(result["chaos_engine_actions"]["lint"], "pass")
        self.assertEqual(result["chaos_engine_actions"]["evolve"], "eligible")

    def test_eval_candidate_blocks_budget_risk_severity_and_privacy(self) -> None:
        candidate = {
            "id": "bad-skill",
            "description": "x" * 165,
            "risk_score": 75,
            "privacy_leak_score": 0.4,
            "decision": "adopt-code",
            "findings": [
                {"rule_id": "AST-99", "severity": "HIGH", "suppressed": False},
            ],
        }
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "candidate.json"
            path.write_text(json.dumps(candidate), encoding="utf-8")
            result = skill_forge_interop.eval_candidate(path, REPO_ROOT)
        self.assertEqual(result["status"], "reject")
        codes = {d["code"] for d in result["defects"]}
        self.assertGreaterEqual(
            codes,
            {"l1-budget", "risk-score-exceeded", "blocking-finding", "g2-privacy-leak"},
        )
        self.assertEqual(result["chaos_engine_actions"]["evolve"], "blocked")

    def test_export_capture_schema_sha256_parity(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp) / "session-1.2.schema.json"
            provenance = skill_forge_interop.export_capture_schema(dest, REPO_ROOT)
            self.assertEqual(provenance["sha256"], EXPECTED_CAPTURE_SCHEMA_SHA256)
            actual = hashlib.sha256(dest.read_bytes()).hexdigest()
            self.assertEqual(actual, EXPECTED_CAPTURE_SCHEMA_SHA256)
            src = REPO_ROOT / skill_forge_interop.CAPTURE_SCHEMA_REL
            self.assertEqual(dest.read_bytes(), src.read_bytes())

    def test_cli_export_catalog_and_schema(self) -> None:
        proc = subprocess.run(
            [sys.executable, str(SCRIPT_PATH), "--export-catalog-json"],
            capture_output=True,
            text=True,
            check=True,
        )
        parsed = json.loads(proc.stdout)
        self.assertEqual(parsed["router"]["bytes"], 872)

        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp) / "exported.schema.json"
            proc_schema = subprocess.run(
                [sys.executable, str(SCRIPT_PATH), "--export-capture-schema", str(dest)],
                capture_output=True,
                text=True,
                check=True,
            )
            prov = json.loads(proc_schema.stdout)
            self.assertEqual(prov["sha256"], EXPECTED_CAPTURE_SCHEMA_SHA256)
            self.assertTrue(dest.is_file())


if __name__ == "__main__":
    unittest.main()
