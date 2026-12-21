#!/usr/bin/env python3
"""Report weekly SHAFT workflows that have not run recently (#8498)."""

from __future__ import annotations

import json
import subprocess
import sys
from datetime import datetime, timedelta, timezone

WORKFLOWS = (
    "fuzz-weekly.yml",
    "mutation-weekly.yml",
    "perf-weekly.yml",
    "security.yml",
    "upstream-watch.yml",
    "update-selenium-grid-versions.yml",
)


def main() -> int:
    stale = []
    cutoff = datetime.now(timezone.utc) - timedelta(days=14)
    for workflow in WORKFLOWS:
        proc = subprocess.run(
            [
                "gh",
                "run",
                "list",
                "--repo",
                "AutomatestHQ/shaft",
                "--workflow",
                workflow,
                "--limit",
                "1",
                "--json",
                "createdAt,event,conclusion",
            ],
            check=False,
            capture_output=True,
            text=True,
        )
        if proc.returncode != 0:
            stale.append(f"{workflow}: gh run list failed")
            continue
        rows = json.loads(proc.stdout or "[]")
        if not rows:
            stale.append(f"{workflow}: no runs")
            continue
        created = datetime.fromisoformat(rows[0]["createdAt"].replace("Z", "+00:00"))
        if created < cutoff:
            stale.append(f"{workflow}: last run {rows[0]['createdAt']} event={rows[0]['event']}")
    if stale:
        print("weekly workflow liveness: stale")
        for item in stale:
            print(item)
        return 1
    print("weekly workflow liveness: ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
