"""Tests for scripts/ci/codecov_status_gate.py (#6990 enforced coverage)."""
from __future__ import annotations

import importlib.util
import unittest
from pathlib import Path
import unittest.mock as mock

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("codecov_status_gate", ROOT / "scripts/ci/codecov_status_gate.py")
gate = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(gate)


def run(name, conclusion, status="completed"):
    return {"name": name, "status": status, "conclusion": conclusion}


class CodecovStatusGateTest(unittest.TestCase):
    def test_red_patch_check_run_fails(self) -> None:
        states = gate.latest_states([run("codecov/patch", "failure"), run("codecov/project", "success")], [])
        self.assertEqual(("fail", ["codecov/patch"]), gate.verdict(states))

    def test_legacy_commit_status_is_read(self) -> None:
        states = gate.latest_states([], [{"context": "codecov/project", "state": "failure"},
                                         {"context": "codecov/project", "state": "success"}])
        self.assertEqual("fail", gate.verdict(states)[0])

    def test_absent_or_running_is_pending(self) -> None:
        self.assertEqual("pending", gate.verdict({})[0])
        self.assertEqual("pending", gate.verdict(gate.latest_states([run("codecov/patch", None, "in_progress")], []))[0])

    def test_settled_failure_blocks_and_absent_never_hangs(self) -> None:
        red = {"codecov/patch": "failure"}
        with mock.patch.object(gate, "fetch_snapshot", return_value=(red, (), {}, None)), mock.patch.object(gate.time, "sleep"):
            self.assertEqual(1, gate.main(["--repo", "o/r", "--sha", "x", "--settle", "0"]))
        with mock.patch.object(gate, "fetch_snapshot", return_value=({}, (), {}, None)), mock.patch.object(gate.time, "sleep"):
            self.assertEqual(0, gate.main(["--repo", "o/r", "--sha", "x", "--timeout", "0"]))

    def test_java_main_pr_fails_when_codecov_never_reports(self) -> None:
        with mock.patch.object(gate, "fetch_snapshot", return_value=({}, (), {}, None)), mock.patch.object(gate.time, "sleep"), \
                mock.patch.object(gate, "pr_changes_java_main", return_value=True):
            self.assertEqual(1, gate.main(["--repo", "o/r", "--sha", "x", "--pr", "7", "--timeout", "0"]))
        with mock.patch.object(gate, "fetch_snapshot", return_value=({"codecov/patch": "pending"}, (), {}, None)), \
                mock.patch.object(gate.time, "sleep"), mock.patch.object(gate, "pr_changes_java_main", return_value=False):
            self.assertEqual(0, gate.main(["--repo", "o/r", "--sha", "x", "--pr", "7", "--timeout", "0"]))

    def test_late_shard_upload_defers_stale_red_until_fresh_green(self) -> None:
        stale_ts = gate._parse_ts("2026-12-26T09:20:09Z")
        shard2_ts = gate._parse_ts("2026-12-26T09:28:49Z")
        fresh_ts = gate._parse_ts("2026-12-26T09:29:15Z")
        self.assertTrue(gate.is_stale(stale_ts, shard2_ts))
        self.assertFalse(gate.is_stale(gate._parse_ts("2026-12-26T09:28:20Z"), shard2_ts))
        self.assertFalse(gate.is_stale(fresh_ts, shard2_ts))
        self.assertEqual(
            shard2_ts,
            gate.latest_producer_completed_at([
                {"name": "Unit Tests (shaft-engine-shard-1)", "status": "completed", "completed_at": "2026-12-26T09:20:00Z"},
                {"name": "Unit Tests (shaft-engine-shard-2)", "status": "completed", "completed_at": "2026-12-26T09:28:49Z"},
                {"name": "CodeQL", "status": "completed", "completed_at": "2026-12-26T09:35:00Z"},
            ]),
        )
        # Fresh/in-progress codecov/project must not unmask a stale failing codecov/patch.
        per_ctx = gate.latest_codecov_timestamps(
            [
                {"name": "codecov/patch", "status": "completed", "conclusion": "failure", "completed_at": "2026-12-26T09:20:09Z"},
                {"name": "codecov/project", "status": "in_progress", "started_at": "2026-12-26T09:29:10Z"},
            ],
            [],
        )
        self.assertEqual(["codecov/patch"], gate.stale_contexts({"codecov/patch": "failure", "codecov/project": "pending"}, per_ctx, shard2_ts))
        snapshots = [
            ({"codecov/patch": "failure", "codecov/project": "success"}, ("sig1",), {"codecov/patch": stale_ts, "codecov/project": fresh_ts}, shard2_ts),
            ({"codecov/patch": "success", "codecov/project": "success"}, ("sig2",), {"codecov/patch": fresh_ts, "codecov/project": fresh_ts}, shard2_ts),
        ]
        with mock.patch.object(gate, "fetch_snapshot", side_effect=snapshots), mock.patch.object(gate.time, "sleep"):
            self.assertEqual(0, gate.main(["--repo", "o/r", "--sha", "x", "--settle", "0", "--timeout", "120"]))

    def test_stale_red_still_fails_at_deadline(self) -> None:
        stale_ts = gate._parse_ts("2026-12-26T09:20:09Z")
        shard2_ts = gate._parse_ts("2026-12-26T09:28:49Z")
        with mock.patch.object(
            gate, "fetch_snapshot", return_value=({"codecov/patch": "failure"}, ("sig1",), {"codecov/patch": stale_ts}, shard2_ts)
        ), mock.patch.object(gate.time, "sleep"):
            self.assertEqual(1, gate.main(["--repo", "o/r", "--sha", "x", "--settle", "0", "--timeout", "0"]))

    def test_stale_green_settles_after_late_shard_grace_without_full_timeout(self) -> None:
        stale_ts = gate._parse_ts("2026-12-30T23:06:46Z")
        shard_ts = gate._parse_ts("2026-12-30T23:08:27Z")
        snap = ({"codecov/patch": "success"}, ("sig-green",), {"codecov/patch": stale_ts}, shard_ts)
        # Boundary: started=0, poll1=0 (sets stale_pass_since=0), poll2=89 (< 90, loops), poll3=90 (>= 90, passes)
        ticks = iter([0.0, 0.0, 89.0, 90.0])
        with mock.patch.object(gate, "fetch_snapshot", return_value=snap) as fetch_mock, \
                mock.patch.object(gate.time, "monotonic", side_effect=ticks), \
                mock.patch.object(gate.time, "sleep"):
            rc = gate.main(["--repo", "o/r", "--sha", "x", "--timeout", "360", "--settle", "60", "--stale-pass-grace", "90"])
        self.assertEqual(0, rc)
        self.assertEqual(3, fetch_mock.call_count)

    def test_stale_green_that_flips_red_during_grace_still_fails(self) -> None:
        stale_ts = gate._parse_ts("2026-12-30T23:06:46Z")
        shard_ts = gate._parse_ts("2026-12-30T23:08:27Z")
        fresh_ts = gate._parse_ts("2026-12-30T23:08:40Z")
        snapshots = [
            ({"codecov/patch": "success"}, ("sig-green",), {"codecov/patch": stale_ts}, shard_ts),
            ({"codecov/patch": "failure"}, ("sig-red",), {"codecov/patch": fresh_ts}, shard_ts),
            ({"codecov/patch": "failure"}, ("sig-red",), {"codecov/patch": fresh_ts}, shard_ts),
        ]
        ticks = iter([0.0, 0.0, 15.0, 80.0])
        with mock.patch.object(gate, "fetch_snapshot", side_effect=snapshots), \
                mock.patch.object(gate.time, "monotonic", side_effect=ticks), \
                mock.patch.object(gate.time, "sleep"):
            rc = gate.main(["--repo", "o/r", "--sha", "x", "--timeout", "360", "--settle", "60", "--stale-pass-grace", "90"])
        self.assertEqual(1, rc)

    def test_advancing_producer_ts_and_signature_change_reset_stale_pass_grace(self) -> None:
        stale_ts = gate._parse_ts("2026-12-30T23:06:46Z")
        shard1_ts = gate._parse_ts("2026-12-30T23:08:27Z")
        shard2_ts = gate._parse_ts("2026-12-30T23:09:05Z")
        snapshots = [
            ({"codecov/patch": "success"}, ("sig1",), {"codecov/patch": stale_ts}, shard1_ts),
            # At t=40, shard2 completes -> resets stale_pass_since to 40
            ({"codecov/patch": "success"}, ("sig1",), {"codecov/patch": stale_ts}, shard2_ts),
            # At t=50 (only 10s since shard2), signature moves -> resets stale_pass_since to 50
            ({"codecov/patch": "success"}, ("sig2",), {"codecov/patch": stale_ts}, shard2_ts),
            # At t=80 (30s since sig2), pending context arrives -> resets stale_pass_since to None
            ({"codecov/patch": "success", "codecov/project": "pending"}, ("sig3",), {"codecov/patch": stale_ts, "codecov/project": None}, shard2_ts),
            # At t=90, both green stale -> starts grace at 90
            ({"codecov/patch": "success", "codecov/project": "success"}, ("sig4",), {"codecov/patch": stale_ts, "codecov/project": stale_ts}, shard2_ts),
            # At t=180 (90s since 90), passes!
            ({"codecov/patch": "success", "codecov/project": "success"}, ("sig4",), {"codecov/patch": stale_ts, "codecov/project": stale_ts}, shard2_ts),
        ]
        ticks = iter([0.0, 0.0, 40.0, 50.0, 80.0, 90.0, 180.0])
        with mock.patch.object(gate, "fetch_snapshot", side_effect=snapshots) as fetch_mock, \
                mock.patch.object(gate.time, "monotonic", side_effect=ticks), \
                mock.patch.object(gate.time, "sleep"):
            rc = gate.main(["--repo", "o/r", "--sha", "x", "--timeout", "360", "--settle", "60", "--stale-pass-grace", "90"])
        self.assertEqual(0, rc)
        self.assertEqual(6, fetch_mock.call_count)

    def test_producer_none_to_timestamp_resets_settle_and_fresh_green_waits_full_settle(self) -> None:
        t1 = gate._parse_ts("2026-12-30T23:08:00Z")
        t2 = gate._parse_ts("2026-12-30T23:08:30Z")
        snapshots = [
            # Poll 1: producer_ts is None, green at t=0
            ({"codecov/patch": "success"}, ("sig1",), {"codecov/patch": t1}, None),
            # Poll 2 at t=55: producer finishes at t2 (within 60s skew -> not stale, but None -> T2 resets stable_since to 55!)
            ({"codecov/patch": "success"}, ("sig1",), {"codecov/patch": t1}, t2),
            # Poll 3 at t=114 (59s since 55 < settle 60): must NOT pass yet
            ({"codecov/patch": "success"}, ("sig1",), {"codecov/patch": t1}, t2),
            # Poll 4 at t=115 (60s since 55): passes!
            ({"codecov/patch": "success"}, ("sig1",), {"codecov/patch": t1}, t2),
        ]
        ticks = iter([0.0, 0.0, 55.0, 114.0, 115.0])
        with mock.patch.object(gate, "fetch_snapshot", side_effect=snapshots) as fetch_mock, \
                mock.patch.object(gate.time, "monotonic", side_effect=ticks), \
                mock.patch.object(gate.time, "sleep"):
            rc = gate.main(["--repo", "o/r", "--sha", "x", "--timeout", "360", "--settle", "60", "--stale-pass-grace", "90"])
        self.assertEqual(0, rc)
        self.assertEqual(4, fetch_mock.call_count)

    def test_invalid_negative_or_zero_cli_flags_are_rejected(self) -> None:
        for bad_args in (
            ["--repo", "o/r", "--sha", "x", "--stale-pass-grace", "-1"],
            ["--repo", "o/r", "--sha", "x", "--settle", "-1"],
            ["--repo", "o/r", "--sha", "x", "--timeout", "-1"],
            ["--repo", "o/r", "--sha", "x", "--interval", "0"],
        ):
            with self.subTest(bad_args=bad_args), self.assertRaises(SystemExit) as ctx:
                gate.main(bad_args)
            self.assertEqual(2, ctx.exception.code)

    def test_signature_moves_with_codecov_recompute(self) -> None:
        a = [{"name": "codecov/project", "conclusion": "failure", "output": {"title": "59.85%"}, "completed_at": "t1"}]
        b = [{"name": "codecov/project", "conclusion": "failure", "output": {"title": "61.60%"}, "completed_at": "t2"}]
        self.assertNotEqual(gate.signature(a, []), gate.signature(b, []))

    def test_java_main_detection(self) -> None:
        self.assertTrue(gate.is_java_main("shaft-mcp/src/main/java/a/B.java"))
        self.assertFalse(gate.is_java_main("src/test/java/a/BTest.java"))
        self.assertFalse(gate.is_java_main("scripts/ci/x.py"))

    def test_newer_timestamp_wins_across_check_runs_and_statuses(self) -> None:
        stale_run = {
            "name": "codecov/patch",
            "status": "completed",
            "conclusion": "failure",
            "completed_at": "2026-12-20T11:19:03Z",
        }
        newer_green_status = {
            "context": "codecov/patch",
            "state": "success",
            "updated_at": "2026-12-20T11:22:10Z",
        }
        older_red_status = {
            "context": "codecov/patch",
            "state": "failure",
            "updated_at": "2026-12-20T11:20:28Z",
        }
        states = gate.latest_states([stale_run], [older_red_status, newer_green_status])
        self.assertEqual(("pass", []), gate.verdict(states))

        newer_red_run = {
            "name": "codecov/patch",
            "status": "completed",
            "conclusion": "failure",
            "completed_at": "2026-12-20T11:25:00Z",
        }
        states_red = gate.latest_states([stale_run, newer_red_run], [newer_green_status])
        self.assertEqual(("fail", ["codecov/patch"]), gate.verdict(states_red))

        # Without timestamps, check runs still take precedence.
        fallback = gate.latest_states([run("codecov/patch", "failure")], [{"context": "codecov/patch", "state": "success"}])
        self.assertEqual(("fail", ["codecov/patch"]), gate.verdict(fallback))

    def test_parallel_codecov_gate_on_pull_request_only(self) -> None:
        workflow = (ROOT / ".github/workflows/pr-gate.yml").read_text(encoding="utf-8")
        self.assertIn("codecov-gate:", workflow)
        self.assertIn("scripts/ci/codecov_status_gate.py", workflow)
        self.assertIn("github.event_name == 'pull_request'", workflow)
        self.assertIn('--pr "$PR_NUMBER"', workflow)
        self.assertIn("codecov-gate", workflow.split("summary:", 1)[1].split("main-red-reaction:", 1)[0])
        # Summary no longer runs the poll inline (critical-path cut #7184).
        summary = workflow.split("summary:", 1)[1].split("main-red-reaction:", 1)[0]
        self.assertNotIn("Enforce Codecov patch/project", summary)
        # Coach: poll only after coverage-producing legs finish (no early false green).
        # Next job after codecov-gate is summary (branch-uptodate removed; merge queue covers tip).
        gate = workflow.split("codecov-gate:", 1)[1].split("summary:", 1)[0]
        # assert-justified: intellij-build retired from pr-gate.yml in Wave 4
        self.assertIn("unit-tests", gate)
        self.assertIn("needs.unit-tests.result", gate)
        self.assertIn("needs.unit-tests.result == 'success' || needs.cli.result == 'success'", gate)
        self.assertIn("cli", gate)
        self.assertIn("--settle 60", gate)
        self.assertIn("--stale-pass-grace 90", gate)
        config = (ROOT / "codecov.yml").read_text(encoding="utf-8")
        self.assertIn("wait_for_ci: false", config)


if __name__ == "__main__":
    unittest.main()
