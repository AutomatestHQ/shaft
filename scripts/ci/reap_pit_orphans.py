#!/usr/bin/env python3
"""Safely reap orphaned PIT mutation-testing JVMs and their descendants (#8498, #8527)."""

from __future__ import annotations

import argparse
import os
import re
import signal
import subprocess  # nosec B404 - fixed ps invocation
import time
from dataclasses import dataclass
from typing import Callable, Iterable

TARGET_PATTERN = re.compile(
    r"(?:org\.pitest|pitest-maven|CoverageMinion|MutationTestMinion|"
    r"com\.shaft\.commandline\.(?:ShaftCli|session\.SessionDaemon))"
)


@dataclass(frozen=True)
class ProcessInfo:
    """Snapshot of one OS process entry."""

    pid: int
    ppid: int
    command: str


def list_processes() -> list[ProcessInfo]:
    """Read the current process table via ``ps -eo pid=,ppid=,args=``."""
    proc = subprocess.run(  # nosec B603 B607 - fixed ps args
        ["ps", "-eo", "pid=,ppid=,args="],
        check=True,
        capture_output=True,
        text=True,
        timeout=15,
    )
    return parse_ps_output(proc.stdout)


def parse_ps_output(output: str) -> list[ProcessInfo]:
    """Parse ``ps -eo pid=,ppid=,args=`` lines into ProcessInfo entries."""
    entries: list[ProcessInfo] = []
    for raw in output.splitlines():
        line = raw.strip()
        if not line:
            continue
        parts = line.split(None, 2)
        if len(parts) < 3:
            continue
        try:
            pid = int(parts[0])
            ppid = int(parts[1])
        except ValueError:
            continue
        entries.append(ProcessInfo(pid=pid, ppid=ppid, command=parts[2]))
    return entries


def ancestor_pids(processes: Iterable[ProcessInfo], start_pid: int) -> set[int]:
    """Return ``{0, 1}`` plus ``start_pid`` and all ancestor PIDs so the reaper never kills itself or init."""
    parent_by_pid = {p.pid: p.ppid for p in processes}
    protected: set[int] = {0, 1}
    cur = start_pid
    while cur > 1 and cur not in protected:
        protected.add(cur)
        cur = parent_by_pid.get(cur, 0)
    return protected


def find_orphan_tree(
    processes: list[ProcessInfo],
    *,
    self_pid: int,
    pattern: re.Pattern[str] = TARGET_PATTERN,
) -> list[ProcessInfo]:
    """Find matching PIT/CLI processes and all descendants in child-first order."""
    protected = ancestor_pids(processes, self_pid)
    by_pid = {p.pid: p for p in processes}
    children: dict[int, list[int]] = {}
    for p in processes:
        children.setdefault(p.ppid, []).append(p.pid)

    roots = [
        p.pid
        for p in processes
        if p.pid not in protected and pattern.search(p.command)
    ]
    ordered: list[int] = []
    visited: set[int] = set()

    def visit(pid: int) -> None:
        if pid in visited or pid in protected:
            return
        visited.add(pid)
        for child in sorted(children.get(pid, [])):
            visit(child)
        ordered.append(pid)

    for root in sorted(roots):
        visit(root)

    return [by_pid[pid] for pid in ordered if pid in by_pid]


def _default_send_signal(pid: int, sig: int) -> bool:
    try:
        os.kill(pid, sig)
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        return False


def reap_orphans(
    *,
    dry_run: bool = False,
    grace_seconds: float = 2.0,
    self_pid: int | None = None,
    list_fn: Callable[[], list[ProcessInfo]] = list_processes,
    signal_fn: Callable[[int, int], bool] = _default_send_signal,
    sleep_fn: Callable[[float], None] = time.sleep,
) -> tuple[list[int], list[int]]:
    """Send SIGTERM then SIGKILL to leftover PIT/CLI orphan trees.

    Tracks initial ``(pid, command)`` pairs so reparented surviving children
    cannot escape ``SIGKILL`` if their parent exits during the grace window,
    while ignoring recycled PIDs whose command changed.
    Returns ``(terminated_pids, killed_pids)``.
    """
    current_pid = os.getpid() if self_pid is None else self_pid
    targets = find_orphan_tree(list_fn(), self_pid=current_pid)
    if not targets:
        return [], []
    initial_targets = {p.pid: p.command for p in targets}
    target_pids = [p.pid for p in targets]
    if dry_run:
        return target_pids, []

    sent_term = [pid for pid in target_pids if signal_fn(pid, signal.SIGTERM)]
    if sent_term and grace_seconds > 0:
        sleep_fn(grace_seconds)

    after_procs = list_fn()
    after_protected = ancestor_pids(after_procs, current_pid)
    after_by_pid = {p.pid: p.command for p in after_procs}
    kill_order: list[int] = [
        pid
        for pid in target_pids
        if pid not in after_protected
        and after_by_pid.get(pid) == initial_targets[pid]
    ]
    seen_kill = set(kill_order)
    for proc in find_orphan_tree(after_procs, self_pid=current_pid):
        if proc.pid not in seen_kill and proc.pid not in after_protected:
            kill_order.append(proc.pid)
            seen_kill.add(proc.pid)

    sent_kill = [pid for pid in kill_order if signal_fn(pid, signal.SIGKILL)]
    return sent_term, sent_kill


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dry-run", action="store_true", help="Report targets without signalling")
    parser.add_argument("--grace-seconds", type=float, default=2.0)
    args = parser.parse_args(argv)
    terminated, killed = reap_orphans(
        dry_run=args.dry_run,
        grace_seconds=args.grace_seconds,
    )
    if not terminated:
        print("pit orphan reaper: no leftover PIT/CLI processes")
        return 0
    action = "would terminate" if args.dry_run else "sent SIGTERM to"
    print(f"pit orphan reaper: {action} {len(terminated)} process(es): {terminated}")
    if killed:
        print(f"pit orphan reaper: sent SIGKILL to {len(killed)} survivor(s): {killed}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
