"""Guards per-OS slim shade profiles in shaft-cli/pom.xml (#8528)."""

from __future__ import annotations

import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}


class ShaftCliShadeProfilesTest(unittest.TestCase):
    def test_classified_profiles_cover_all_five_targets_and_keep_universal_fat_jar(self) -> None:
        pom = ET.parse(ROOT / "shaft-cli/pom.xml").getroot()
        shade = next(
            p
            for p in pom.findall(".//m:build/m:plugins/m:plugin", NS)
            if p.findtext("m:artifactId", default="", namespaces=NS) == "maven-shade-plugin"
        )
        execs = {
            e.findtext("m:id", default="", namespaces=NS): e
            for e in shade.findall("./m:executions/m:execution", NS)
        }
        exec_ids = list(execs.keys())
        self.assertEqual("shade-fat-jar", exec_ids[-1], "Universal fat jar must execute last")
        self.assertEqual("package", execs["shade-fat-jar"].findtext("m:phase", default="", namespaces=NS))

        expected = {
            "shade-linux-x64": ("linux-x64", "win32-x86-64/**", "darwin/**"),
            "shade-linux-arm64": ("linux-arm64", "linux-x86-64/**", "win32-x86-64/**"),
            "shade-win-x64": ("win-x64", "linux-x86-64/**", "darwin/**"),
            "shade-macos-arm64": ("macos-arm64", "win32-x86-64/**", "darwin/**"),
            "shade-macos-x64": ("macos-x64", "win32-x86-64/**", "darwin-aarch64/**"),
        }
        for exec_id, (classifier, foreign_a, foreign_b) in expected.items():
            self.assertIn(exec_id, execs)
            ex = execs[exec_id]
            self.assertEqual("none", ex.findtext("m:phase", default="", namespaces=NS))
            self.assertEqual(
                classifier,
                ex.findtext("m:configuration/m:shadedClassifierName", default="", namespaces=NS),
            )
            wildcard_excludes = set()
            for flt in ex.findall("m:configuration/m:filters/m:filter", NS):
                if flt.findtext("m:artifact", default="", namespaces=NS) == "*:*":
                    wildcard_excludes.update(
                        x.text for x in flt.findall("m:excludes/m:exclude", NS) if x.text
                    )
            self.assertIn(foreign_a, wildcard_excludes, f"{exec_id} must strip {foreign_a} across all jars")
            self.assertIn(foreign_b, wildcard_excludes, f"{exec_id} must strip {foreign_b} across all jars")

        profiles = {
            p.findtext("m:id", default="", namespaces=NS)
            for p in pom.findall("./m:profiles/m:profile", NS)
        }
        for pid in ("cli-linux-x64", "cli-linux-arm64", "cli-win-x64", "cli-macos-arm64", "cli-macos-x64"):
            self.assertIn(pid, profiles)


if __name__ == "__main__":
    unittest.main()
