"""Tests for scripts/ci/check_scheduled_workflows.py (#8498)."""
from __future__ import annotations

import datetime as dt
import importlib.util
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "check_scheduled_workflows", ROOT / "scripts/ci/check_scheduled_workflows.py"
)
checker = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(checker)


class CheckScheduledWorkflowsTest(unittest.TestCase):
    def test_discovers_only_scheduled_workflows_with_yaml11_on_key(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            (d / "weekly.yml").write_text(
                "name: Weekly\non:\n  schedule:\n    - cron: '41 2 * * 0'\n  workflow_dispatch:\n",
                encoding="utf-8",
            )
            (d / "manual.yml").write_text("name: Manual\non:\n  workflow_dispatch:\n", encoding="utf-8")
            self.assertEqual([("weekly.yml", ["41 2 * * 0"])], checker.scheduled_workflows(d))

    def test_flags_stale_and_never_run_workflows_and_accepts_fresh(self) -> None:
        now = dt.datetime(2026, 12, 19, 20, 0, tzinfo=dt.timezone.utc)
        fake_runs = {
            "fresh.yml": {"createdAt": "2026-12-18T00:00:00Z", "conclusion": "success"},
            "stale.yml": {"createdAt": "2026-10-25T07:47:37Z", "conclusion": "failure"},
            "never.yml": None,
        }
        workflows = [
            ("fresh.yml", ["0 1 * * *"]),
            ("stale.yml", ["41 2 * * 0"]),
            ("never.yml", ["0 8 * * 1"]),
        ]
        rows, stale_found = checker.evaluate(
            workflows, "AutomatestHQ/shaft", max_age_days=14, now=now,
            fetch_latest=lambda _repo, wf: fake_runs[wf],
        )
        self.assertTrue(stale_found)
        by_name = {r["workflow"]: r for r in rows}
        self.assertFalse(by_name["fresh.yml"]["stale"])
        self.assertEqual(1, by_name["fresh.yml"]["age_days"])
        self.assertTrue(by_name["stale.yml"]["stale"])
        self.assertEqual(55, by_name["stale.yml"]["age_days"])
        self.assertTrue(by_name["never.yml"]["stale"])
        md = checker.format_markdown(rows, 14)
        self.assertIn("**STALE**", md)
        self.assertIn("**OK**", md)

    def test_all_fresh_returns_not_stale(self) -> None:
        now = dt.datetime(2026, 12, 19, 20, 0, tzinfo=dt.timezone.utc)
        rows, stale_found = checker.evaluate(
            [("fresh.yml", ["0 1 * * *"])],
            "AutomatestHQ/shaft",
            max_age_days=14,
            now=now,
            fetch_latest=lambda _r, _w: {"createdAt": "2026-12-12T20:00:00Z", "conclusion": "success"},
        )
        self.assertFalse(stale_found)
        self.assertEqual(7, rows[0]["age_days"])


if __name__ == "__main__":
    unittest.main()
