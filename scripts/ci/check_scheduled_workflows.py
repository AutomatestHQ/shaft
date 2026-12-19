#!/usr/bin/env python3
"""Detect active GitHub Actions scheduled workflows with stale cron runs (#8498).

Exits 0 when every scheduled workflow has a ``schedule`` run within
``--max-age-days`` (default 14); exits 2 and prints a markdown table when any
workflow is dormant or has never executed on schedule.
"""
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


def scheduled_workflows(workflows_dir: Path = WORKFLOWS_DIR) -> list[tuple[str, list[str]]]:
    """Return ``(filename, [cron, ...])`` for workflows declaring ``on.schedule``."""
    found: list[tuple[str, list[str]]] = []
    paths = sorted(
        [*workflows_dir.glob("*.yml"), *workflows_dir.glob("*.yaml")],
        key=lambda p: p.name,
    )
    for path in paths:
        doc = yaml.safe_load(path.read_text(encoding="utf-8"))
        if not isinstance(doc, dict):
            continue
        triggers = doc.get("on")
        if triggers is None:
            triggers = doc.get(True)  # PyYAML parses bare YAML 1.1 `on:` key as True
        if not isinstance(triggers, dict):
            continue
        schedule = triggers.get("schedule")
        if not isinstance(schedule, list):
            continue
        crons = [str(entry["cron"]) for entry in schedule if isinstance(entry, dict) and entry.get("cron")]
        if crons:
            found.append((path.name, crons))
    return found


def _default_fetch_latest(repo: str, workflow_file: str) -> dict | None:
    proc = subprocess.run(  # nosec B603 B607 - fixed gh args
        [
            "gh", "run", "list", "-R", repo,
            "--workflow", workflow_file,
            "--event", "schedule",
            "--limit", "1",
            "--json", "createdAt,conclusion,databaseId",
        ],
        capture_output=True, text=True, check=True, timeout=30,
    )
    rows = json.loads(proc.stdout or "[]")
    return rows[0] if rows else None


def evaluate(
    workflows: list[tuple[str, list[str]]],
    repo: str,
    max_age_days: int = 14,
    now: dt.datetime | None = None,
    fetch_latest: Callable[[str, str], dict | None] = _default_fetch_latest,
) -> tuple[list[dict], bool]:
    ref_now = now or dt.datetime.now(dt.timezone.utc)
    if ref_now.tzinfo is None:
        ref_now = ref_now.replace(tzinfo=dt.timezone.utc)
    max_age = dt.timedelta(days=max_age_days)
    rows: list[dict] = []
    stale_found = False
    for name, crons in workflows:
        try:
            latest = fetch_latest(repo, name)
        except (subprocess.SubprocessError, json.JSONDecodeError, OSError):
            rows.append({
                "workflow": name, "crons": crons, "last_run": "error",
                "age_days": None, "conclusion": "error", "stale": True,
            })
            stale_found = True
            continue
        if not latest or not latest.get("createdAt"):
            rows.append({
                "workflow": name, "crons": crons, "last_run": "never",
                "age_days": None, "conclusion": "-", "stale": True,
            })
            stale_found = True
            continue
        created = dt.datetime.fromisoformat(str(latest["createdAt"]).replace("Z", "+00:00"))
        if created.tzinfo is None:
            created = created.replace(tzinfo=dt.timezone.utc)
        elapsed = ref_now - created
        age_days = max(0, int(elapsed.total_seconds() // 86400))
        is_stale = elapsed > max_age
        stale_found = stale_found or is_stale
        rows.append({
            "workflow": name,
            "crons": crons,
            "last_run": str(latest["createdAt"]),
            "age_days": age_days,
            "conclusion": str(latest.get("conclusion") or "in_progress"),
            "stale": is_stale,
        })
    return rows, stale_found


def format_markdown(rows: list[dict], max_age_days: int) -> str:
    lines = [
        f"## Scheduled workflow staleness check (max age: {max_age_days}d)",
        "",
        "| Workflow | Cron | Last scheduled run | Age (d) | Conclusion | Status |",
        "| --- | --- | --- | ---: | --- | --- |",
    ]
    for row in rows:
        age = "-" if row["age_days"] is None else str(row["age_days"])
        status = "STALE" if row["stale"] else "OK"
        cron_text = ", ".join(f"`{c}`" for c in row["crons"])
        lines.append(
            f"| `{row['workflow']}` | {cron_text} | `{row['last_run']}` | {age} | `{row['conclusion']}` | **{status}** |"
        )
    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", default="AutomatestHQ/shaft")
    parser.add_argument("--max-age-days", type=int, default=14)
    parser.add_argument("--workflows-dir", type=Path, default=WORKFLOWS_DIR)
    parser.add_argument("--now", help="ISO-8601 UTC timestamp override for testing")
    args = parser.parse_args(argv)
    now = dt.datetime.fromisoformat(args.now.replace("Z", "+00:00")) if args.now else None
    workflows = scheduled_workflows(args.workflows_dir)
    if not workflows:
        sys.stderr.write(f"warning: no scheduled workflows found in {args.workflows_dir}\n")
    rows, stale_found = evaluate(workflows, args.repo, max_age_days=args.max_age_days, now=now)
    sys.stdout.write(format_markdown(rows, args.max_age_days))
    return 2 if stale_found else 0


if __name__ == "__main__":
    raise SystemExit(main())
