#!/usr/bin/env python3
"""Infer and optionally apply a release-note classification label from PR title (#8748).

Runs on same-repo PRs inside `.github/workflows/release-note-governance.yml`
before `validate_release_notes.py` when no classification label is set yet,
avoiding stalls on `fix:` / `feat:` / `chore:` PRs without overriding human
labels or weakening release-note governance.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess  # nosec B404 - invokes absolute gh with fixed REST argv.
import sys
import urllib.parse
from pathlib import Path

_HEX_SHA = re.compile(r"^[0-9a-f]{40}$")

CLASSIFICATION_LABELS = frozenset(
    {"breaking-change", "enhancement", "bug", "skip-release-notes"}
)
_CONVENTIONAL_TITLE = re.compile(
    r"^(?P<type>[a-z]+)(?:\((?P<scope>[^()\s][^()]*)\))?(?P<bang>!)?: (?P<subject>\S.*)$"
)
_TYPE_TO_LABEL: dict[str, str] = {
    "fix": "bug",
    "security": "bug",
    "revert": "bug",
    "feat": "enhancement",
    "perf": "enhancement",
    "chore": "skip-release-notes",
    "ci": "skip-release-notes",
    "docs": "skip-release-notes",
    "test": "skip-release-notes",
    "refactor": "skip-release-notes",
    "build": "skip-release-notes",
    "deps": "skip-release-notes",
    "harness": "skip-release-notes",
    "skills": "skip-release-notes",
    "lessons": "skip-release-notes",
}


def infer_labels(title: str) -> tuple[str, ...]:
    """Map a conventional PR title to classification + optional supplemental labels."""
    match = _CONVENTIONAL_TITLE.match(title.strip())
    if not match:
        return ()
    kind = match.group("type")
    classification = _TYPE_TO_LABEL.get(kind)
    if classification is None:
        return ()
    if match.group("bang") == "!":
        return ("breaking-change",)
    if kind == "perf":
        return (classification, "performance")
    return (classification,)


def infer_classification_label(title: str) -> str | None:
    """Map a conventional PR title to a single classification label, or None."""
    labels = infer_labels(title)
    return labels[0] if labels else None


def _is_bot(pull_request: dict) -> bool:
    user = pull_request.get("user")
    user = user if isinstance(user, dict) else {}
    login = str(user.get("login") or "").casefold()
    return str(user.get("type") or "").casefold() == "bot" or login.endswith("[bot]")


def _label_names(pull_request: dict) -> set[str]:
    return {
        str(label.get("name"))
        for label in pull_request.get("labels", [])
        if isinstance(label, dict) and label.get("name")
    }


def _is_same_repo(pull_request: dict, repository: str) -> bool:
    if pull_request.get("isCrossRepository") is True:
        return False
    head = pull_request.get("head")
    if not isinstance(head, dict):
        return False
    head_repo = head.get("repo")
    if not isinstance(head_repo, dict):
        return False
    head_name = str(head_repo.get("full_name") or "").strip()
    return bool(head_name) and head_name.casefold() == repository.strip().casefold()


def is_cross_repository_pr(event: dict, *, repository: str = "") -> bool:
    """Return True when the PR originates from a fork / cross-repository head."""
    pull_request = event.get("pull_request")
    if not isinstance(pull_request, dict):
        return False
    explicit = pull_request.get("isCrossRepository")
    if explicit is True:
        return True
    if explicit is False:
        return False
    head = pull_request.get("head")
    base = pull_request.get("base")
    base_repo = ""
    if isinstance(base, dict) and isinstance(base.get("repo"), dict):
        base_repo = str(base["repo"].get("full_name") or "").strip()
    if not base_repo:
        base_repo = repository.strip()
    if not base_repo or not isinstance(head, dict):
        return False
    head_repo = head.get("repo")
    if head_repo is None:
        return "repo" in head
    if not isinstance(head_repo, dict):
        return False
    head_name = str(head_repo.get("full_name") or "").strip()
    return bool(head_name) and head_name.casefold() != base_repo.casefold()


def infer_fork_advisory(event: dict, *, repository: str = "") -> str | None:
    """Return a non-mutating advisory for an unlabeled cross-repo fork PR (#8827)."""
    pull_request = event.get("pull_request")
    if not isinstance(pull_request, dict) or _is_bot(pull_request):
        return None
    if not is_cross_repository_pr(event, repository=repository):
        return None
    if _label_names(pull_request) & CLASSIFICATION_LABELS:
        return None
    inferred = infer_labels(str(pull_request.get("title") or ""))
    if not inferred:
        return None
    return (
        "Fork PR advisory (read-only token; no label write attempted): "
        f"inferred {', '.join(inferred)} from conventional title"
    )


AUTO_LABEL_ACTIONS = frozenset({"opened", "reopened"})


def fetch_live_labels(repository: str, pr_number: int) -> set[str] | None:
    """Read live PR labels via gh REST API; return None on failure (fail closed)."""
    executable = shutil.which("gh")
    if executable is None:
        return None
    completed = subprocess.run(  # nosec B603 - absolute gh, fixed REST API argv.
        [executable, "api", f"repos/{repository}/issues/{pr_number}/labels", "--jq", ".[].name"],
        capture_output=True,
        text=True,
        check=False,
    )
    if completed.returncode != 0:
        return None
    return {line.strip() for line in completed.stdout.splitlines() if line.strip()}


def apply_labels(repository: str, pr_number: int, labels: tuple[str, ...]) -> bool:
    """Apply labels via GitHub REST API (avoids Projects-classic GraphQL)."""
    executable = shutil.which("gh")
    if executable is None or not labels:
        return False
    cmd = [
        executable,
        "api",
        "-X",
        "POST",
        f"repos/{repository}/issues/{pr_number}/labels",
    ]
    for label in labels:
        cmd.extend(["-f", f"labels[]={label}"])
    completed = subprocess.run(  # nosec B603 - absolute gh, fixed REST API argv.
        cmd,
        capture_output=True,
        text=True,
        check=False,
    )
    if completed.returncode != 0:
        err_line = " ".join((completed.stderr or "").splitlines()).strip()[:200]
        detail = f": {err_line}" if err_line else ""
        print(
            f"Warning: failed to apply release-note labels to {repository}#{pr_number} "
            f"(gh exit {completed.returncode}){detail}",
            file=sys.stderr,
        )
        return False
    return True


def _is_eligible_action(event: dict) -> bool:
    action = str(event.get("action") or "").strip().lower()
    if action in AUTO_LABEL_ACTIONS:
        return True
    if action == "edited":
        changes = event.get("changes")
        pull_request = event.get("pull_request")
        if not isinstance(changes, dict) or not isinstance(pull_request, dict):
            return False
        title_change = changes.get("title")
        if not isinstance(title_change, dict):
            return False
        return str(title_change.get("from") or "").strip() != str(pull_request.get("title") or "").strip()
    return False


def maybe_auto_label(
    event: dict,
    *,
    repository: str,
    fetcher=fetch_live_labels,
    applier=apply_labels,
) -> tuple[str, ...] | None:
    """Infer and apply classification (+ supplemental) labels on opened/reopened/title-edited same-repo PRs."""
    if not _is_eligible_action(event):
        return None
    pull_request = event.get("pull_request")
    if not isinstance(pull_request, dict) or _is_bot(pull_request):
        return None
    if not repository or not _is_same_repo(pull_request, repository):
        return None
    number = pull_request.get("number")
    if isinstance(number, bool) or not isinstance(number, int) or number <= 0:
        return None

    existing = _label_names(pull_request)
    if existing & CLASSIFICATION_LABELS:
        return None
    live = fetcher(repository, number)
    if live is None or (live & CLASSIFICATION_LABELS):
        return None

    inferred = infer_labels(str(pull_request.get("title") or ""))
    if not inferred:
        return None
    to_apply = tuple(label for label in inferred if label not in live)
    if not to_apply:
        return None
    return to_apply if applier(repository, number, to_apply) else None


def fetch_pull_request(repository: str, pr_number: int) -> dict | None:
    """Fetch live pull request metadata via GitHub REST API; return None on failure."""
    executable = shutil.which("gh")
    if executable is None or not repository or isinstance(pr_number, bool) or pr_number <= 0:
        return None
    completed = subprocess.run(  # nosec B603 - absolute gh, fixed REST API argv.
        [executable, "api", f"repos/{repository}/pulls/{pr_number}"],
        capture_output=True,
        text=True,
        check=False,
    )
    if completed.returncode != 0:
        print(
            f"Warning: failed to fetch pull request {repository}#{pr_number} "
            f"(gh exit {completed.returncode})",
            file=sys.stderr,
        )
        return None
    try:
        payload = json.loads(completed.stdout)
    except ValueError:
        return None
    return payload if isinstance(payload, dict) else None


def has_unlabeled_classification_event(repository: str, pr_number: int) -> bool | None:
    """Return True if a classification label was ever removed from the PR; None on API failure (fail closed)."""
    executable = shutil.which("gh")
    if executable is None or not repository or isinstance(pr_number, bool) or pr_number <= 0:
        return None
    query = urllib.parse.urlencode({"per_page": 100})
    completed = subprocess.run(  # nosec B603 - absolute gh, fixed REST API argv.
        [executable, "api", "--paginate", "--slurp", f"repos/{repository}/issues/{pr_number}/events?{query}"],
        capture_output=True,
        text=True,
        check=False,
    )
    if completed.returncode != 0:
        print(
            f"Warning: failed to inspect label history for {repository}#{pr_number} "
            f"(gh exit {completed.returncode})",
            file=sys.stderr,
        )
        return None
    try:
        pages = json.loads(completed.stdout)
    except ValueError:
        return None
    if not isinstance(pages, list):
        return None
    for page in pages:
        items = page if isinstance(page, list) else [page]
        for item in items:
            if not isinstance(item, dict) or item.get("event") != "unlabeled":
                continue
            label = item.get("label")
            if isinstance(label, dict) and str(label.get("name") or "") in CLASSIFICATION_LABELS:
                return True
    return False


def find_fork_pull_request_number(
    repository: str,
    head_sha: str,
    head_branch: str,
    *,
    head_owner: str = "",
) -> int | None:
    """Resolve the single open cross-repo PR matching ``head_sha`` and ``head_branch``."""
    executable = shutil.which("gh")
    normalized_sha = head_sha.strip().lower()
    if executable is None or not repository or not _HEX_SHA.fullmatch(normalized_sha) or not head_branch:
        return None
    params: dict[str, object] = {"state": "open", "per_page": 100}
    if head_owner.strip():
        params["head"] = f"{head_owner.strip()}:{head_branch}"
    query = urllib.parse.urlencode(params)
    completed = subprocess.run(  # nosec B603 - absolute gh, fixed REST API argv.
        [executable, "api", "--paginate", "--slurp", f"repos/{repository}/pulls?{query}"],
        capture_output=True,
        text=True,
        check=False,
    )
    if completed.returncode != 0:
        print(
            f"Warning: failed to list open pull requests for {repository} "
            f"(gh exit {completed.returncode})",
            file=sys.stderr,
        )
        return None
    try:
        pages = json.loads(completed.stdout)
    except ValueError:
        return None
    if not isinstance(pages, list):
        return None
    matches: list[int] = []
    for page in pages:
        items = page if isinstance(page, list) else [page]
        for item in items:
            if not isinstance(item, dict) or item.get("state") != "open":
                continue
            head = item.get("head")
            if not isinstance(head, dict):
                continue
            if str(head.get("sha") or "").strip().lower() != normalized_sha or str(head.get("ref") or "") != head_branch:
                continue
            if not is_cross_repository_pr({"pull_request": item}, repository=repository):
                continue
            number = item.get("number")
            if isinstance(number, int) and not isinstance(number, bool) and number > 0:
                matches.append(number)
    return matches[0] if len(matches) == 1 else None


def _workflow_run_head_owner(workflow_run: dict) -> str:
    head_repo = workflow_run.get("head_repository")
    if not isinstance(head_repo, dict):
        return ""
    owner = head_repo.get("owner")
    if isinstance(owner, dict) and str(owner.get("login") or "").strip():
        return str(owner["login"]).strip()
    full_name = str(head_repo.get("full_name") or "").strip()
    if "/" in full_name:
        return full_name.split("/", 1)[0].strip()
    return ""


def _workflow_run_is_cross_repo(workflow_run: dict, repository: str) -> bool:
    head_repo = workflow_run.get("head_repository")
    if head_repo is None:
        return "head_repository" in workflow_run
    if not isinstance(head_repo, dict):
        return False
    head_name = str(head_repo.get("full_name") or "").strip()
    return bool(head_name) and head_name.casefold() != repository.strip().casefold()


def _resolve_workflow_run_pr_number(
    workflow_run: dict,
    *,
    repository: str,
    head_sha: str,
    head_branch: str,
    pr_finder,
) -> int | None:
    prs = workflow_run.get("pull_requests")
    if isinstance(prs, list) and len(prs) == 1 and isinstance(prs[0], dict):
        number = prs[0].get("number")
        if isinstance(number, int) and not isinstance(number, bool) and number > 0:
            return number
        return None
    if isinstance(prs, list) and len(prs) > 1:
        return None
    head_owner = _workflow_run_head_owner(workflow_run)
    try:
        return pr_finder(repository, head_sha, head_branch, head_owner=head_owner)
    except TypeError:
        return pr_finder(repository, head_sha, head_branch)


def maybe_auto_label_workflow_run(
    event: dict,
    *,
    repository: str,
    pr_finder=find_fork_pull_request_number,
    pr_fetcher=fetch_pull_request,
    unlabeled_checker=has_unlabeled_classification_event,
    applier=apply_labels,
) -> tuple[str, ...] | None:
    """Safely infer and apply classification labels on a cross-repo fork PR from workflow_run metadata (#8831)."""
    workflow_run = event.get("workflow_run")
    if not isinstance(workflow_run, dict) or not repository:
        return None
    if str(workflow_run.get("event") or "").strip().lower() != "pull_request":
        return None
    if not _workflow_run_is_cross_repo(workflow_run, repository):
        return None
    head_sha = str(workflow_run.get("head_sha") or "").strip().lower()
    head_branch = str(workflow_run.get("head_branch") or "").strip()
    if not _HEX_SHA.fullmatch(head_sha) or not head_branch:
        return None

    pr_number = _resolve_workflow_run_pr_number(
        workflow_run,
        repository=repository,
        head_sha=head_sha,
        head_branch=head_branch,
        pr_finder=pr_finder,
    )
    if pr_number is None:
        return None

    live_pr = pr_fetcher(repository, pr_number)
    if not isinstance(live_pr, dict) or _is_bot(live_pr):
        return None
    if str(live_pr.get("state") or "").strip().lower() != "open":
        return None
    live_head = live_pr.get("head")
    if not isinstance(live_head, dict) or str(live_head.get("sha") or "").strip().lower() != head_sha:
        return None
    if not is_cross_repository_pr({"pull_request": live_pr}, repository=repository):
        return None

    live_labels = _label_names(live_pr)
    if live_labels & CLASSIFICATION_LABELS:
        return None

    was_unlabeled = unlabeled_checker(repository, pr_number)
    if was_unlabeled is None or was_unlabeled:
        return None

    inferred = infer_labels(str(live_pr.get("title") or ""))
    if not inferred:
        return None
    to_apply = tuple(label for label in inferred if label not in live_labels)
    if not to_apply:
        return None
    return to_apply if applier(repository, pr_number, to_apply) else None


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--event", type=Path)
    group.add_argument("--workflow-run-event", type=Path)
    args = parser.parse_args(argv)

    event_path = args.workflow_run_event if args.workflow_run_event is not None else args.event
    if not event_path.is_file():
        return 0
    try:
        event = json.loads(event_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError, ValueError):
        return 0

    repository = os.environ.get("GITHUB_REPOSITORY", "").strip()
    if args.workflow_run_event is not None:
        applied = maybe_auto_label_workflow_run(event, repository=repository)
        if applied:
            print(f"Auto-applied fork PR release-note labels: {', '.join(applied)}")
        return 0

    applied = maybe_auto_label(event, repository=repository)
    if applied:
        print(f"Auto-applied release-note labels: {', '.join(applied)}")
    else:
        advisory = infer_fork_advisory(event, repository=repository)
        if advisory:
            print(advisory)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
