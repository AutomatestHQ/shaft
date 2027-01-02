"""Tests for scripts/ci/spotbugs_trend.py and the SpotBugs nightly (#6999)."""
from __future__ import annotations

import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("spotbugs_trend", ROOT / "scripts/ci/spotbugs_trend.py")
trend = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(trend)


class SpotBugsTrendTest(unittest.TestCase):
    def test_counts_bug_instances_per_module(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp, "shaft-ai", "target")
            target.mkdir(parents=True)
            (target / "spotbugsXml.xml").write_text(
                "<BugCollection><BugInstance/><BugInstance/></BugCollection>", encoding="utf-8")
            self.assertEqual({"shaft-ai": 2}, trend.module_counts(Path(tmp)))

    def test_only_increases_regress(self) -> None:
        self.assertEqual(["a: 3 > baseline 2"], trend.regressions({"a": 3, "b": 1}, {"a": 2, "b": 5}))

    def test_prepare_sarif_assigns_unique_per_module_categories(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for mod in ("shaft-dashboard", "shaft-mcp"):
                target = root / mod / "target"
                target.mkdir(parents=True)
                (target / "spotbugsSarif.json").write_text(
                    json.dumps({"version": "2.1.0", "runs": [{"tool": {"driver": {"name": "SpotBugs"}}}]}),
                    encoding="utf-8",
                )
            out_dir = root / "sarif"
            written = trend.prepare_sarif(root, out_dir)
            self.assertEqual([out_dir / "shaft-dashboard.sarif", out_dir / "shaft-mcp.sarif"], written)
            dash = json.loads((out_dir / "shaft-dashboard.sarif").read_text(encoding="utf-8"))
            mcp = json.loads((out_dir / "shaft-mcp.sarif").read_text(encoding="utf-8"))
            self.assertEqual("spotbugs/shaft-dashboard/", dash["runs"][0]["automationDetails"]["id"])
            self.assertEqual("spotbugs/shaft-mcp/", mcp["runs"][0]["automationDetails"]["id"])

    def test_nightly_is_off_the_pr_path_and_tracks(self) -> None:
        workflow = yaml.safe_load((ROOT / ".github/workflows/spotbugs-nightly.yml").read_text(encoding="utf-8"))
        triggers = workflow[True] if True in workflow else workflow["on"]
        self.assertNotIn("pull_request", triggers)
        self.assertIn("schedule", triggers)
        steps_list = workflow["jobs"]["spotbugs"]["steps"]
        steps = str(steps_list)
        self.assertIn("spotbugs_trend.py", steps)
        self.assertIn("--prepare-sarif", steps)
        self.assertIn("ci-spotbugs", steps)
        self.assertIn("upload-sarif", steps)
        sarif_step = next(s for s in steps_list if "upload-sarif" in str(s.get("uses", "")))
        self.assertNotIn("category", sarif_step.get("with", {}))
        prepare_step = next(s for s in steps_list if "--prepare-sarif" in str(s.get("run", "")))
        self.assertEqual("always()", prepare_step.get("if"))
        artifact_step = next(s for s in steps_list if "actions/upload-artifact@" in str(s.get("uses", "")))
        self.assertIn("*/target/spotbugsXml.xml", artifact_step["with"]["path"])
        self.assertEqual("always()", artifact_step.get("if"))


if __name__ == "__main__":
    unittest.main()
