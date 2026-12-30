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
from pathlib import Path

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
    return completed.returncode == 0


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


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--event", type=Path, required=True)
    args = parser.parse_args(argv)

    if not args.event.is_file():
        return 0
    try:
        event = json.loads(args.event.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError, ValueError):
        return 0

    repository = os.environ.get("GITHUB_REPOSITORY", "").strip()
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
