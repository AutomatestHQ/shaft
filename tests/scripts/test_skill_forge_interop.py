#!/usr/bin/env python3
"""Unit tests for scripts/ci/skill_forge_interop.py."""

from __future__ import annotations

import hashlib
import json
import os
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

    def test_compute_skills_lock_v2_hash_matches_reference_vectors(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            empty_dir = Path(tmp) / "empty"
            empty_dir.mkdir()
            self.assertEqual(
                skill_forge_interop.compute_skills_lock_v2_hash(empty_dir),
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            )

            single_dir = Path(tmp) / "single"
            single_dir.mkdir()
            (single_dir / "SKILL.md").write_bytes(b"# hi\r\n")
            (single_dir / "metadata.json").write_text("{}", encoding="utf-8")
            self.assertEqual(
                skill_forge_interop.compute_skills_lock_v2_hash(single_dir),
                "93c36952d8843b33e68ae970ebabcc03e1687c9bb0dd1ecaf357060318952f55",
            )

            multi_dir = Path(tmp) / "multi"
            (multi_dir / "docs").mkdir(parents=True)
            (multi_dir / "docs" / "b.md").write_bytes(b"b\n")
            (multi_dir / "SKILL.md").write_bytes(b"a\r\n")
            self.assertEqual(
                skill_forge_interop.compute_skills_lock_v2_hash(multi_dir),
                "b22c4d22aa319d2924312fa18fcbfedc88fa89c74dbd8f298c683e1caf7b7f24",
            )

            nested_under_git = Path(tmp) / ".git" / "skill"
            nested_under_git.mkdir(parents=True)
            (nested_under_git / "SKILL.md").write_bytes(b"# hi\r\n")
            outside = Path(tmp) / "outside.txt"
            outside.write_text("secret", encoding="utf-8")
            (nested_under_git / "escape.md").symlink_to(outside)
            self.assertEqual(
                skill_forge_interop.compute_skills_lock_v2_hash(nested_under_git),
                "93c36952d8843b33e68ae970ebabcc03e1687c9bb0dd1ecaf357060318952f55",
            )

    def test_export_wellknown_v2_cli_and_schema(self) -> None:
        proc = subprocess.run(
            [sys.executable, str(SCRIPT_PATH), "--export-wellknown-v2"],
            capture_output=True,
            text=True,
            check=True,
        )
        payload = json.loads(proc.stdout)
        self.assertEqual(
            payload["$schema"],
            "https://schemas.agentskills.io/discovery/0.2.0/schema.json",
        )
        self.assertEqual(len(payload["skills"]), 1)
        self.assertEqual(payload["skills"][0]["name"], "shaft-developer")
        self.assertTrue(payload["skills"][0]["digest"].startswith("sha256:"))
        self.assertEqual(len(payload["skills_lock_v2_computed_hash"]), 64)

    def test_compute_skills_lock_v2_hash_skips_fifo_without_blocking(self) -> None:
        if not hasattr(os, "mkfifo"):
            self.skipTest("mkfifo not available on this platform")
        with tempfile.TemporaryDirectory() as tmp:
            fifo_dir = Path(tmp) / "fifo-skill"
            fifo_dir.mkdir()
            (fifo_dir / "SKILL.md").write_bytes(b"# hi\r\n")
            os.mkfifo(fifo_dir / "blocking-pipe.md")
            self.assertEqual(
                skill_forge_interop.compute_skills_lock_v2_hash(fifo_dir),
                "93c36952d8843b33e68ae970ebabcc03e1687c9bb0dd1ecaf357060318952f55",
            )


if __name__ == "__main__":
    unittest.main()
