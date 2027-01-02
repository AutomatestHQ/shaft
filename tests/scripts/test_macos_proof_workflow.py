"""Contract tests for the SHAFT Dashboard macOS proof workflow (#8954)."""

from __future__ import annotations

import re
import unittest
from pathlib import Path

import yaml

REPO_ROOT = Path(__file__).resolve().parents[2]
WORKFLOW_PATH = REPO_ROOT / ".github/workflows/shaft-dashboard-macos.yml"
SHA_REF_RE = re.compile(r"^[0-9a-f]{40}$")


def _load_workflow() -> dict:
    return yaml.safe_load(WORKFLOW_PATH.read_text(encoding="utf-8"))


class MacosProofWorkflowContractTest(unittest.TestCase):
    def test_workflow_dispatch_exposes_selectable_runner_label_fallback(self) -> None:
        workflow = _load_workflow()
        triggers = workflow.get("on") if "on" in workflow else workflow[True]
        self.assertEqual({"schedule", "workflow_dispatch"}, set(triggers))

        dispatch_inputs = triggers["workflow_dispatch"]["inputs"]
        self.assertIn("runner_label", dispatch_inputs)
        runner_label = dispatch_inputs["runner_label"]

        self.assertEqual("choice", runner_label["type"])
        self.assertFalse(runner_label["required"])
        self.assertEqual("macos-15", runner_label["default"])
        self.assertEqual(
            ["macos-15", "macos-14", "macos-latest"],
            runner_label["options"],
        )
        self.assertTrue(runner_label.get("description", "").strip())

    def test_job_uses_runner_label_with_macos_15_fallback_and_bounds(self) -> None:
        workflow = _load_workflow()
        job = workflow["jobs"]["dashboard-macos-proof"]
        expected_expr = "${{ inputs.runner_label || 'macos-15' }}"

        self.assertEqual(expected_expr, job["runs-on"])
        self.assertEqual(
            f"Dashboard standalone and simulator proof ({expected_expr})",
            job["name"],
        )
        # assert-justified: matches timeout-minutes raised to 35 in merged PR #8951
        self.assertEqual(35, job["timeout-minutes"])
        self.assertEqual({"contents": "read"}, workflow["permissions"])

    def test_all_external_actions_are_sha_pinned(self) -> None:
        workflow = _load_workflow()
        steps = workflow["jobs"]["dashboard-macos-proof"]["steps"]
        external_uses = [
            step["uses"]
            for step in steps
            if "uses" in step and not step["uses"].startswith("./")
        ]
        self.assertTrue(external_uses, "Expected at least one external action")
        for uses in external_uses:
            _, _, ref = uses.partition("@")
            self.assertRegex(ref, SHA_REF_RE, f"Action is not SHA-pinned: {uses}")


if __name__ == "__main__":
    unittest.main()
