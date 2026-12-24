#!/usr/bin/env python3
"""Report weekly SHAFT workflows whose scheduled runs are stale (#8498)."""

from __future__ import annotations

import argparse
import datetime as dt
import json
import re
import subprocess  # nosec B404 - fixed gh CLI invocation
from pathlib import Path
from typing import Callable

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

_CRON_LINE_RE = re.compile(
    r"""^\s*-\s*cron\s*:\s*(?:'([^']+)'|"([^"]+)"|([^#\s][^#]*?))\s*(?:#.*)?$"""
)


def workflow_crons(workflow_path: Path) -> list[str]:
    """Return all declared ``on.schedule[].cron`` entries using stdlib parsing only."""
    if not workflow_path.is_file():
        return []
    crons: list[str] = []
    in_on = False
    on_indent = -1
    in_schedule = False
    schedule_indent = -1
    for raw in workflow_path.read_text(encoding="utf-8").splitlines():
        stripped = raw.strip()
        if not stripped or stripped.startswith("#"):
            continue
        indent = len(raw) - len(raw.lstrip(" "))
        if in_on and indent <= on_indent:
            in_on = False
            in_schedule = False
        if not in_on:
            if re.match(r"^(?:on|'on'|\"on\")\s*:", stripped):
                in_on = True
                on_indent = indent
            continue
        if in_schedule and indent <= schedule_indent and not stripped.startswith("-"):
            in_schedule = False
        if not in_schedule:
            if re.match(r"^schedule\s*:", stripped):
                in_schedule = True
                schedule_indent = indent
            continue
        match = _CRON_LINE_RE.match(raw)
        if match:
            value = next(g for g in match.groups() if g is not None).strip()
            if value:
                crons.append(value)
    return crons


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
        raw_created = str(latest["createdAt"])
        try:
            created = dt.datetime.fromisoformat(raw_created.replace("Z", "+00:00"))
        except ValueError:
            stale.append(f"{workflow}: malformed createdAt timestamp {raw_created!r}")
            continue
        if created.tzinfo is None:
            created = created.replace(tzinfo=dt.timezone.utc)
        if created < cutoff:
            stale.append(
                f"{workflow}: last scheduled run {raw_created} "
                f"cron={','.join(crons)} conclusion={latest.get('conclusion') or 'in_progress'}"
            )
    return stale


def format_report(stale: list[str]) -> str:
    """Format a Markdown step-summary section for weekly workflow liveness."""
    if stale:
        lines = ["### Weekly workflow liveness: stale", ""]
        lines.extend(f"- {item}" for item in stale)
        return "\n".join(lines) + "\n"
    return "### Weekly workflow liveness: ok\n"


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
    print(format_report(stale), end="")
    return 1 if stale else 0


if __name__ == "__main__":
    raise SystemExit(main())
