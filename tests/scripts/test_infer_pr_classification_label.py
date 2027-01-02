"""Unit tests for conventional-commit release-note label inference (#8748)."""

from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import yaml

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

    def test_workflow_run_autolabels_fork_pr_via_payload_or_sha_lookup(self) -> None:
        sha = "a" * 40
        applied: list[tuple[str, int, tuple[str, ...]]] = []

        def fake_apply(repo: str, num: int, labels: tuple[str, ...]) -> bool:
            applied.append((repo, num, labels))
            return True

        live_pr = {
            "number": 8842,
            "state": "open",
            "title": "perf(api): avoid re-parsing JSON",
            "user": {"login": "community", "type": "User"},
            "labels": [{"name": "module:shaft-engine"}],
            "head": {"sha": sha, "ref": "perf-json", "repo": {"full_name": "community/shaft"}},
            "base": {"repo": {"full_name": "AutomatestHQ/shaft"}},
        }

        # Case 1: workflow_run.pull_requests is empty (GitHub default for cross-repo forks)
        fork_wr_empty_prs = {
            "workflow_run": {
                "event": "pull_request",
                "head_sha": sha,
                "head_branch": "perf-json",
                "head_repository": {"full_name": "community/shaft"},
                "pull_requests": [],
            }
        }
        result = infer.maybe_auto_label_workflow_run(
            fork_wr_empty_prs,
            repository="AutomatestHQ/shaft",
            pr_finder=lambda repo, s, branch, head_owner="": 8842
            if (repo == "AutomatestHQ/shaft" and s == sha and branch == "perf-json" and head_owner == "community")
            else None,
            pr_fetcher=lambda _repo, num: live_pr if num == 8842 else None,
            unlabeled_checker=lambda _repo, num: False if num == 8842 else None,
            applier=fake_apply,
        )
        self.assertEqual(("enhancement", "performance"), result)

        # Case 2: workflow_run.pull_requests has 1 PR and deleted fork repo (None)
        fork_wr_direct = {
            "workflow_run": {
                "event": "pull_request",
                "head_sha": sha,
                "head_branch": "fix-bug",
                "head_repository": None,
                "pull_requests": [{"number": 8843}],
            }
        }
        live_deleted_fork = {
            "number": 8843,
            "state": "open",
            "title": "fix: preserve session config",
            "user": {"login": "community", "type": "User"},
            "labels": [],
            "head": {"sha": sha, "ref": "fix-bug", "repo": None},
            "base": {"repo": {"full_name": "AutomatestHQ/shaft"}},
        }
        result2 = infer.maybe_auto_label_workflow_run(
            fork_wr_direct,
            repository="AutomatestHQ/shaft",
            pr_finder=lambda *_a, **_kw: self.fail("should not invoke pr_finder when pull_requests has 1 entry"),
            pr_fetcher=lambda _repo, num: live_deleted_fork if num == 8843 else None,
            unlabeled_checker=lambda _repo, num: False if num == 8843 else None,
            applier=fake_apply,
        )
        self.assertEqual(("bug",), result2)
        self.assertEqual(
            [
                ("AutomatestHQ/shaft", 8842, ("enhancement", "performance")),
                ("AutomatestHQ/shaft", 8843, ("bug",)),
            ],
            applied,
        )

    def test_workflow_run_fails_closed_on_same_repo_stale_closed_labeled_bot_or_ambiguous(self) -> None:
        sha = "b" * 40
        applied: list[tuple[str, ...]] = []

        def fake_apply(_repo: str, _num: int, labels: tuple[str, ...]) -> bool:
            applied.append(labels)
            return True

        base_pr = {
            "number": 99,
            "state": "open",
            "title": "fix: valid conventional title",
            "user": {"login": "community", "type": "User"},
            "labels": [],
            "head": {"sha": sha, "ref": "branch", "repo": {"full_name": "community/shaft"}},
            "base": {"repo": {"full_name": "AutomatestHQ/shaft"}},
        }
        base_wr = {
            "workflow_run": {
                "event": "pull_request",
                "head_sha": sha,
                "head_branch": "branch",
                "head_repository": {"full_name": "community/shaft"},
                "pull_requests": [{"number": 99}],
            }
        }

        # Same-repo workflow_run ignored
        same_repo_wr = json.loads(json.dumps(base_wr))
        same_repo_wr["workflow_run"]["head_repository"] = {"full_name": "AutomatestHQ/shaft"}
        self.assertIsNone(
            infer.maybe_auto_label_workflow_run(
                same_repo_wr, repository="AutomatestHQ/shaft", pr_fetcher=lambda *_a: base_pr, applier=fake_apply
            )
        )

        # Non-pull_request workflow_run ignored
        push_wr = json.loads(json.dumps(base_wr))
        push_wr["workflow_run"]["event"] = "push"
        self.assertIsNone(
            infer.maybe_auto_label_workflow_run(
                push_wr, repository="AutomatestHQ/shaft", pr_fetcher=lambda *_a: base_pr, applier=fake_apply
            )
        )

        # Ambiguous pull_requests list ignored
        ambig_wr = json.loads(json.dumps(base_wr))
        ambig_wr["workflow_run"]["pull_requests"] = [{"number": 99}, {"number": 100}]
        self.assertIsNone(
            infer.maybe_auto_label_workflow_run(
                ambig_wr, repository="AutomatestHQ/shaft", pr_fetcher=lambda *_a: base_pr, applier=fake_apply
            )
        )

        # Stale head SHA ignored
        stale_pr = json.loads(json.dumps(base_pr))
        stale_pr["head"]["sha"] = "c" * 40
        self.assertIsNone(
            infer.maybe_auto_label_workflow_run(
                base_wr, repository="AutomatestHQ/shaft", pr_fetcher=lambda *_a: stale_pr, applier=fake_apply
            )
        )

        # Closed PR ignored
        closed_pr = json.loads(json.dumps(base_pr))
        closed_pr["state"] = "closed"
        self.assertIsNone(
            infer.maybe_auto_label_workflow_run(
                base_wr, repository="AutomatestHQ/shaft", pr_fetcher=lambda *_a: closed_pr, applier=fake_apply
            )
        )

        # Already labeled live PR ignored
        labeled_pr = json.loads(json.dumps(base_pr))
        labeled_pr["labels"] = [{"name": "enhancement"}]
        self.assertIsNone(
            infer.maybe_auto_label_workflow_run(
                base_wr, repository="AutomatestHQ/shaft", pr_fetcher=lambda *_a: labeled_pr, applier=fake_apply
            )
        )

        # Bot PR ignored
        bot_pr = json.loads(json.dumps(base_pr))
        bot_pr["user"] = {"login": "dependabot[bot]", "type": "Bot"}
        self.assertIsNone(
            infer.maybe_auto_label_workflow_run(
                base_wr, repository="AutomatestHQ/shaft", pr_fetcher=lambda *_a: bot_pr, applier=fake_apply
            )
        )

        # Non-conventional title ignored
        bad_title_pr = json.loads(json.dumps(base_pr))
        bad_title_pr["title"] = "Update stuff"
        self.assertIsNone(
            infer.maybe_auto_label_workflow_run(
                base_wr,
                repository="AutomatestHQ/shaft",
                pr_fetcher=lambda *_a: bad_title_pr,
                unlabeled_checker=lambda *_a: False,
                applier=fake_apply,
            )
        )

        # Previously unlabeled classification label ignored (respects maintainer curation)
        self.assertIsNone(
            infer.maybe_auto_label_workflow_run(
                base_wr,
                repository="AutomatestHQ/shaft",
                pr_fetcher=lambda *_a: base_pr,
                unlabeled_checker=lambda *_a: True,
                applier=fake_apply,
            )
        )

        # Failed label-history lookup fails closed
        self.assertIsNone(
            infer.maybe_auto_label_workflow_run(
                base_wr,
                repository="AutomatestHQ/shaft",
                pr_fetcher=lambda *_a: base_pr,
                unlabeled_checker=lambda *_a: None,
                applier=fake_apply,
            )
        )

        self.assertEqual([], applied)

    def test_find_fork_pull_request_number_and_unlabeled_history_direct(self) -> None:
        sha = "e" * 40
        upper_sha = sha.upper()
        fork_pr = {
            "number": 701,
            "state": "open",
            "head": {"sha": upper_sha, "ref": "fix-x", "repo": {"full_name": "alice/shaft"}},
            "base": {"repo": {"full_name": "AutomatestHQ/shaft"}},
        }
        same_repo_pr = {
            "number": 702,
            "state": "open",
            "head": {"sha": sha, "ref": "fix-x", "repo": {"full_name": "AutomatestHQ/shaft"}},
            "base": {"repo": {"full_name": "AutomatestHQ/shaft"}},
        }
        dup_fork_pr = {
            "number": 703,
            "state": "open",
            "head": {"sha": sha, "ref": "fix-x", "repo": {"full_name": "bob/shaft"}},
            "base": {"repo": {"full_name": "AutomatestHQ/shaft"}},
        }
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            stub_bin = tmp_path / "bin"
            stub_bin.mkdir()
            mode_file = tmp_path / "mode.txt"
            log_path = tmp_path / "gh.log"
            stub_gh = stub_bin / "gh"
            stub_gh.write_text(
                f"#!/usr/bin/env python3\n"
                f"import json, sys\n"
                f"args = sys.argv[1:]\n"
                f"with open({str(log_path)!r}, 'a', encoding='utf-8') as f:\n"
                f"    f.write(json.dumps(args) + '\\n')\n"
                f"mode = open({str(mode_file)!r}, encoding='utf-8').read().strip()\n"
                f"if mode == 'single':\n"
                f"    print(json.dumps([[{json.dumps(same_repo_pr)}], [{json.dumps(fork_pr)}]]))\n"
                f"elif mode == 'ambiguous':\n"
                f"    print(json.dumps([[{json.dumps(fork_pr)}, {json.dumps(dup_fork_pr)}]]))\n"
                f"elif mode == 'unlabeled-class':\n"
                f"    print(json.dumps([[{{'event': 'unlabeled', 'label': {{'name': 'bug'}}}}]]))\n"
                f"elif mode == 'unlabeled-other':\n"
                f"    print(json.dumps([[{{'event': 'unlabeled', 'label': {{'name': 'module:shaft-engine'}}}}]]))\n"
                f"else:\n"
                f"    sys.exit(1)\n",
                encoding="utf-8",
            )
            stub_gh.chmod(0o755)
            old_path = os.environ.get("PATH", "")
            os.environ["PATH"] = f"{stub_bin}{os.pathsep}{old_path}"
            try:
                mode_file.write_text("single", encoding="utf-8")
                self.assertEqual(
                    701,
                    infer.find_fork_pull_request_number("AutomatestHQ/shaft", sha, "fix-x", head_owner="alice"),
                )
                mode_file.write_text("ambiguous", encoding="utf-8")
                self.assertIsNone(infer.find_fork_pull_request_number("AutomatestHQ/shaft", sha, "fix-x"))
                mode_file.write_text("fail", encoding="utf-8")
                self.assertIsNone(infer.find_fork_pull_request_number("AutomatestHQ/shaft", sha, "fix-x"))
                self.assertIsNone(infer.has_unlabeled_classification_event("AutomatestHQ/shaft", 701))
                mode_file.write_text("unlabeled-class", encoding="utf-8")
                self.assertTrue(infer.has_unlabeled_classification_event("AutomatestHQ/shaft", 701))
                mode_file.write_text("unlabeled-other", encoding="utf-8")
                self.assertFalse(infer.has_unlabeled_classification_event("AutomatestHQ/shaft", 701))
            finally:
                os.environ["PATH"] = old_path
            calls = [json.loads(line) for line in log_path.read_text(encoding="utf-8").splitlines()]
            self.assertTrue(any("head=alice%3Afix-x" in arg for arg in calls[0]), calls[0])

    def test_cli_workflow_run_event_end_to_end_applies_fork_label_via_rest_api(self) -> None:
        sha = "d" * 40
        event_payload = {
            "workflow_run": {
                "event": "pull_request",
                "head_sha": sha,
                "head_branch": "fork-fix",
                "head_repository": {"full_name": "contributor/shaft"},
                "pull_requests": [],
            }
        }
        live_pr = {
            "number": 8899,
            "state": "open",
            "title": "fix(engine): guard null reporter",
            "user": {"login": "contributor", "type": "User"},
            "labels": [],
            "head": {"sha": sha, "ref": "fork-fix", "repo": {"full_name": "contributor/shaft"}},
            "base": {"repo": {"full_name": "AutomatestHQ/shaft"}},
        }
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            event_path = tmp_path / "workflow_run.json"
            event_path.write_text(json.dumps(event_payload), encoding="utf-8")
            log_path = tmp_path / "gh.log"
            stub_bin = tmp_path / "bin"
            stub_bin.mkdir()
            stub_gh = stub_bin / "gh"
            stub_gh.write_text(
                f"#!/usr/bin/env python3\n"
                f"import json, sys\n"
                f"args = sys.argv[1:]\n"
                f"with open({str(log_path)!r}, 'a', encoding='utf-8') as f:\n"
                f"    f.write(json.dumps(args) + '\\n')\n"
                f"if any('pulls?state=open' in a for a in args):\n"
                f"    print(json.dumps([[{json.dumps(live_pr)}]]))\n"
                f"elif any('pulls/8899' in a for a in args):\n"
                f"    print(json.dumps({json.dumps(live_pr)}))\n"
                f"elif any('issues/8899/events' in a for a in args):\n"
                f"    print(json.dumps([[]]))\n"
                f"elif 'POST' in args and any('issues/8899/labels' in a for a in args):\n"
                f"    print('[]')\n"
                f"else:\n"
                f"    sys.exit(1)\n",
                encoding="utf-8",
            )
            stub_gh.chmod(0o755)
            env = {
                **os.environ,
                "GITHUB_REPOSITORY": "AutomatestHQ/shaft",
                "PATH": f"{stub_bin}{os.pathsep}{os.environ.get('PATH', '')}",
            }
            proc = subprocess.run(
                [
                    sys.executable,
                    str(ROOT / "scripts/ci/infer_pr_classification_label.py"),
                    "--workflow-run-event",
                    str(event_path),
                ],
                cwd=ROOT,
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(0, proc.returncode, proc.stderr)
            self.assertIn("Auto-applied fork PR release-note labels: bug", proc.stdout)
            calls = [json.loads(line) for line in log_path.read_text(encoding="utf-8").splitlines()]
            self.assertTrue(
                any("POST" in call and "repos/AutomatestHQ/shaft/issues/8899/labels" in call and "labels[]=bug" in call for call in calls),
                calls,
            )
            self.assertTrue(
                any("head=contributor%3Afork-fix" in arg for call in calls for arg in call),
                calls,
            )

    def test_release_note_fork_autolabel_workflow_is_metadata_only_and_zizmor_clean(self) -> None:
        wf_path = ROOT / ".github/workflows/release-note-fork-autolabel.yml"
        raw = wf_path.read_text(encoding="utf-8")
        self.assertIn("zizmor: ignore[dangerous-triggers]", raw)
        doc = yaml.safe_load(raw)
        on_section = doc.get("on", doc.get(True))
        self.assertEqual(["Release-note governance"], on_section["workflow_run"]["workflows"])
        self.assertEqual(["completed"], on_section["workflow_run"]["types"])
        self.assertEqual({}, doc["permissions"])
        self.assertFalse(doc["concurrency"]["cancel-in-progress"])
        self.assertIn("github.event.workflow_run.head_sha", doc["concurrency"]["group"])
        job = doc["jobs"]["autolabel-fork-pr"]
        self.assertIn("timeout-minutes", job)
        self.assertEqual({"contents": "read", "issues": "write", "pull-requests": "read"}, job["permissions"])
        self.assertIn("head_repository.full_name != github.repository", job["if"])
        for step in job["steps"]:
            if "actions/checkout@" in step.get("uses", ""):
                self.assertEqual("${{ github.event.repository.default_branch }}", step["with"]["ref"])
                self.assertFalse(step["with"]["persist-credentials"])
            if "run" in step:
                self.assertNotIn("${{", step["run"])
                self.assertIn("--workflow-run-event", step["run"])

    def test_apply_labels_surfaces_sanitized_stderr_and_governance_has_pr_write(self) -> None:
        wf = yaml.safe_load((ROOT / ".github/workflows/release-note-governance.yml").read_text(encoding="utf-8"))
        self.assertEqual(
            "write",
            wf["jobs"]["release-governance"]["permissions"]["pull-requests"],
        )
        with tempfile.TemporaryDirectory() as tmp:
            stub_bin = Path(tmp) / "bin"
            stub_bin.mkdir()
            stub_gh = stub_bin / "gh"
            stub_gh.write_text("#!/bin/sh\necho 'HTTP 403:\nResource not accessible' >&2\nexit 1\n", encoding="utf-8")
            stub_gh.chmod(0o755)
            old_path = os.environ.get("PATH", "")
            os.environ["PATH"] = f"{stub_bin}{os.pathsep}{old_path}"
            try:
                proc = subprocess.run(
                    [
                        sys.executable,
                        "-c",
                        "from scripts.ci.infer_pr_classification_label import apply_labels; "
                        "import sys; sys.exit(0 if not apply_labels('AutomatestHQ/shaft', 1, ('bug',)) else 2)",
                    ],
                    cwd=ROOT,
                    env=os.environ.copy(),
                    capture_output=True,
                    text=True,
                    check=False,
                )
            finally:
                os.environ["PATH"] = old_path
        self.assertEqual(0, proc.returncode, proc.stderr)
        self.assertIn("gh exit 1", proc.stderr)
        self.assertIn("HTTP 403: Resource not accessible", proc.stderr)
        self.assertNotIn("\nResource not accessible", proc.stderr)


if __name__ == "__main__":
    unittest.main()
