#!/usr/bin/env python3
"""Unit tests for scripts/ci/check_patch_coverage.py (#8607)."""

from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
if str(REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(REPO_ROOT))

from scripts.ci import check_patch_coverage  # noqa: E402

SCRIPT_PATH = REPO_ROOT / "scripts/ci/check_patch_coverage.py"

JACOCO_XML = """<?xml version="1.0" encoding="UTF-8"?>
<report name="demo">
  <package name="com/shaft/demo">
    <sourcefile name="Sample.java">
      <line nr="10" mi="0" ci="4" mb="0" cb="0"/>
      <line nr="11" mi="0" ci="3" mb="0" cb="2"/>
      <line nr="12" mi="0" ci="2" mb="1" cb="1"/>
      <line nr="13" mi="5" ci="0" mb="2" cb="0"/>
    </sourcefile>
  </package>
</report>
"""

PYTHON_XML = """<?xml version="1.0" ?>
<coverage version="7.6">
  <packages>
    <package name="scripts.ci">
      <classes>
        <class name="demo.py" filename="scripts/ci/demo.py">
          <lines>
            <line number="5" hits="1"/>
            <line number="6" hits="1" branch="true" condition-coverage="50% (1/2)"/>
            <line number="7" hits="0"/>
          </lines>
        </class>
      </classes>
    </package>
  </packages>
</coverage>
"""


class CheckPatchCoverageTests(unittest.TestCase):
    def test_covered_java_diff_passes(self) -> None:
        diff = (
            "diff --git a/shaft-demo/src/main/java/com/shaft/demo/Sample.java "
            "b/shaft-demo/src/main/java/com/shaft/demo/Sample.java\n"
            "+++ b/shaft-demo/src/main/java/com/shaft/demo/Sample.java\n"
            "@@ -9,0 +10,2 @@\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            xml = Path(tmp) / "jacoco.xml"
            xml.write_text(JACOCO_XML, encoding="utf-8")
            result = check_patch_coverage.evaluate_patch_coverage(
                Path(tmp), jacoco_xml=xml, threshold=80.0, diff_text=diff
            )
        self.assertTrue(result["passed"])
        self.assertEqual(result["coveragePct"], 100.0)
        self.assertEqual(result["uncoveredLines"], [])

    def test_uncovered_java_diff_fails(self) -> None:
        diff = (
            "+++ b/shaft-demo/src/main/java/com/shaft/demo/Sample.java\n"
            "@@ -12,0 +13,1 @@\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            xml = Path(tmp) / "jacoco.xml"
            xml.write_text(JACOCO_XML, encoding="utf-8")
            result = check_patch_coverage.evaluate_patch_coverage(
                Path(tmp), jacoco_xml=xml, threshold=80.0, diff_text=diff
            )
        self.assertFalse(result["passed"])
        self.assertEqual(result["coveragePct"], 0.0)
        self.assertEqual(len(result["uncoveredLines"]), 1)
        self.assertEqual(result["uncoveredLines"][0]["line"], 13)

    def test_partial_branch_java_and_python_diffs(self) -> None:
        diff = (
            "diff --git a/shaft-demo/src/main/java/com/shaft/demo/Sample.java "
            "b/shaft-demo/src/main/java/com/shaft/demo/Sample.java\n"
            "+++ b/shaft-demo/src/main/java/com/shaft/demo/Sample.java\n"
            "@@ -11,0 +12,1 @@\n"
            "diff --git a/scripts/ci/demo.py b/scripts/ci/demo.py\n"
            "+++ b/scripts/ci/demo.py\n"
            "@@ -4,0 +5,2 @@\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            jxml = Path(tmp) / "jacoco.xml"
            pxml = Path(tmp) / "coverage.xml"
            jxml.write_text(JACOCO_XML, encoding="utf-8")
            pxml.write_text(PYTHON_XML, encoding="utf-8")
            result = check_patch_coverage.evaluate_patch_coverage(
                Path(tmp), jacoco_xml=jxml, python_xml=pxml, threshold=80.0, diff_text=diff
            )
        # Java line 12: 1/1 line + 1/2 branch; Python lines 5-6: 2/2 lines + 1/2 branch => 5/7 = 71.43%
        self.assertFalse(result["passed"])
        self.assertEqual(result["covered"], 5)
        self.assertEqual(result["total"], 7)
        self.assertEqual(result["coveragePct"], 71.43)
        self.assertEqual(len(result["uncoveredLines"]), 2)

    def test_deleted_only_diff_passes(self) -> None:
        diff = (
            "diff --git a/shaft-demo/src/main/java/com/shaft/demo/Sample.java "
            "b/shaft-demo/src/main/java/com/shaft/demo/Sample.java\n"
            "+++ b/shaft-demo/src/main/java/com/shaft/demo/Sample.java\n"
            "@@ -10,3 +9,0 @@\n"
            "diff --git a/scripts/ci/demo.py b/scripts/ci/demo.py\n"
            "+++ b/scripts/ci/demo.py\n"
            "@@ -5,2 +4,0 @@\n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            jxml = Path(tmp) / "jacoco.xml"
            pxml = Path(tmp) / "coverage.xml"
            jxml.write_text(JACOCO_XML, encoding="utf-8")
            pxml.write_text(PYTHON_XML, encoding="utf-8")
            result = check_patch_coverage.evaluate_patch_coverage(
                Path(tmp), jacoco_xml=jxml, python_xml=pxml, threshold=80.0, diff_text=diff
            )
        self.assertTrue(result["passed"])
        self.assertEqual(result["total"], 0)
        self.assertEqual(result["coveragePct"], 100.0)

    def test_cli_json_against_temp_git_repo(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            subprocess.run(["git", "init", "-q"], cwd=repo, check=True)
            subprocess.run(["git", "config", "user.email", "test@example.com"], cwd=repo, check=True)
            subprocess.run(["git", "config", "user.name", "Test"], cwd=repo, check=True)
            py_file = repo / "scripts" / "ci" / "demo.py"
            py_file.parent.mkdir(parents=True, exist_ok=True)
            py_file.write_text("# base\n", encoding="utf-8")
            subprocess.run(["git", "add", "."], cwd=repo, check=True)
            subprocess.run(["git", "commit", "-q", "-m", "base"], cwd=repo, check=True)
            py_file.write_text("\n\n\n\nx = 1\n", encoding="utf-8")
            pxml = repo / "coverage.xml"
            pxml.write_text(PYTHON_XML, encoding="utf-8")

            proc = subprocess.run(
                [
                    sys.executable,
                    str(SCRIPT_PATH),
                    "--root",
                    str(repo),
                    "--base",
                    "HEAD",
                    "--python-xml",
                    str(pxml),
                    "--threshold",
                    "80",
                    "--json",
                ],
                capture_output=True,
                text=True,
                check=False,
            )
        self.assertEqual(proc.returncode, 0, proc.stderr)
        payload = json.loads(proc.stdout)
        self.assertTrue(payload["passed"])
        self.assertEqual(payload["linesCovered"], 1)

    def test_added_plus_plus_line_inside_hunk_does_not_corrupt_file_state(self) -> None:
        diff = (
            "diff --git a/scripts/ci/demo.py b/scripts/ci/demo.py\n"
            "--- a/scripts/ci/demo.py\n"
            "+++ b/scripts/ci/demo.py\n"
            "@@ -4,0 +5,1 @@\n"
            "+++ b/fake.py\n"
            "@@ -6,0 +7,1 @@\n"
            "+x = 1\n"
        )
        parsed = check_patch_coverage.parse_diff_lines_for_ext(diff, ".py")
        self.assertEqual(parsed, {"scripts/ci/demo.py": {5, 7}})

    def test_below_threshold_boundary_fails_even_when_aggregate_passes(self) -> None:
        from unittest import mock

        default_stats = check_patch_coverage.jdc.BoundaryStats("default", lines_covered=10, lines_missed=0)
        mcp_stats = check_patch_coverage.jdc.BoundaryStats("shaft-mcp", lines_covered=1, lines_missed=1)
        fake_report = check_patch_coverage.jdc.DiffCoverageReport(
            threshold=80.0,
            boundaries={"default": default_stats, "shaft-mcp": mcp_stats},
            missing_modules=[],
            uncovered_lines=[],
            total_changed_lines=12,
        )
        with mock.patch.object(check_patch_coverage.jdc, "evaluate_diff_coverage", return_value=fake_report):
            result = check_patch_coverage.evaluate_patch_coverage(Path("."), threshold=80.0)
        self.assertFalse(result["passed"])
        self.assertEqual(result["belowThresholdBoundaries"], ["shaft-mcp"])
        self.assertGreaterEqual(result["coveragePct"], 80.0)


if __name__ == "__main__":
    unittest.main()
