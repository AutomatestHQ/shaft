#!/usr/bin/env python3
"""Unit tests for scripts/ci/verify_skill_generator.py (#8620)."""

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

from scripts.ci import verify_skill_generator as vsg  # noqa: E402

SCRIPT_PATH = REPO_ROOT / "scripts/ci/verify_skill_generator.py"


class VerifySkillGeneratorTests(unittest.TestCase):
    def test_maven_interview_and_emission(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp) / "repo"
            out = Path(tmp) / "out"
            repo.mkdir()
            (repo / "pom.xml").write_text(
                """<project xmlns="http://maven.apache.org/POM/4.0.0">
  <parent>
    <groupId>io.github.shafthq</groupId>
    <artifactId>parent-ignored</artifactId>
    <version>1.0.0</version>
  </parent>
  <artifactId>CheckoutService</artifactId>
  <dependencies>
    <dependency><artifactId>testng</artifactId></dependency>
    <dependency><artifactId>allure-testng</artifactId></dependency>
    <dependency><artifactId>extentreports</artifactId></dependency>
  </dependencies>
</project>
""",
                encoding="utf-8",
            )
            props = repo / "src" / "test" / "resources" / "properties"
            props.mkdir(parents=True)
            (props / "ExecutionPlatform.properties").write_text("executionAddress=local\n", encoding="utf-8")

            tests = repo / "src" / "test" / "java" / "com" / "example"
            tests.mkdir(parents=True)
            (tests / "FullSuiteTest.java").write_text(
                """class FullSuiteTest {
  SHAFT.GUI.WebDriver web;
  SHAFT.API api;
  SHAFT.CLI cli;
  SHAFT.DB db;
  SHAFT.GUI.Mobile mobile;
}
""",
                encoding="utf-8",
            )

            res = vsg.generate_verify_skill(repo, out)
            interview = res["interview"]
            self.assertEqual(interview["project_name"], "CheckoutService")
            self.assertEqual(interview["project_slug"], "checkoutservice")
            self.assertEqual(interview["build_system"], "maven")
            self.assertEqual(interview["surfaces"], sorted(vsg.SHAFT_SURFACES))
            self.assertEqual(interview["frameworks"], ["Allure", "Extent", "TestNG"])
            self.assertEqual(
                interview["properties_files"],
                ["src/test/resources/properties/ExecutionPlatform.properties"],
            )

            skill_md = Path(res["skill_md"]).read_text(encoding="utf-8")
            self.assertIn("\ndisable-model-invocation: true\n", skill_md)
            self.assertNotIn('"true"', skill_md)
            self.assertIn(f"<!-- interview-sha256: {interview['interview_sha256']} -->", skill_md)
            for heading in ("## Launch", "## Doctor", "## Drive", "## Evidence", "## Cleanup"):
                self.assertIn(heading, skill_md)
            self.assertIn("mvn -B -ntp test-compile", skill_md)
            self.assertIn("mvn -B -ntp test", skill_md)
            self.assertIn(".verify-pids/${RUN_ID}.pid", skill_md)
            self.assertIn("artifacts/verify-checkoutservice/", skill_md)

            openai_yaml = Path(res["openai_yaml"]).read_text(encoding="utf-8")
            self.assertEqual(openai_yaml, "policy:\n  allow_implicit_invocation: false\n")

    def test_gradle_interview_and_junit5(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp) / "gradle-app"
            repo.mkdir()
            (repo / "settings.gradle.kts").write_text('rootProject.name = "Payments-App"\n', encoding="utf-8")
            (repo / "build.gradle.kts").write_text(
                'dependencies { testImplementation("org.junit.jupiter:junit-jupiter:5.11.0") }\n',
                encoding="utf-8",
            )
            res = vsg.generate_verify_skill(repo)
            self.assertEqual(res["interview"]["build_system"], "gradle")
            self.assertEqual(res["interview"]["project_slug"], "payments-app")
            self.assertIn("JUnit5", res["interview"]["frameworks"])
            skill_md = Path(res["skill_md"]).read_text(encoding="utf-8")
            self.assertIn("./gradlew --no-daemon testClasses", skill_md)
            self.assertIn("./gradlew --no-daemon test", skill_md)

    def test_check_drift_detects_ok_drift_and_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp) / "repo"
            repo.mkdir()
            (repo / "pom.xml").write_text("<project><artifactId>drift-demo</artifactId></project>\n", encoding="utf-8")
            props = repo / "src" / "test" / "resources" / "properties"
            props.mkdir(parents=True)
            prop_file = props / "ExecutionPlatform.properties"
            prop_file.write_text("executionAddress=local\n", encoding="utf-8")

            missing_proc = subprocess.run(
                [sys.executable, str(SCRIPT_PATH), "check-drift", "--repo-root", str(repo), "--json"],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(missing_proc.returncode, 1)
            self.assertEqual(json.loads(missing_proc.stdout)["status"], "missing")

            gen_proc = subprocess.run(
                [sys.executable, str(SCRIPT_PATH), "generate", "--repo-root", str(repo), "--json"],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(gen_proc.returncode, 0, gen_proc.stderr)

            ok_proc = subprocess.run(
                [sys.executable, str(SCRIPT_PATH), "check-drift", "--repo-root", str(repo), "--json"],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(ok_proc.returncode, 0, ok_proc.stderr)
            self.assertEqual(json.loads(ok_proc.stdout)["status"], "ok")

            prop_file.write_text("executionAddress=docker\n", encoding="utf-8")
            drift_proc = subprocess.run(
                [sys.executable, str(SCRIPT_PATH), "check-drift", "--repo-root", str(repo), "--json"],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(drift_proc.returncode, 1)
            self.assertEqual(json.loads(drift_proc.stdout)["status"], "drift")

    def test_multimodule_scan_skips_ignored_dirs_and_escapes_yaml_description(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp) / "multi"
            repo.mkdir()
            (repo / "pom.xml").write_text(
                '<project><artifactId>Quoted "App": Name</artifactId></project>\n',
                encoding="utf-8",
            )
            mod_src = repo / "mod-a" / "src" / "test" / "java" / "com" / "example"
            mod_src.mkdir(parents=True)
            (mod_src / "ApiTest.java").write_text("class ApiTest { SHAFT.API api; }\n", encoding="utf-8")
            mod_props = repo / "mod-a" / "src" / "main" / "resources" / "properties"
            mod_props.mkdir(parents=True)
            (mod_props / "custom.properties").write_text("k=v\n", encoding="utf-8")

            ignored_src = repo / "target" / "src" / "test" / "java"
            ignored_src.mkdir(parents=True)
            (ignored_src / "IgnoredTest.java").write_text("class IgnoredTest { SHAFT.DB db; }\n", encoding="utf-8")

            res = vsg.generate_verify_skill(repo)
            interview = res["interview"]
            self.assertEqual(interview["surfaces"], ["SHAFT.API"])
            self.assertEqual(
                interview["properties_files"],
                ["mod-a/src/main/resources/properties/custom.properties"],
            )
            skill_md = Path(res["skill_md"]).read_text(encoding="utf-8")
            self.assertIn(
                'description: "Manual-only verification skill for Quoted \\"App\\": Name (maven)."',
                skill_md,
            )


if __name__ == "__main__":
    unittest.main()
