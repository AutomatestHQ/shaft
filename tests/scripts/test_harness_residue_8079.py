"""SHAFT leftovers after the harness move: shim, parity cites, ignore block, PR head ref."""

from __future__ import annotations

import json
import unittest
from pathlib import Path

import sys as _sys
from pathlib import Path as _Path

_sys.path.insert(0, str(_Path(__file__).resolve().parents[2]))  # noqa: E402

ROOT = Path(__file__).resolve().parents[2]
INSTRUCTION_ONLY = ("opencode", "cursor", "grok-bot")


class HarnessResidueTest(unittest.TestCase):
    def test_powershell_shim_launches_the_harness_installer_out_of_process(self):
        text = (ROOT / "chaos-engine" / "install.ps1").read_text(encoding="utf-8")
        folded = text.casefold()
        self.assertNotIn("scriptblock", folded)
        self.assertNotIn("invoke-expression", folded)
        self.assertIn("-ExecutionPolicy Bypass", text)
        self.assertIn("-File", text)
        self.assertIn("PSCommandPath", text)
        self.assertIn("$savedErrorAction = $ErrorActionPreference", text)
        self.assertIn("$ErrorActionPreference = $savedErrorAction", text)
        self.assertNotIn("AutomatestHQ/shaft", text.split("-File", 1)[-1])
        self.assertIn(
            "https://raw.githubusercontent.com/AutomatestHQ/chaos-engine/main/install.ps1",
            text,
        )

    def test_instruction_only_hosts_cite_agents_md(self):
        parity = json.loads((ROOT / "scripts/ci/agent_harness_parity.json").read_text(encoding="utf-8"))
        for row in parity["capabilities"]:
            for host in INSTRUCTION_ONLY:
                cites = row.get(host) or []
                self.assertNotIn("chaos-engine/README.md", cites, row.get("id"))
                self.assertTrue(all(not str(path).startswith("chaos-engine/") for path in cites), row.get("id"))

    def test_origin_overlay_block_does_not_ignore_the_plugin_changelog(self):
        text = (ROOT / ".gitignore").read_text(encoding="utf-8")
        start = text.index("# CHAOSENGINE-ORIGIN-OVERLAY:START")
        end = text.index("# CHAOSENGINE-ORIGIN-OVERLAY:END")
        block = text[start:end]
        self.assertNotIn("agent-plugins/chaos-engine/", block)

    def test_pr_body_guard_receives_the_head_ref(self):
        workflow = (ROOT / ".github/workflows/pr-gate.yml").read_text(encoding="utf-8")
        marker = "python3 scripts/ci/validate_pr_closing_keywords.py"
        before = workflow[: workflow.index(marker)]
        step = before[before.rfind("- name:"):]
        self.assertIn("PR_HEAD_REF:", step)

    def test_pr_body_guard_fetches_live_pr_metadata(self):
        import os
        import stat
        import subprocess
        import tempfile

        workflow = (ROOT / ".github/workflows/pr-gate.yml").read_text(encoding="utf-8")
        job_start = workflow.index("\n  pr-body-autoclose-guard:\n")
        job_end = workflow.index("\n  dependency-review:\n", job_start)
        job = workflow[job_start:job_end]
        self.assertIn('PR_NUMBER: ${{ github.event.pull_request.number }}', job)
        self.assertIn('gh pr view "$PR_NUMBER" --repo "$GITHUB_REPOSITORY" --json body,title,labels', job)
        self.assertIn("jq -e -s 'length == 1", job)
        self.assertIn("export PR_BODY PR_TITLE PR_LABELS", job)
        self.assertNotIn("github.event.pull_request.body", job)
        self.assertNotIn("github.event.pull_request.title", job)
        self.assertNotIn("github.event.pull_request.labels", job)

        marker = "      - name: Validate PR body and commit messages have no negated closing-keyword references\n"
        step = job[job.index(marker):]
        run_block = step.split("        run: |\n", 1)[1].split("\n\n", 1)[0]
        script = "\n".join(line[10:] for line in run_block.splitlines() if line.startswith("          "))

        with tempfile.TemporaryDirectory() as tmp:
            bin_dir = Path(tmp) / "bin"
            bin_dir.mkdir()
            capture = Path(tmp) / "captured.json"
            fake_gh = bin_dir / "gh"
            fake_gh.write_text(
                "#!/usr/bin/env bash\n"
                'printf "%s" "$FAKE_GH_JSON"\n'
                'exit "${FAKE_GH_RC:-0}"\n',
                encoding="utf-8",
            )
            fake_gh.chmod(fake_gh.stat().st_mode | stat.S_IXUSR)
            fake_py = bin_dir / "python3"
            fake_py.write_text(
                f"#!{_sys.executable}\n"
                "import json, os, pathlib\n"
                f"pathlib.Path({str(capture)!r}).write_text(json.dumps({{\n"
                "    'body': os.environ.get('PR_BODY'),\n"
                "    'title': os.environ.get('PR_TITLE'),\n"
                "    'labels': os.environ.get('PR_LABELS'),\n"
                "}), encoding='utf-8')\n",
                encoding="utf-8",
            )
            fake_py.chmod(fake_py.stat().st_mode | stat.S_IXUSR)

            base_env = {
                **os.environ,
                "PATH": f"{bin_dir}:{os.environ.get('PATH', '')}",
                "PR_NUMBER": "8660",
                "PR_BASE_REF": "main",
                "GITHUB_REPOSITORY": "AutomatestHQ/shaft",
            }
            payload = json.dumps({
                "body": "Line1\nLine2 with \"quotes\" and $(id)",
                "title": "fix: live",
                "labels": [{"name": "bug"}, {"name": "enhancement"}],
            })
            ok = subprocess.run(
                ["bash", "-euo", "pipefail", "-c", script],
                env={**base_env, "FAKE_GH_JSON": payload},
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(ok.returncode, 0, ok.stderr)
            self.assertEqual(
                json.loads(capture.read_text(encoding="utf-8")),
                {
                    "body": "Line1\nLine2 with \"quotes\" and $(id)",
                    "title": "fix: live",
                    "labels": "bug,enhancement",
                },
            )

            null_res = subprocess.run(
                ["bash", "-euo", "pipefail", "-c", script],
                env={**base_env, "FAKE_GH_JSON": '{"body":null,"title":null,"labels":null}'},
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(null_res.returncode, 0, null_res.stderr)
            self.assertEqual(
                json.loads(capture.read_text(encoding="utf-8")),
                {"body": "", "title": "", "labels": ""},
            )

            for bad_env in (
                {"FAKE_GH_JSON": "", "FAKE_GH_RC": "0"},
                {"FAKE_GH_JSON": "   ", "FAKE_GH_RC": "0"},
                {"FAKE_GH_JSON": "null", "FAKE_GH_RC": "0"},
                {"FAKE_GH_JSON": "{}", "FAKE_GH_RC": "0"},
                {"FAKE_GH_JSON": "[]", "FAKE_GH_RC": "0"},
                {"FAKE_GH_JSON": '{"body":"a","title":"b","labels":[]}{}', "FAKE_GH_RC": "0"},
                {"FAKE_GH_JSON": '{"body":123,"title":"b","labels":[]}', "FAKE_GH_RC": "0"},
                {"FAKE_GH_JSON": "not-json", "FAKE_GH_RC": "0"},
                {"FAKE_GH_JSON": payload, "FAKE_GH_RC": "1"},
            ):
                bad = subprocess.run(
                    ["bash", "-euo", "pipefail", "-c", script],
                    env={**base_env, **bad_env},
                    capture_output=True,
                    text=True,
                    check=False,
                )
                self.assertNotEqual(bad.returncode, 0, bad_env)

    def test_box_disk_guard_loads_never_touch_from_worktree_hygiene(self):
        text = (ROOT / "scripts/ci/box_disk_guard.py").read_text(encoding="utf-8")
        self.assertIn("from scripts.ci.worktree_hygiene import load_never_touch", text)
        self.assertNotIn('sys.path.insert(0, str(root / "chaos-engine"))', text)
        self.assertNotIn("sys.path.insert(0, str(ROOT / \"chaos-engine\"))", text)

    def test_acceptance_selection_drops_unread_chaos_engine_outputs(self):
        workflow = (ROOT / ".github/workflows/agent-plugin-acceptance.yml").read_text(encoding="utf-8")
        selection = workflow.split("deterministic-harness-full:", 1)[0]
        self.assertNotIn("run_chaos_engine_", selection)
        self.assertNotIn("cross_exclude:", selection)
        self.assertNotIn("installer part 1", workflow.casefold())


if __name__ == "__main__":
    unittest.main()
