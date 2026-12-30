"""Release-note configuration and pull-request classification tests."""

from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import sys as _sys; from pathlib import Path as _Path; _sys.path.insert(0, str(_Path(__file__).resolve().parents[2]))  # noqa: E402,E702 - self-locating under python3 -I (#7197)
from scripts.ci import validate_release_notes


ROOT = Path(__file__).resolve().parents[2]


class ValidateReleaseNotesTest(unittest.TestCase):
    def test_repository_release_configuration_is_curated(self):
        self.assertEqual(
            [],
            validate_release_notes.release_config_errors(ROOT / ".github/release.yml"),
        )

    def test_human_pull_request_requires_exactly_one_classification(self):
        for label in validate_release_notes.CLASSIFICATION_LABELS:
            with self.subTest(label=label):
                self.assertEqual([], validate_release_notes.pull_request_errors(self.event(label)))

        self.assertEqual(1, len(validate_release_notes.pull_request_errors(self.event())))
        self.assertEqual(
            1,
            len(validate_release_notes.pull_request_errors(self.event("bug", "enhancement"))),
        )

    def test_regression_is_supplemental_not_a_classification(self):
        self.assertEqual(
            [], validate_release_notes.pull_request_errors(self.event("bug", "regression"))
        )
        self.assertEqual(
            1, len(validate_release_notes.pull_request_errors(self.event("regression")))
        )

    def test_empty_event_labels_use_one_live_classification_label(self):
        event = self.event()
        self.assertEqual(
            [],
            validate_release_notes.event_label_errors(event, fetcher=lambda _pull: {"bug"}),
        )
        self.assertEqual(
            1,
            len(validate_release_notes.event_label_errors(event, fetcher=lambda _pull: set())),
        )
        self.assertEqual(
            1,
            len(
                validate_release_notes.event_label_errors(
                    event, fetcher=lambda _pull: {"bug", "enhancement"}
                )
            ),
        )
        self.assertEqual(
            [],
            validate_release_notes.pull_request_errors(self.event("bug"), live_labels=set()),
        )
        self.assertEqual(
            [],
            validate_release_notes.event_label_errors(
                self.event("regression"), fetcher=lambda _pull: {"regression", "bug"}
            ),
        )

    def test_bots_and_non_pull_request_events_are_exempt(self):
        bot = self.event()
        bot["pull_request"]["user"] = {"login": "dependabot[bot]", "type": "Bot"}
        self.assertEqual([], validate_release_notes.pull_request_errors(bot))
        self.assertEqual([], validate_release_notes.pull_request_errors({"ref": "refs/heads/main"}))

    def test_fork_pr_with_zero_labels_validates_conventional_titles_in_memory(self):
        cases = (
            ("fix: close local process stream on timeout", "bug"),
            ("feat(cli): add streaming telemetry", "enhancement"),
            ("feat!: drop deprecated legacy api", "breaking-change"),
            ("docs: update installation guide", "skip-release-notes"),
            ("chore(ci): refresh lockfile pins", "skip-release-notes"),
        )
        for title, expected_label in cases:
            with self.subTest(title=title):
                fork_event = self.fork_event(title, is_cross_repo=True)
                self.assertEqual(
                    [],
                    validate_release_notes.event_label_errors(
                        fork_event,
                        fetcher=lambda _pull: set(),
                        repository="AutomatestHQ/shaft",
                    ),
                )
                advisory = validate_release_notes.fork_classification_advisory(
                    fork_event,
                    live_labels=set(),
                    repository="AutomatestHQ/shaft",
                )
                self.assertIsNotNone(advisory)
                self.assertIn(expected_label, advisory)

    def test_fork_pr_via_head_base_repos_fails_closed_on_ambiguous_title_or_conflicting_labels(self):
        bad_title_event = self.fork_event("Update some files", is_cross_repo=None)
        errors = validate_release_notes.event_label_errors(
            bad_title_event,
            fetcher=lambda _pull: set(),
            repository="AutomatestHQ/shaft",
        )
        self.assertEqual(1, len(errors), errors)
        self.assertIn("conventional title", errors[0])

        conflicting_payload = self.fork_event("fix: valid title", "bug", "enhancement", is_cross_repo=True)
        self.assertEqual(1, len(validate_release_notes.pull_request_errors(conflicting_payload)))

        conflicting_live = self.fork_event("fix: valid title", is_cross_repo=True)
        self.assertEqual(
            1,
            len(
                validate_release_notes.event_label_errors(
                    conflicting_live,
                    fetcher=lambda _pull: {"bug", "enhancement"},
                    repository="AutomatestHQ/shaft",
                )
            ),
        )

        # Maintainer-applied single label takes precedence even with a non-conventional title.
        labeled_fork = self.fork_event("Update docs", "skip-release-notes", is_cross_repo=True)
        self.assertEqual([], validate_release_notes.pull_request_errors(labeled_fork))
        self.assertIsNone(validate_release_notes.fork_classification_advisory(labeled_fork))

        # Unknown type with `!` must not bypass as breaking-change.
        unknown_bang = self.fork_event("wip!: experiment", is_cross_repo=True)
        self.assertEqual(
            1,
            len(
                validate_release_notes.event_label_errors(
                    unknown_bang,
                    fetcher=lambda _pull: set(),
                    repository="AutomatestHQ/shaft",
                )
            ),
        )

        # GitHub API failure when checking live labels must fail closed on unlabeled fork PRs.
        api_error_fork = self.fork_event("fix: valid title", is_cross_repo=True)
        api_errors = validate_release_notes.event_label_errors(
            api_error_fork,
            fetcher=lambda _pull: None,
            repository="AutomatestHQ/shaft",
        )
        self.assertEqual(1, len(api_errors), api_errors)
        self.assertIn("failing closed", api_errors[0])

    def test_cli_end_to_end_fork_pr_with_readonly_token_simulation(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            valid_event = tmp_path / "fork-valid.json"
            valid_event.write_text(
                json.dumps(self.fork_event("fix(api): keep redirect config", is_cross_repo=True)),
                encoding="utf-8",
            )
            bad_event = tmp_path / "fork-bad.json"
            bad_event.write_text(
                json.dumps(self.fork_event("WIP random changes", is_cross_repo=True)),
                encoding="utf-8",
            )
            conflict_event = tmp_path / "fork-conflict.json"
            conflict_event.write_text(
                json.dumps(
                    self.fork_event("fix: conflict", "bug", "enhancement", is_cross_repo=True)
                ),
                encoding="utf-8",
            )
            # Simulate a read-only fork GITHUB_TOKEN: GET pulls/{n} succeeds with 0 labels; POST returns 403.
            ro_bin = tmp_path / "ro-bin"
            ro_bin.mkdir()
            ro_gh = ro_bin / "gh"
            ro_gh.write_text(
                "#!/bin/sh\n"
                "for arg in \"$@\"; do\n"
                "  if [ \"$arg\" = \"POST\" ]; then echo 'HTTP 403: Resource not accessible by integration' >&2; exit 1; fi\n"
                "done\n"
                "exit 0\n",
                encoding="utf-8",
            )
            ro_gh.chmod(0o755)
            ro_env = {
                **os.environ,
                "GITHUB_REPOSITORY": "AutomatestHQ/shaft",
                "PATH": str(ro_bin),
            }
            valid_proc = subprocess.run(
                [sys.executable, str(ROOT / "scripts/ci/validate_release_notes.py"), "--event", str(valid_event)],
                cwd=ROOT,
                env=ro_env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(0, valid_proc.returncode, valid_proc.stdout + valid_proc.stderr)
            self.assertIn("inferred 'bug'", valid_proc.stdout)

            bad_proc = subprocess.run(
                [sys.executable, str(ROOT / "scripts/ci/validate_release_notes.py"), "--event", str(bad_event)],
                cwd=ROOT,
                env=ro_env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(1, bad_proc.returncode, bad_proc.stdout + bad_proc.stderr)
            self.assertIn("release-note validation failed", bad_proc.stdout)

            conflict_proc = subprocess.run(
                [sys.executable, str(ROOT / "scripts/ci/validate_release_notes.py"), "--event", str(conflict_event)],
                cwd=ROOT,
                env=ro_env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(1, conflict_proc.returncode, conflict_proc.stdout + conflict_proc.stderr)

            # Simulate GitHub API failure (5xx / rate limit): validator must fail closed.
            fail_bin = tmp_path / "fail-bin"
            fail_bin.mkdir()
            fail_gh = fail_bin / "gh"
            fail_gh.write_text("#!/bin/sh\necho 'HTTP 502 Bad Gateway' >&2\nexit 1\n", encoding="utf-8")
            fail_gh.chmod(0o755)
            fail_env = {
                **os.environ,
                "GITHUB_REPOSITORY": "AutomatestHQ/shaft",
                "PATH": str(fail_bin),
            }
            fail_proc = subprocess.run(
                [sys.executable, str(ROOT / "scripts/ci/validate_release_notes.py"), "--event", str(valid_event)],
                cwd=ROOT,
                env=fail_env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(1, fail_proc.returncode, fail_proc.stdout + fail_proc.stderr)
            self.assertIn("failing closed", fail_proc.stdout)

    @staticmethod
    def fork_event(title: str, *labels: str, is_cross_repo: bool | None = True) -> dict:
        pr: dict = {
            "number": 8825,
            "title": title,
            "user": {"login": "external-contributor", "type": "User"},
            "labels": [{"name": label} for label in labels],
            "head": {"repo": {"full_name": "ExternalUser/SHAFT_ENGINE"}},
            "base": {"repo": {"full_name": "AutomatestHQ/shaft"}},
        }
        if is_cross_repo is not None:
            pr["isCrossRepository"] = is_cross_repo
        return {"action": "opened", "pull_request": pr}

    @staticmethod
    def event(*labels: str) -> dict:
        return {
            "pull_request": {
                "user": {"login": "contributor", "type": "User"},
                "labels": [{"name": label} for label in labels],
            }
        }


if __name__ == "__main__":
    unittest.main()
