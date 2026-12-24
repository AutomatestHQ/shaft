"""Tests for scripts/ci/reap_pit_orphans.py (#8498, #8527)."""

from __future__ import annotations

import importlib.util
import signal
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "reap_pit_orphans",
    ROOT / "scripts/ci/reap_pit_orphans.py",
)
reaper = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = reaper
SPEC.loader.exec_module(reaper)


class ReapPitOrphansTest(unittest.TestCase):
    def test_parse_ps_output_ignores_blank_and_malformed_lines(self) -> None:
        raw = "\n  100   1 /usr/bin/java org.pitest.mutationtest.execute.MutationTestMinion\nbad line\n  200 100 /usr/bin/chrome --headless\n"
        parsed = reaper.parse_ps_output(raw)
        self.assertEqual(2, len(parsed))
        self.assertEqual(100, parsed[0].pid)
        self.assertEqual(1, parsed[0].ppid)
        self.assertEqual(200, parsed[1].pid)
        self.assertEqual(100, parsed[1].ppid)

    def test_find_orphan_tree_orders_children_first_and_protects_ancestors(self) -> None:
        procs = [
            reaper.ProcessInfo(10, 1, "bash -e pit-wrapper org.pitest"),
            reaper.ProcessInfo(20, 10, "python3 scripts/ci/reap_pit_orphans.py"),
            reaper.ProcessInfo(30, 1, "java -cp pitest.jar org.pitest.coverage.execute.CoverageMinion"),
            reaper.ProcessInfo(31, 30, "java -cp cli.jar com.shaft.commandline.ShaftCli"),
            reaper.ProcessInfo(32, 31, "/opt/playwright/node driver"),
            reaper.ProcessInfo(40, 1, "java -jar shaft-cli.jar com.shaft.commandline.session.SessionDaemon"),
            reaper.ProcessInfo(50, 1, "/usr/bin/sshd"),
        ]
        targets = reaper.find_orphan_tree(procs, self_pid=20)
        pids = [p.pid for p in targets]
        self.assertNotIn(10, pids)
        self.assertNotIn(20, pids)
        self.assertNotIn(50, pids)
        self.assertEqual([32, 31, 30, 40], pids)

    def test_reap_orphans_sends_sigterm_then_sigkill_only_to_survivors(self) -> None:
        initial = [
            reaper.ProcessInfo(100, 1, "java org.pitest.mutationtest.execute.MutationTestMinion"),
            reaper.ProcessInfo(101, 100, "node playwright-driver"),
        ]
        after_term = [
            reaper.ProcessInfo(100, 1, "java org.pitest.mutationtest.execute.MutationTestMinion"),
        ]
        snapshots = iter([initial, after_term])
        signals: list[tuple[int, int]] = []
        sleeps: list[float] = []

        terminated, killed = reaper.reap_orphans(
            grace_seconds=1.5,
            self_pid=999,
            list_fn=lambda: next(snapshots),
            signal_fn=lambda pid, sig: (signals.append((pid, sig)) or True),
            sleep_fn=sleeps.append,
        )
        self.assertEqual([101, 100], terminated)
        self.assertEqual([100], killed)
        self.assertEqual([1.5], sleeps)
        self.assertEqual(
            [(101, signal.SIGTERM), (100, signal.SIGTERM), (100, signal.SIGKILL)],
            signals,
        )

    def test_reap_orphans_kills_reparented_surviving_child_after_parent_exits(self) -> None:
        initial = [
            reaper.ProcessInfo(100, 1, "java org.pitest.mutationtest.execute.MutationTestMinion"),
            reaper.ProcessInfo(101, 100, "node playwright-driver"),
            reaper.ProcessInfo(102, 100, "chrome --headless"),
        ]
        # Parent 100 exits cleanly on SIGTERM; child 101 survives and is reparented to PID 1;
        # PID 102 exited and its PID was recycled by an unrelated process.
        after_term = [
            reaper.ProcessInfo(101, 1, "node playwright-driver"),
            reaper.ProcessInfo(102, 1, "/usr/bin/unrelated-worker"),
        ]
        snapshots = iter([initial, after_term])
        signals: list[tuple[int, int]] = []

        terminated, killed = reaper.reap_orphans(
            grace_seconds=0.5,
            self_pid=999,
            list_fn=lambda: next(snapshots),
            signal_fn=lambda pid, sig: (signals.append((pid, sig)) or True),
            sleep_fn=lambda _s: None,
        )
        self.assertEqual([101, 102, 100], terminated)
        self.assertEqual([101], killed)
        self.assertIn((101, signal.SIGKILL), signals)
        self.assertNotIn((102, signal.SIGKILL), signals)

    def test_ancestor_pids_always_protects_zero_and_init(self) -> None:
        protected = reaper.ancestor_pids([reaper.ProcessInfo(50, 1, "python3 reaper")], 50)
        self.assertTrue({0, 1, 50}.issubset(protected))

    def test_dry_run_reports_targets_without_signalling(self) -> None:
        procs = [
            reaper.ProcessInfo(77, 1, "java pitest-maven"),
        ]
        signals: list[tuple[int, int]] = []
        terminated, killed = reaper.reap_orphans(
            dry_run=True,
            self_pid=999,
            list_fn=lambda: procs,
            signal_fn=lambda pid, sig: (signals.append((pid, sig)) or True),
        )
        self.assertEqual([77], terminated)
        self.assertEqual([], killed)
        self.assertEqual([], signals)


if __name__ == "__main__":
    unittest.main()
