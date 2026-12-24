#!/usr/bin/env python3
"""Report weekly SHAFT workflows whose scheduled runs are stale (#8498)."""

from __future__ import annotations

import argparse
import datetime as dt
import json
import subprocess  # nosec B404 - fixed gh CLI invocation
import sys
from pathlib import Path
from typing import Callable

import yaml

ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS_DIR = ROOT / ".github" / "workflows"

WEEKLY_WORKFLOWS = (
    "docs-links.yml",
    "fuzz-weekly.yml",
    "mutation-weekly.yml",
    "perf-weekly.yml",
    "pr-time-to-merge.yml",
    "security.yml",
    "update-selenium-grid-versions.yml",
    "upstream-watch.yml",
)


def workflow_crons(workflow_path: Path) -> list[str]:
    """Return all declared ``on.schedule[].cron`` entries for ``workflow_path``."""
    if not workflow_path.is_file():
        return []
    doc = yaml.safe_load(workflow_path.read_text(encoding="utf-8"))
    if not isinstance(doc, dict):
        return []
    triggers = doc.get("on")
    if triggers is None:
        triggers = doc.get(True)
    if not isinstance(triggers, dict):
        return []
    schedule = triggers.get("schedule")
    if not isinstance(schedule, list):
        return []
    return [str(entry["cron"]) for entry in schedule if isinstance(entry, dict) and entry.get("cron")]


def _default_fetch_latest(repo: str, workflow: str) -> dict | None:
    proc = subprocess.run(  # nosec B603 B607 - fixed gh args
        [
            "gh",
            "run",
            "list",
            "--repo",
            repo,
            "--workflow",
            workflow,
            "--event",
            "schedule",
            "--limit",
            "1",
            "--json",
            "createdAt,event,conclusion",
        ],
        check=True,
        capture_output=True,
        text=True,
        timeout=30,
    )
    rows = json.loads(proc.stdout or "[]")
    return rows[0] if rows else None


def check_workflows(
    workflows: tuple[str, ...] = WEEKLY_WORKFLOWS,
    *,
    repo: str = "AutomatestHQ/shaft",
    max_age_days: int = 14,
    workflows_dir: Path = WORKFLOWS_DIR,
    now: dt.datetime | None = None,
    fetch_latest: Callable[[str, str], dict | None] = _default_fetch_latest,
) -> list[str]:
    """Return human-readable staleness findings for weekly scheduled workflows."""
    ref_now = now or dt.datetime.now(dt.timezone.utc)
    if ref_now.tzinfo is None:
        ref_now = ref_now.replace(tzinfo=dt.timezone.utc)
    cutoff = ref_now - dt.timedelta(days=max_age_days)
    stale: list[str] = []
    for workflow in workflows:
        crons = workflow_crons(workflows_dir / workflow)
        if not crons:
            stale.append(f"{workflow}: missing on.schedule cron trigger")
            continue
        try:
            latest = fetch_latest(repo, workflow)
        except (subprocess.SubprocessError, json.JSONDecodeError, OSError):
            stale.append(f"{workflow}: gh run list failed")
            continue
        if not latest or not latest.get("createdAt"):
            stale.append(f"{workflow}: no scheduled runs")
            continue
        created = dt.datetime.fromisoformat(str(latest["createdAt"]).replace("Z", "+00:00"))
        if created.tzinfo is None:
            created = created.replace(tzinfo=dt.timezone.utc)
        if created < cutoff:
            stale.append(
                f"{workflow}: last scheduled run {latest['createdAt']} "
                f"cron={','.join(crons)} conclusion={latest.get('conclusion') or 'in_progress'}"
            )
    return stale


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", default="AutomatestHQ/shaft")
    parser.add_argument("--max-age-days", type=int, default=14)
    parser.add_argument("--workflows-dir", type=Path, default=WORKFLOWS_DIR)
    parser.add_argument("--now", help="ISO-8601 UTC timestamp override for testing")
    args = parser.parse_args(argv)
    now = dt.datetime.fromisoformat(args.now.replace("Z", "+00:00")) if args.now else None
    stale = check_workflows(
        repo=args.repo,
        max_age_days=args.max_age_days,
        workflows_dir=args.workflows_dir,
        now=now,
    )
    if stale:
        print("weekly workflow liveness: stale")
        for item in stale:
            print(item)
        return 1
    print("weekly workflow liveness: ok")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
