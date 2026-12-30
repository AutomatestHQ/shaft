"""Unit tests for conventional-commit release-note label inference (#8748)."""

from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import sys as _sys; from pathlib import Path as _Path; _sys.path.insert(0, str(_Path(__file__).resolve().parents[2]))  # noqa: E402,E702 - self-locating under python3 -I (#7197)
from scripts.ci import infer_pr_classification_label as infer


ROOT = Path(__file__).resolve().parents[2]


def _event(
    title: str,
    *,
    action: str = "opened",
    labels: tuple[str, ...] = (),
    repo: str = "AutomatestHQ/shaft",
    user_type: str = "User",
    login: str = "contributor",
    number: int = 42,
) -> dict:
    return {
        "action": action,
        "pull_request": {
            "number": number,
            "title": title,
            "user": {"login": login, "type": user_type},
            "labels": [{"name": label} for label in labels],
            "head": {"repo": {"full_name": repo}},
        },
    }


class InferPrClassificationLabelTest(unittest.TestCase):
    def test_conventional_prefixes_map_to_expected_labels(self) -> None:
        self.assertEqual("bug", infer.infer_classification_label("fix: repair stdio exit"))
        self.assertEqual("bug", infer.infer_classification_label("fix(shaft-mcp): clear SpotBugs finding"))
        self.assertEqual("bug", infer.infer_classification_label("security(mcp): enforce origin check"))
        self.assertEqual("enhancement", infer.infer_classification_label("feat(cli): add replay flags"))
        self.assertEqual("enhancement", infer.infer_classification_label("perf(shaft-mcp): lazy bean init"))
        self.assertEqual(("enhancement", "performance"), infer.infer_labels("perf(shaft-mcp): lazy bean init"))
        self.assertEqual("breaking-change", infer.infer_classification_label("feat(api)!: drop legacy method"))
        self.assertEqual("skip-release-notes", infer.infer_classification_label("ci: scope unit-test matrix"))
        self.assertEqual("skip-release-notes", infer.infer_classification_label("docs: update README"))
        self.assertIsNone(infer.infer_classification_label("Update some files"))
        self.assertEqual((), infer.infer_labels("wip!: experimental title"))
        self.assertIsNone(infer.infer_classification_label("foo!: unknown type"))

    def test_auto_label_applies_once_on_same_repo_unlabeled_pr(self) -> None:
        applied: list[tuple[str, int, tuple[str, ...]]] = []

        def fake_fetch(_repo: str, _num: int) -> set[str]:
            return set()

        def fake_apply(repo: str, num: int, labels: tuple[str, ...]) -> bool:
            applied.append((repo, num, labels))
            return True

        result = infer.maybe_auto_label(
            _event("fix(shaft-mcp): keep stdio server alive"),
            repository="AutomatestHQ/shaft",
            fetcher=fake_fetch,
            applier=fake_apply,
        )
        self.assertEqual(("bug",), result)
        perf_result = infer.maybe_auto_label(
            _event("perf(shaft-mcp): speed up startup", action="reopened"),
            repository="AutomatestHQ/shaft",
            fetcher=fake_fetch,
            applier=fake_apply,
        )
        self.assertEqual(("enhancement", "performance"), perf_result)
        title_edited_event = _event("feat(dashboard): modernize Caliber v2.1", action="edited")
        title_edited_event["changes"] = {"title": {"from": "WIP: modernize"}}
        edited_result = infer.maybe_auto_label(
            title_edited_event,
            repository="AutomatestHQ/shaft",
            fetcher=fake_fetch,
            applier=fake_apply,
        )
        self.assertEqual(("enhancement",), edited_result)
        self.assertEqual(
            [
                ("AutomatestHQ/shaft", 42, ("bug",)),
                ("AutomatestHQ/shaft", 42, ("enhancement", "performance")),
                ("AutomatestHQ/shaft", 42, ("enhancement",)),
            ],
            applied,
        )

    def test_auto_label_respects_actions_fetch_failures_existing_labels_forks_and_bots(self) -> None:
        applied: list[tuple[str, ...]] = []

        def fail_apply(_repo: str, _num: int, labels: tuple[str, ...]) -> bool:
            applied.append(labels)
            return True

        def live_has_enhancement(_repo: str, _num: int) -> set[str]:
            return {"enhancement"}

        def empty_live(_repo: str, _num: int) -> set[str]:
            return set()

        def failed_live(_repo: str, _num: int) -> None:
            return None

        for ignored_action in ("unlabeled", "labeled", "edited", "synchronize", ""):
            with self.subTest(action=ignored_action):
                self.assertIsNone(
                    infer.maybe_auto_label(
                        _event("fix: human changed labels", action=ignored_action),
                        repository="AutomatestHQ/shaft",
                        fetcher=empty_live,
                        applier=fail_apply,
                    )
                )
        noop_edited = _event("fix: unchanged title", action="edited")
        noop_edited["changes"] = {"title": {"from": "fix: unchanged title"}}
        self.assertIsNone(
            infer.maybe_auto_label(
                noop_edited,
                repository="AutomatestHQ/shaft",
                fetcher=empty_live,
                applier=fail_apply,
            )
        )
        whitespace_edited = _event("  fix: unchanged title  ", action="edited")
        whitespace_edited["changes"] = {"title": {"from": "fix: unchanged title"}}
        self.assertIsNone(
            infer.maybe_auto_label(
                whitespace_edited,
                repository="AutomatestHQ/shaft",
                fetcher=empty_live,
                applier=fail_apply,
            )
        )
        self.assertIsNone(
            infer.maybe_auto_label(
                _event("fix: live fetch failed", action="opened"),
                repository="AutomatestHQ/shaft",
                fetcher=failed_live,
                applier=fail_apply,
            )
        )
        self.assertIsNone(
            infer.maybe_auto_label(
                _event("fix: already labeled", labels=("enhancement",)),
                repository="AutomatestHQ/shaft",
                fetcher=empty_live,
                applier=fail_apply,
            )
        )
        self.assertIsNone(
            infer.maybe_auto_label(
                _event("fix: live labeled"),
                repository="AutomatestHQ/shaft",
                fetcher=live_has_enhancement,
                applier=fail_apply,
            )
        )
        self.assertIsNone(
            infer.maybe_auto_label(
                _event("fix: fork pr", repo="ExternalUser/SHAFT_ENGINE"),
                repository="AutomatestHQ/shaft",
                fetcher=empty_live,
                applier=fail_apply,
            )
        )
        self.assertIsNone(
            infer.maybe_auto_label(
                _event("fix: bot pr", user_type="Bot", login="dependabot[bot]"),
                repository="AutomatestHQ/shaft",
                fetcher=empty_live,
                applier=fail_apply,
            )
        )
        self.assertEqual([], applied)

    def test_cross_repository_detection_and_fork_advisory(self) -> None:
        fork_by_flag = {
            "action": "opened",
            "pull_request": {
                "number": 8822,
                "title": "fix(api): keep redirect config",
                "isCrossRepository": True,
                "user": {"login": "community", "type": "User"},
                "labels": [],
            },
        }
        self.assertTrue(infer.is_cross_repository_pr(fork_by_flag, repository="AutomatestHQ/shaft"))
        advisory = infer.infer_fork_advisory(fork_by_flag, repository="AutomatestHQ/shaft")
        self.assertIsNotNone(advisory)
        self.assertIn("bug", advisory)

        applied: list[tuple[str, ...]] = []
        self.assertIsNone(
            infer.maybe_auto_label(
                fork_by_flag,
                repository="AutomatestHQ/shaft",
                fetcher=lambda _r, _n: set(),
                applier=lambda _r, _n, labels: (applied.append(labels), True)[1],
            )
        )
        self.assertEqual([], applied)

        deleted_fork = {
            "action": "opened",
            "pull_request": {
                "number": 8823,
                "title": "feat!: drop old hook",
                "user": {"login": "community", "type": "User"},
                "labels": [],
                "head": {"repo": None},
                "base": {"repo": {"full_name": "AutomatestHQ/shaft"}},
            },
        }
        self.assertTrue(infer.is_cross_repository_pr(deleted_fork))
        self.assertIn("breaking-change", infer.infer_fork_advisory(deleted_fork) or "")

        same_repo = _event("fix: local branch", repo="AutomatestHQ/shaft")
        same_repo["pull_request"]["base"] = {"repo": {"full_name": "AutomatestHQ/shaft"}}
        self.assertFalse(infer.is_cross_repository_pr(same_repo, repository="AutomatestHQ/shaft"))
        self.assertIsNone(infer.infer_fork_advisory(same_repo, repository="AutomatestHQ/shaft"))

    def test_cli_fork_pr_emits_advisory_without_mutating_labels(self) -> None:
        payload = {
            "action": "opened",
            "pull_request": {
                "number": 8824,
                "title": "feat(cli): improve terminal streaming",
                "isCrossRepository": True,
                "user": {"login": "community", "type": "User"},
                "labels": [],
                "head": {"repo": {"full_name": "community/shaft"}},
                "base": {"repo": {"full_name": "AutomatestHQ/shaft"}},
            },
        }
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            event_path = tmp_path / "event.json"
            event_path.write_text(json.dumps(payload), encoding="utf-8")
            ro_bin = tmp_path / "ro-bin"
            ro_bin.mkdir()
            ro_gh = ro_bin / "gh"
            ro_gh.write_text("#!/bin/sh\necho 'HTTP 403' >&2\nexit 1\n", encoding="utf-8")
            ro_gh.chmod(0o755)
            env = {
                **os.environ,
                "GITHUB_REPOSITORY": "AutomatestHQ/shaft",
                "PATH": str(ro_bin),
            }
            proc = subprocess.run(
                [sys.executable, str(ROOT / "scripts/ci/infer_pr_classification_label.py"), "--event", str(event_path)],
                cwd=ROOT,
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(0, proc.returncode, proc.stderr)
            self.assertIn("Fork PR advisory", proc.stdout)
            self.assertIn("enhancement", proc.stdout)


if __name__ == "__main__":
    unittest.main()
