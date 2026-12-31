#!/usr/bin/env python3
"""Fail the PR gate when Codecov patch/project status on the PR head is red (#6990).

Codecov statuses cannot be ruleset-required: Codecov does not report on
merge_group, so a required Codecov context would hang the merge queue. The
required ``codecov-gate`` job (needed by ``PR Gate Summary``) runs this on
pull_request only; merge_group skips it so it does not sit on the summary
critical-path tail (#7184). Polling is bounded: an absent status (no upload) or one still pending at
the deadline fails when the PR changes Java main sources and passes with a
warning otherwise; the poll is bounded, so the gate never hangs. Codecov
re-notifies per upload, so a state must settle before it counts.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timedelta, timezone
import json
import os
import sys
import time
import urllib.request

CONTEXTS = ("codecov/patch", "codecov/project")
PRODUCER_PREFIXES = ("Unit Tests (", "shaft-cli (", "SHAFT Capture Browser E2E", "Template Coupling Gate")
STALE_PRODUCER_SKEW_SECONDS = 60


def _wanted(name: str) -> bool:
    return any(name == c or name.startswith(c + "/") for c in CONTEXTS)


def _parse_ts(raw: object) -> datetime | None:
    if not isinstance(raw, str) or not raw:
        return None
    try:
        parsed = datetime.fromisoformat(raw.replace("Z", "+00:00"))
    except ValueError:
        return None
    return parsed if parsed.tzinfo is not None else parsed.replace(tzinfo=timezone.utc)


def _record_state(
    states: dict[str, tuple[str, datetime | None, int]],
    context: str,
    state: str,
    timestamp: datetime | None,
    source_rank: int,
) -> None:
    existing = states.get(context)
    if existing is None:
        states[context] = (state, timestamp, source_rank)
        return
    _, old_ts, old_rank = existing
    if timestamp is not None and old_ts is not None:
        if timestamp > old_ts or (timestamp == old_ts and source_rank >= old_rank):
            states[context] = (state, timestamp, source_rank)
    elif source_rank > old_rank or (source_rank == old_rank and timestamp is not None and old_ts is None):
        states[context] = (state, timestamp, source_rank)


def latest_states(check_runs: list[dict], statuses: list[dict]) -> dict[str, str]:
    """Newest state per Codecov context across check runs and commit statuses.

    Both sources are compared by timestamp when present so a stale check run
    from an earlier upload cannot override a newer commit status (or vice
    versa). When timestamps are absent or equal, check runs take precedence.
    """
    ranked: dict[str, tuple[str, datetime | None, int]] = {}
    for status in statuses:  # API lists newest first
        context = status.get("context", "")
        if _wanted(context):
            ts = _parse_ts(status.get("updated_at") or status.get("created_at"))
            if context not in ranked or (ts is not None and (ranked[context][1] is None or ts > ranked[context][1])):
                _record_state(ranked, context, status.get("state", ""), ts, 0)
    for run in check_runs:
        name = run.get("name", "")
        if not _wanted(name):
            continue
        if run.get("status") != "completed":
            state = "pending"
            ts = _parse_ts(run.get("started_at"))
        elif run.get("conclusion") in ("success", "neutral", "skipped"):
            state = "success"
            ts = _parse_ts(run.get("completed_at") or run.get("started_at"))
        else:
            state = "failure"
            ts = _parse_ts(run.get("completed_at") or run.get("started_at"))
        _record_state(ranked, name, state, ts, 1)
    return {context: entry[0] for context, entry in ranked.items()}


def verdict(states: dict[str, str]) -> tuple[str, list[str]]:
    """Return ('fail'|'pending'|'pass', failing contexts)."""
    failing = sorted(c for c, s in states.items() if s in ("failure", "error"))
    if failing:
        return "fail", failing
    if not states or any(s == "pending" for s in states.values()):
        return "pending", []
    return "pass", []


def _get(url: str, token: str):
    request = urllib.request.Request(
        url, headers={"Authorization": f"Bearer {token}", "Accept": "application/vnd.github+json"}
    )
    with urllib.request.urlopen(request, timeout=30) as response:  # nosec B310 - fixed https host
        return json.load(response)


def is_java_main(path: str) -> bool:
    """A production Java source: its coverage must be reported."""
    return path.endswith(".java") and "src/main/" in path


def pr_changes_java_main(repo: str, pr: int, token: str) -> bool:
    page = 1
    while True:
        files = _get(f"https://api.github.com/repos/{repo}/pulls/{pr}/files?per_page=100&page={page}", token)
        if any(is_java_main(f.get("filename", "")) for f in files):
            return True
        if len(files) < 100:
            return False
        page += 1


def signature(check_runs: list[dict], statuses: list[dict]) -> tuple:
    """Changes whenever Codecov recomputes (title and timestamps move per upload)."""
    runs = sorted((r.get("name", ""), r.get("conclusion"), (r.get("output") or {}).get("title"), r.get("completed_at"))
                  for r in check_runs if _wanted(r.get("name", "")))
    stats = sorted((s.get("context", ""), s.get("state"), s.get("description"), s.get("updated_at"))
                   for s in statuses if _wanted(s.get("context", "")))
    return tuple(runs), tuple(stats)


def latest_producer_completed_at(check_runs: list[dict]) -> datetime | None:
    """Newest completed_at across coverage-producing CI jobs, if any finished."""
    latest: datetime | None = None
    for run in check_runs:
        name = run.get("name", "")
        if run.get("status") != "completed" or not any(name.startswith(p) for p in PRODUCER_PREFIXES):
            continue
        ts = _parse_ts(run.get("completed_at"))
        if ts is not None and (latest is None or ts > latest):
            latest = ts
    return latest


def latest_codecov_timestamps(check_runs: list[dict], statuses: list[dict]) -> dict[str, datetime | None]:
    """Newest completed/updated timestamp per wanted Codecov context."""
    timestamps: dict[str, datetime | None] = {}

    def record(context: str, ts: datetime | None) -> None:
        if ts is None:
            timestamps.setdefault(context, None)
            return
        existing = timestamps.get(context)
        if existing is None or ts > existing:
            timestamps[context] = ts

    for status in statuses:
        context = status.get("context", "")
        if _wanted(context):
            record(context, _parse_ts(status.get("updated_at") or status.get("created_at")))
    for run in check_runs:
        name = run.get("name", "")
        if not _wanted(name):
            continue
        ts = _parse_ts(run.get("completed_at")) if run.get("status") == "completed" else None
        record(name, ts)
    return timestamps


def latest_codecov_timestamp(check_runs: list[dict], statuses: list[dict]) -> datetime | None:
    """Newest completed/updated timestamp across wanted Codecov check runs and commit statuses."""
    vals = [ts for ts in latest_codecov_timestamps(check_runs, statuses).values() if ts is not None]
    return max(vals) if vals else None


def is_stale(
    codecov_ts: datetime | None,
    producer_ts: datetime | None,
    skew_seconds: int = STALE_PRODUCER_SKEW_SECONDS,
) -> bool:
    """True when a Codecov verdict predates the latest completed shard upload."""
    if codecov_ts is None or producer_ts is None:
        return False
    return codecov_ts < producer_ts - timedelta(seconds=skew_seconds)


def stale_contexts(
    states: dict[str, str],
    context_ts: dict[str, datetime | None],
    producer_ts: datetime | None,
    skew_seconds: int = STALE_PRODUCER_SKEW_SECONDS,
) -> list[str]:
    """Return wanted contexts whose latest completed verdict predates producer_ts."""
    if producer_ts is None:
        return []
    return sorted(
        ctx for ctx in states if is_stale(context_ts.get(ctx), producer_ts, skew_seconds)
    )


def _get_check_runs(base: str, token: str) -> list[dict]:
    runs: list[dict] = []
    for page in range(1, 11):
        batch = _get(f"{base}/check-runs?per_page=100&page={page}", token).get("check_runs", [])
        runs.extend(batch)
        if len(batch) < 100:
            break
    return runs


def fetch(repo: str, sha: str, token: str) -> tuple[dict[str, str], tuple]:
    states, sig, _, _ = fetch_snapshot(repo, sha, token)
    return states, sig


def fetch_snapshot(
    repo: str, sha: str, token: str
) -> tuple[dict[str, str], tuple, dict[str, datetime | None], datetime | None]:
    base = f"https://api.github.com/repos/{repo}/commits/{sha}"
    runs = _get_check_runs(base, token)
    statuses = _get(f"{base}/statuses?per_page=100", token)
    return (
        latest_states(runs, statuses),
        signature(runs, statuses),
        latest_codecov_timestamps(runs, statuses),
        latest_producer_completed_at(runs),
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", ""))
    parser.add_argument("--sha", required=True)
    parser.add_argument("--timeout", type=int, default=240)
    parser.add_argument("--pr", type=int, default=0,
                        help="PR number; a PR touching Java main sources must get a final Codecov verdict")
    parser.add_argument("--interval", type=int, default=15)
    parser.add_argument("--settle", type=int, default=90,
                        help="seconds a final state must stay unchanged; Codecov re-notifies per upload")
    parser.add_argument("--stale-pass-grace", type=int, default=90,
                        help="seconds a green verdict predating the last shard must stay unchanged before passing")
    args = parser.parse_args(argv)
    if args.timeout < 0 or args.settle < 0 or args.stale_pass_grace < 0:
        parser.error("--timeout, --settle, and --stale-pass-grace must be >= 0")
    if args.interval <= 0:
        parser.error("--interval must be > 0")
    effective_stale_pass_grace = max(args.stale_pass_grace, args.settle)
    token = os.environ.get("GITHUB_TOKEN", "")
    strict = bool(args.pr) and pr_changes_java_main(args.repo, args.pr, token)
    # Nothing posted on a non-Java PR: give up after 60 s (no verdict needed,
    # keeps the 15-min target). Once Codecov posts anything, wait the full
    # timeout for it to settle: a red seen mid-upload is not a verdict.
    # For an already-green verdict whose timestamp predates a late non-diff
    # shard (Codecov does not recompute when late shards do not touch the PR
    # diff), bound the wait to --stale-pass-grace instead of idling for the
    # full 360 s timeout (#8748). Failures and pending states still wait the
    # full timeout and fail closed, and any newer shard completion resets both
    # settle and stale-pass grace timers.
    started = time.monotonic()
    seen: tuple | None = None
    seen_producer_ts: datetime | None = None
    stable_since = started
    stale_pass_since: float | None = None
    while True:
        states, sig, context_ts, producer_ts = fetch_snapshot(args.repo, args.sha, token)
        now = time.monotonic()
        deadline = started + (args.timeout if strict or states else min(args.timeout, 60))
        stale = stale_contexts(states, context_ts, producer_ts)
        producer_advanced = producer_ts is not None and seen is not None and (
            seen_producer_ts is None or producer_ts > seen_producer_ts
        )
        if producer_ts is not None and (seen_producer_ts is None or producer_ts > seen_producer_ts):
            seen_producer_ts = producer_ts
        if sig != seen or producer_advanced or stale:
            if sig != seen or producer_advanced:
                stale_pass_since = None
            seen, stable_since = sig, now
        result, failing = verdict(states)
        if result == "pass" and stale:
            if stale_pass_since is None:
                stale_pass_since = now
        else:
            stale_pass_since = None
        settled = not stale and (now - stable_since >= args.settle)
        stale_pass_settled = (
            result == "pass"
            and bool(stale)
            and stale_pass_since is not None
            and (now - stale_pass_since >= effective_stale_pass_grace)
        )
        if result == "fail" and (settled or now >= deadline):
            stale_note = f" (stale vs latest shard completion: {', '.join(stale)})" if stale else ""
            print(f"::error::Codecov red on PR head{stale_note}: {', '.join(failing)} (patch target 80%, project threshold 0.5%). Add tests, then push.")
            return 1
        if result == "pass" and (settled or stale_pass_settled):
            note = " (unchanged after late-shard grace)" if stale_pass_settled else ""
            print(f"Codecov green{note}: {states}")
            return 0
        if now >= deadline:
            if result == "pass":
                print(f"Codecov green (not settled): {states}")
            elif strict:
                print(f"::error::PR changes Java main sources but Codecov is not final ({states or 'none posted'}). Re-run the gate once Codecov reports.")
                return 1
            else:
                print(f"::warning::Codecov not final before deadline ({states or 'none posted'}); no Java main change, not blocking")
            return 0
        time.sleep(args.interval)


if __name__ == "__main__":
    sys.exit(main())
