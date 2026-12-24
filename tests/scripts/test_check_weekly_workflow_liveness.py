"""Tests for scripts/ci/check_weekly_workflow_liveness.py (#8498)."""

from __future__ import annotations

import datetime as dt
import importlib.util
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "check_weekly_workflow_liveness",
    ROOT / "scripts/ci/check_weekly_workflow_liveness.py",
)
liveness = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(liveness)


class CheckWeeklyWorkflowLivenessTest(unittest.TestCase):
    def test_all_tracked_weekly_workflows_declare_schedule_crons(self) -> None:
        wf_dir = ROOT / ".github" / "workflows"
        for wf in liveness.WEEKLY_WORKFLOWS:
            crons = liveness.workflow_crons(wf_dir / wf)
            self.assertTrue(crons, f"{wf} must declare an on.schedule cron trigger")
        self.assertIn("upstream-watch.yml", liveness.WEEKLY_WORKFLOWS)
        self.assertIn("mutation-weekly.yml", liveness.WEEKLY_WORKFLOWS)

    def test_detects_stale_missing_schedule_never_run_and_fetch_error(self) -> None:
        now = dt.datetime(2026, 12, 24, 22, 0, tzinfo=dt.timezone.utc)
        with tempfile.TemporaryDirectory() as tmp:
            wf_dir = Path(tmp)
            for name in ("fresh.yml", "stale.yml", "never.yml", "err.yml"):
                (wf_dir / name).write_text(
                    "name: Test\non:\n  schedule:\n    - cron: '15 9 * * 1'\n",
                    encoding="utf-8",
                )
            (wf_dir / "manual.yml").write_text(
                "name: Manual\non:\n  workflow_dispatch:\njobs:\n  demo:\n    steps:\n      - run: echo 'cron: 0 0 * * *'\n",
                encoding="utf-8",
            )
            (wf_dir / "bad_ts.yml").write_text(
                "name: BadTs\non:\n  schedule:\n    - cron: \"30 2 * * 0\" # weekly\n",
                encoding="utf-8",
            )

            def fake_fetch(_repo: str, wf: str):
                if wf == "err.yml":
                    raise subprocess.CalledProcessError(1, "gh")
                if wf == "never.yml":
                    return None
                if wf == "bad_ts.yml":
                    return {
                        "createdAt": "not-a-timestamp",
                        "event": "schedule",
                        "conclusion": "success",
                    }
                if wf == "stale.yml":
                    return {
                        "createdAt": "2026-10-25T07:47:37Z",
                        "event": "schedule",
                        "conclusion": "failure",
                    }
                return {
                    "createdAt": "2026-12-21T18:52:43Z",
                    "event": "schedule",
                    "conclusion": "success",
                }

            findings = liveness.check_workflows(
                ("fresh.yml", "stale.yml", "never.yml", "err.yml", "manual.yml", "bad_ts.yml"),
                max_age_days=14,
                workflows_dir=wf_dir,
                now=now,
                fetch_latest=fake_fetch,
            )
        joined = "\n".join(findings)
        self.assertNotIn("fresh.yml", joined)
        self.assertIn("stale.yml: last scheduled run 2026-10-25T07:47:37Z", joined)
        self.assertIn("never.yml: no scheduled runs", joined)
        self.assertIn("err.yml: gh run list failed", joined)
        self.assertIn("manual.yml: missing on.schedule cron trigger", joined)
        self.assertIn("bad_ts.yml: malformed createdAt timestamp", joined)
        md = liveness.format_report(findings)
        self.assertTrue(md.startswith("### Weekly workflow liveness: stale\n"))
        self.assertEqual("### Weekly workflow liveness: ok\n", liveness.format_report([]))

    def test_returns_empty_when_all_weekly_workflows_are_fresh(self) -> None:
        now = dt.datetime(2026, 12, 24, 22, 0)
        findings = liveness.check_workflows(
            ("upstream-watch.yml", "mutation-weekly.yml"),
            max_age_days=14,
            now=now,
            fetch_latest=lambda _r, _w: {
                "createdAt": "2026-12-21T18:52:43Z",
                "event": "schedule",
                "conclusion": "success",
            },
        )
        self.assertEqual([], findings)


if __name__ == "__main__":
    unittest.main()
