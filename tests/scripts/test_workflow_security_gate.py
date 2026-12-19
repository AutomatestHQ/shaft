"""Tests for scripts/ci/workflow_security_gate.py (#7000)."""
from __future__ import annotations

import collections
import importlib.util
import json
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("workflow_security_gate", ROOT / "scripts/ci/workflow_security_gate.py")
gate = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(gate)


def finding(path: str, ident: str) -> dict:
    return {"ident": ident, "locations": [{"symbolic": {"key": {"Local": {"verbatim_path": path}}}}]}


class WorkflowSecurityGateTest(unittest.TestCase):
    def test_new_finding_above_baseline_regresses(self) -> None:
        current = gate.finding_keys([finding(".github/workflows/a.yml", "template-injection")] * 2)
        self.assertEqual(["a.yml::template-injection: 2 > baseline 1"],
                         gate.regressions(current, {"a.yml::template-injection": 1}))

    def test_baselined_or_fixed_findings_pass(self) -> None:
        self.assertEqual([], gate.regressions(collections.Counter({"a.yml::x": 1}), {"a.yml::x": 3}))

    def test_baseline_is_committed_and_job_is_in_summary(self) -> None:
        self.assertIsInstance(json.loads((ROOT / ".github/zizmor-baseline.json").read_text()), dict)
        workflow = (ROOT / ".github/workflows/pr-gate.yml").read_text(encoding="utf-8")
        self.assertIn("scripts/ci/workflow_security_gate.py", workflow)
        self.assertIn("needs.workflow-security.result", workflow)

    def test_workflow_security_hardening_invariants(self) -> None:
        import re
        import subprocess
        import yaml

        wf_dir = ROOT / ".github/workflows"
        javadocs = (wf_dir / "publishJavaDocs.yml").read_text(encoding="utf-8")
        for forbidden in ("GPG_KEYNAME", "GPG_PASSPHRASE", "GPG_PRIVATE_KEY", "OSSRH_USERNAME", "OSSRH_PASSWORD",
                          "gpg-private-key", "server-id", "server-username", "server-password"):
            self.assertNotIn(forbidden, javadocs)
        self.assertEqual(2, javadocs.count("--no-transfer-progress"))
        javadocs_doc = yaml.safe_load(javadocs)
        self.assertNotIn("env", javadocs_doc["jobs"]["generate_java_docs"])

        e2e = yaml.safe_load((wf_dir / "e2eTests.yml").read_text(encoding="utf-8"))
        for job_name in ("Ubuntu_Database", "Ubuntu_JUnit_E2E"):
            pg_image = e2e["jobs"][job_name]["services"]["postgres"]["image"]
            self.assertRegex(pg_image, r"^postgres:\d+\.\d+@sha256:[0-9a-f]{64}$")

        deploy = yaml.safe_load((wf_dir / "deploy-shaft-mcp.yml").read_text(encoding="utf-8"))
        render_steps = deploy["jobs"]["deploy-render"]["steps"]
        guard = next(s for s in render_steps if s.get("name") == "Verify trusted upstream run")
        self.assertEqual("github.event_name == 'workflow_run'", guard["if"])
        for env_key in ("RUN_EVENT", "RUN_REPO", "REPO"):
            self.assertIn(env_key, guard["env"])
        self.assertIn("release|workflow_dispatch", guard["run"])
        self.assertIn("exit 1", guard["run"])
        curl_step = next(s for s in render_steps if s.get("name") == "Trigger Render deployment")
        self.assertIn("--max-time", curl_step["run"])

        grid = yaml.safe_load((wf_dir / "update-selenium-grid-versions.yml").read_text(encoding="utf-8"))
        grid_steps = grid["jobs"]["update-versions"]["steps"]
        fetch_run = next(s for s in grid_steps if s.get("id") == "fetch-reference")["run"]
        self.assertIn("curl -fsSL --retry 3 --max-time 30", fetch_run)
        self.assertIn("$RUNNER_TEMP/reference-compose.yml", fetch_run)
        self.assertNotIn("/tmp/reference-compose.yml", fetch_run)
        self.assertIn("^[0-9]+\\.[0-9]+\\.[0-9]+-[0-9]{8}$", fetch_run)
        self.assertIn("reject_prerelease", fetch_run)
        for step in grid_steps:
            run_text = step.get("run", "")
            self.assertIsNone(re.search(r"\$\{\{\s*steps\.", run_text), step.get("name"))
        update_step = next(s for s in grid_steps if s.get("id") == "update-file")
        self.assertIn("NEW_CHROME", update_step["env"])
        self.assertIn("validate_tag NEW_CHROME", update_step["run"])
        self.assertIn("sed -i -E", update_step["run"])

        # Behavioral check on extracted validate_tag bash function
        fn_block = re.search(r"(validate_tag\(\) \{[\s\S]*?\n\})", fetch_run)
        self.assertIsNotNone(fn_block)
        fn_src = fn_block.group(1)
        for tag, expected_rc in (
            ("4.55.0-20261212", 0),
            ("", 1),
            ("4.55.0", 1),
            ("4.55.0-rc1", 1),
            ("4.55.0-20261212-beta", 1),
            ("4.55.0-20261212\n4.56.0-20261219", 1),
        ):
            proc = subprocess.run(  # nosec B603 B607 - fixed bash invocation on repo workflow snippet
                ["bash", "-c", fn_src + '\nvalidate_tag TEST "$1"', "_", tag],
                capture_output=True, text=True, check=False,
            )
            self.assertEqual(expected_rc, proc.returncode, f"tag={tag!r} stderr={proc.stderr}")

        local_e2e = yaml.safe_load((wf_dir / "e2eLocalTests.yml").read_text(encoding="utf-8"))
        edge_setup = next(
            s for s in local_e2e["jobs"]["Windows_Edge_Cucumber_Local"]["steps"]
            if s.get("uses") == "./.github/actions/setup-test-env"
        )
        self.assertEqual("26", str(edge_setup["with"]["node-version"]))
        flutter_setup = next(
            s for s in local_e2e["jobs"]["Ubuntu_Flutter_Emulator_Local"]["steps"]
            if s.get("uses") == "./.github/actions/setup-test-env"
        )
        self.assertEqual("24", str(flutter_setup["with"]["node-version"]))

        pr_gate = (wf_dir / "pr-gate.yml").read_text(encoding="utf-8")
        self.assertNotIn("shaft-intellij", pr_gate)

        baseline = json.loads((ROOT / ".github/zizmor-baseline.json").read_text(encoding="utf-8"))
        self.assertFalse(any("unpinned-images" in k or "unpinned-uses" in k or "excessive-permissions" in k for k in baseline))


if __name__ == "__main__":
    unittest.main()
