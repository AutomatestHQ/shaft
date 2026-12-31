import importlib.util
import tempfile
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts/ci/prepare_release_pr.py"
SPEC = importlib.util.spec_from_file_location("prepare_release_pr", SCRIPT)
MODULE = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
SPEC.loader.exec_module(MODULE)


def _write(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def _write_release_fixture(root: Path, current: str, compatibility: str | None) -> Path:
    """Create the minimal version-bearing tree needed by ``prepare_release``."""
    _write(
        root / "pom.xml",
        '<project xmlns="http://maven.apache.org/POM/4.0.0">'
        f"<version>{current}</version></project>",
    )
    _write(
        root / "shaft-engine/src/main/java/com/shaft/properties/internal/Internal.java",
        "interface Internal {\n"
        f'@DefaultValue("{current}")\nString shaftEngineVersion();\n\n'
        '@DefaultValue("1.0.0")\nString dummyVersion();\n}\n',
    )
    _write(
        root / "agent-plugins/release.json",
        '{"packages":[{"name":"shaft-skills","version":"' + current + '"}]}',
    )
    target = root / "agent-plugins/shaft-skills/COMPATIBILITY.md"
    if compatibility is not None:
        _write(target, compatibility)
    return target


class PrepareReleasePrTest(unittest.TestCase):
    def test_updates_release_files_from_release_date_quarter(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            _write(
                root / "pom.xml",
                """<project xmlns="http://maven.apache.org/POM/4.0.0">
<modelVersion>4.0.0</modelVersion>
<groupId>io.github.shafthq</groupId>
<artifactId>shaft-parent</artifactId>
<version>10.2.20260630</version>
<modules><module>shaft-engine</module></modules>
</project>
""",
            )
            _write(
                root / "shaft-engine/pom.xml",
                """<project xmlns="http://maven.apache.org/POM/4.0.0">
<parent><groupId>io.github.shafthq</groupId><artifactId>shaft-parent</artifactId><version>10.2.20260630</version></parent>
<artifactId>shaft-engine</artifactId>
</project>
""",
            )
            _write(
                root / "tools/modularization/consumer-fixtures/api/pom.xml",
                """<project xmlns="http://maven.apache.org/POM/4.0.0">
<properties><shaft.version>10.2.20260630</shaft.version></properties>
</project>
""",
            )
            _write(
                root / "shaft-engine/src/main/java/com/shaft/properties/internal/Internal.java",
                """interface Internal {
@DefaultValue("10.2.20260630")
String shaftEngineVersion();

@DefaultValue("3.1.0")
String allure3Version();

@DefaultValue("22.1.0")
String nodeLtsVersion();

@DefaultValue("3.1.0")
String appiumServerVersion();

@DefaultValue("2026.1.0")
String appiumInspectorPluginVersion();

@DefaultValue("7.1.0")
String appiumUiAutomator2DriverVersion();

@DefaultValue("10.1.0")
String appiumXcuitestDriverVersion();

@DefaultValue("11076708")
String androidCommandLineToolsVersion();
}
""",
            )
            _write(root / "modular-era-feature-catalog.md", "Plugin 10.2.20260630\n")
            _write(
                root / "agent-plugins/release.json",
                '{"packages": ['
                '{"name": "act-as-mohab", "version": "10.2.20260630"}, '
                '{"name": "shaft-skills", "version": "10.2.20260630"}]}'
            )
            compatibility = root / "agent-plugins/shaft-skills/COMPATIBILITY.md"
            _write(
                compatibility,
                "# Compatibility\n\n"
                "Evidence applies to `shaft-skills` 10.2.20260630 as of 2026-06-30. "
                "Package versions match the canonical SHAFT engine version.\n",
            )

            old_version, release_version, changed = MODULE.prepare_release(
                root,
                "2026-07-02",
                internal_versions={
                    "allure3Version": "3.14.0",
                    "nodeLtsVersion": "24.18.0",
                    "appiumServerVersion": "3.5.2",
                    "appiumInspectorPluginVersion": "2026.5.1",
                    "appiumUiAutomator2DriverVersion": "8.0.1",
                    "appiumXcuitestDriverVersion": "11.17.1",
                    "androidCommandLineToolsVersion": "15641748",
                },
            )

            self.assertEqual("10.2.20260630", old_version)
            self.assertEqual("10.3.20260702", release_version)
            self.assertTrue(changed)
            for path in changed:
                self.assertNotIn("10.2.20260630", path.read_text(encoding="utf-8"))
            internal = (
                root / "shaft-engine/src/main/java/com/shaft/properties/internal/Internal.java"
            ).read_text(encoding="utf-8")
            self.assertIn('@DefaultValue("3.14.0")', internal)
            self.assertIn('@DefaultValue("24.18.0")', internal)
            self.assertIn('@DefaultValue("3.5.2")', internal)
            self.assertIn('@DefaultValue("2026.5.1")', internal)
            self.assertIn('@DefaultValue("8.0.1")', internal)
            self.assertIn('@DefaultValue("11.17.1")', internal)
            self.assertIn('@DefaultValue("15641748")', internal)
            plugin_release = __import__("json").loads(
                (root / "agent-plugins/release.json").read_text(encoding="utf-8")
            )
            self.assertEqual(
                {package["version"] for package in plugin_release["packages"]},
                {release_version},
            )
            compatibility_text = compatibility.read_text(encoding="utf-8")
            self.assertIn(f"`shaft-skills` {release_version} as of 2026-07-02", compatibility_text)
            self.assertNotIn("`shaft-skills` 10.2.20260630", compatibility_text)
            self.assertIn(compatibility, changed)
            catalog = (root / "modular-era-feature-catalog.md").read_text(encoding="utf-8")
            self.assertEqual("Plugin 10.2.20260630\n", catalog)
            self.assertNotIn(root / "modular-era-feature-catalog.md", changed)

    def test_updates_compatibility_header_on_same_day_hotfix(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            current = "10.4.20261124"
            _write(
                root / "pom.xml",
                '<project xmlns="http://maven.apache.org/POM/4.0.0">'
                f"<version>{current}</version></project>",
            )
            _write(
                root / "shaft-engine/src/main/java/com/shaft/properties/internal/Internal.java",
                "interface Internal {\n"
                f'@DefaultValue("{current}")\nString shaftEngineVersion();\n\n'
                '@DefaultValue("1.0.0")\nString dummyVersion();\n}\n',
            )
            _write(
                root / "agent-plugins/release.json",
                '{"packages":[{"name":"shaft-skills","version":"' + current + '"}]}',
            )
            compatibility = root / "agent-plugins/shaft-skills/COMPATIBILITY.md"
            _write(
                compatibility,
                f"# Compatibility\n\nEvidence applies to `shaft-skills` {current} as of 2026-11-24.\n",
            )

            _, release_version, changed = MODULE.prepare_release(
                root,
                "2026-11-24",
                internal_versions={"dummyVersion": "2.0.0"},
            )

            self.assertEqual("10.4.20261124.1", release_version)
            self.assertIn(
                f"`shaft-skills` {release_version} as of 2026-11-24",
                compatibility.read_text(encoding="utf-8"),
            )
            self.assertIn(compatibility, changed)

    def test_rejects_non_newer_release_date(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            _write(
                root / "pom.xml",
                """<project xmlns="http://maven.apache.org/POM/4.0.0">
<modelVersion>4.0.0</modelVersion>
<version>10.3.20260702</version>
</project>
""",
            )
            _write_release_fixture(
                root,
                "10.3.20260702",
                "# Compatibility\n\n`shaft-skills` 10.3.20260702 as of 2026-07-02.\n",
            )

            with self.assertRaises(ValueError):
                MODULE.prepare_release(root, "2026-07-01")

    def test_resolves_latest_internal_versions_without_prereleases(self):
        class Response:
            def __enter__(self):
                return self

            def __exit__(self, *_):
                return False

            def read(self):
                return b"""<sdk:sdk-repository xmlns:sdk="http://schemas.android.com/sdk/android/repo/repository2/01">
<remotePackage path="cmdline-tools;latest">
<archives><archive><complete><url>commandlinetools-linux-15641748_latest.zip</url></complete></archive></archives>
</remotePackage>
</sdk:sdk-repository>"""

        def fake_json_url(url):
            if "nodejs.org" in url:
                return [
                    {"version": "v25.1.0", "lts": False},
                    {"version": "v24.18.0", "lts": "Krypton"},
                    {"version": "v24.19.0-rc.1", "lts": "Krypton"},
                    {"version": "v22.20.0", "lts": "Jod"},
                ]
            if "registry.npmjs.org/allure" in url:
                return {
                    "dist-tags": {"latest": "4.0.0"},
                    "versions": {"3.8.0": {}, "4.0.0": {}, "3.9.0-beta.1": {}},
                }
            return {
                "dist-tags": {"latest": "9.9.0-beta.1"},
                "versions": {"9.8.0": {}, "9.9.0-beta.1": {}, "9.7.1": {}},
            }

        original_json_url = MODULE._json_url
        original_urlopen = MODULE.urlopen
        try:
            MODULE._json_url = fake_json_url
            MODULE.urlopen = lambda *_args, **_kwargs: Response()

            versions = MODULE.latest_internal_versions()

            self.assertEqual("3.8.0", versions["allure3Version"])
            self.assertEqual("9.8.0", versions["appiumServerVersion"])
            self.assertEqual("24.18.0", versions["nodeLtsVersion"])
            self.assertEqual("15641748", versions["androidCommandLineToolsVersion"])
        finally:
            MODULE._json_url = original_json_url
            MODULE.urlopen = original_urlopen



class DryRunReleaseDateTest(unittest.TestCase):
    """Dry runs never invent a future date; same-day re-cuts become .N hotfixes (#7700)."""

    def test_candidate_date_is_kept(self):
        self.assertEqual(MODULE.dry_run_release_date("10.4.20261013", "2026-10-20"), "2026-10-20")

    def test_same_day_does_not_move_to_tomorrow(self):
        self.assertEqual(MODULE.dry_run_release_date("10.4.20261020", "2026-10-20"), "2026-10-20")

    def test_after_current_flag_never_moves_date_forward(self):
        self.assertEqual(MODULE.resolve_release_date("2026-10-20", "10.4.20261020", after_current=True), "2026-10-20")
        self.assertEqual(MODULE.resolve_release_date("2026-10-20", "10.4.20261020", after_current=False), "2026-10-20")

    def test_dry_run_workflow_uses_cairo_today_not_tomorrow(self):
        workflow = (ROOT / ".github/workflows/shaft-pilot-release.yml").read_text(encoding="utf-8")
        line = next(l for l in workflow.splitlines() if "prepare_release_pr.py --release-date" in l)
        self.assertIn("TZ=Africa/Cairo", line)
        self.assertNotIn("tomorrow", line)


class ReleaseCadenceTest(unittest.TestCase):
    """#7700: never future-dated; same-day hotfix suffix .N."""

    def test_same_day_second_cut_is_hotfix_1(self):
        self.assertEqual(MODULE.target_version("10.4.20261102", "2026-11-02"), "10.4.20261102.1")

    def test_same_day_third_cut_is_hotfix_2(self):
        self.assertEqual(MODULE.target_version("10.4.20261102.1", "2026-11-02"), "10.4.20261102.2")

    def test_next_day_drops_hotfix_suffix(self):
        self.assertEqual(MODULE.target_version("10.4.20261102.2", "2026-11-09"), "10.4.20261109")

    def test_hotfix_sorts_newer_than_base(self):
        self.assertGreater(MODULE._version_key("10.4.20261102.1"), MODULE._version_key("10.4.20261102"))

    def test_future_date_is_refused(self):
        import datetime as dt

        with self.assertRaises(ValueError):
            MODULE.guard_not_future("2026-11-03", today=dt.date(2026, 11, 2))
        self.assertEqual(MODULE.guard_not_future("2026-11-02", today=dt.date(2026, 11, 2)), "2026-11-02")

    def test_cairo_today_differs_from_utc_near_midnight(self):
        import datetime as dt

        moment = dt.datetime(2026, 11, 1, 23, 30, tzinfo=dt.timezone.utc)
        self.assertEqual(MODULE.today_in_release_timezone(moment), dt.date(2026, 11, 2))

    def test_same_day_target_is_newer_so_prepare_accepts_it(self):
        current = "10.4.20261102"
        self.assertGreater(MODULE._version_key(MODULE.target_version(current, "2026-11-02")), MODULE._version_key(current))


    def test_q4_to_q1_rollover_orders_by_date(self):
        """10.4.YYYYMMDD must sort before 10.1 of the next year (#7700)."""
        self.assertLess(MODULE._version_key("10.4.20261231"), MODULE._version_key("10.1.20270101"))
        self.assertLess(MODULE._version_key("10.4.20261231.9"), MODULE._version_key("10.1.20270101"))
        self.assertEqual(MODULE.target_version("10.4.20261231.2", "2027-01-01"), "10.1.20270101")

    def test_q1_to_q2_rollover_orders_by_date(self):
        self.assertLess(MODULE._version_key("10.1.20260331"), MODULE._version_key("10.2.20260401"))
        self.assertEqual(MODULE.target_version("10.1.20260331.1", "2026-04-01"), "10.2.20260401")
        with self.assertRaises(ValueError):
            MODULE._version_key("10.1.20261231")  # declared Q1 but December is Q4


class ShaftSkillsEvidenceRegexTest(unittest.TestCase):
    def _search(self, text: str):
        return MODULE.SHAFT_SKILLS_EVIDENCE.search(text)

    def test_matches_version_at_end_of_string(self):
        match = self._search("Evidence applies to `shaft-skills` 1.2.3")
        self.assertIsNotNone(match)
        self.assertEqual("`shaft-skills` 1.2.3", match.group(0))
        self.assertIsNone(match.group("date"))

    def test_matches_version_with_trailing_period(self):
        match = self._search("Evidence applies to `shaft-skills` 1.2.3.")
        self.assertIsNotNone(match)
        self.assertEqual("`shaft-skills` 1.2.3", match.group(0))
        self.assertIsNone(match.group("date"))

    def test_matches_dated_version_at_end_of_string(self):
        match = self._search("Evidence applies to `shaft-skills` 1.2.3 as of 2026-11-26")
        self.assertIsNotNone(match)
        self.assertEqual("`shaft-skills` 1.2.3 as of 2026-11-26", match.group(0))
        self.assertEqual(" as of 2026-11-26", match.group("date"))

    def test_matches_dated_version_with_trailing_period(self):
        match = self._search("Evidence applies to `shaft-skills` 1.2.3 as of 2026-11-26.")
        self.assertIsNotNone(match)
        self.assertEqual("`shaft-skills` 1.2.3 as of 2026-11-26", match.group(0))
        self.assertEqual(" as of 2026-11-26", match.group("date"))

    def test_rejects_non_version_suffix(self):
        self.assertIsNone(self._search("`shaft-skills` 1.2.3a"))

    def test_does_not_over_match_invalid_date(self):
        match = self._search("`shaft-skills` 1.2.3 as of 2026-11-269")
        self.assertIsNotNone(match)
        self.assertEqual("`shaft-skills` 1.2.3", match.group(0))
        self.assertIsNone(match.group("date"))
        self.assertNotIn("2026-11-26", match.group(0))

    def test_matches_full_hotfix_not_partial_version(self):
        match = self._search("`shaft-skills` 1.2.3.4")
        self.assertIsNotNone(match)
        self.assertEqual("`shaft-skills` 1.2.3.4", match.group(0))
        self.assertIsNone(self._search("`shaft-skills` 1.2.3.4.5"))


class CompatibilityEvidenceTest(unittest.TestCase):
    """COMPATIBILITY.md evidence is mandatory and must carry a well-formed version."""

    def prepare(self, root: Path, release_date: str) -> tuple[str, str, list]:
        return MODULE.prepare_release(
            root, release_date, internal_versions={"dummyVersion": "2.0.0"}
        )

    def test_updates_four_part_hotfix_on_same_day(self):
        current = "10.4.20261124.1"
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            compatibility = _write_release_fixture(
                root,
                current,
                f"# Compatibility\n\nEvidence applies to `shaft-skills` {current} as of 2026-11-24.\n",
            )

            old_version, release_version, changed = self.prepare(root, "2026-11-24")

            self.assertEqual(old_version, current)
            self.assertEqual(release_version, "10.4.20261124.2")
            text = compatibility.read_text(encoding="utf-8")
            self.assertIn(f"`shaft-skills` {release_version} as of 2026-11-24", text)
            self.assertNotIn(current, text)
            self.assertIn(compatibility, changed)

    def test_updates_four_part_hotfix_on_next_day(self):
        current = "10.4.20261124.1"
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            compatibility = _write_release_fixture(
                root,
                current,
                f"# Compatibility\n\nEvidence applies to `shaft-skills` {current} as of 2026-11-24.\n",
            )

            _, release_version, changed = self.prepare(root, "2026-11-25")

            self.assertEqual(release_version, "10.4.20261125")
            text = compatibility.read_text(encoding="utf-8")
            self.assertIn(f"`shaft-skills` {release_version} as of 2026-11-25", text)
            self.assertNotIn(current, text)
            self.assertIn(compatibility, changed)

    def test_updates_sentence_ending_version_without_as_of(self):
        for token in ("10.4.20261125", "10.4.20261125.1"):
            with self.subTest(token=token):
                with tempfile.TemporaryDirectory() as temp:
                    path = Path(temp) / "COMPATIBILITY.md"
                    path.write_text(
                        f"Evidence applies to `shaft-skills` {token}.\n", encoding="utf-8"
                    )

                    updated = MODULE._update_compatibility_evidence(
                        path, "10.4.20261126", "2026-11-26"
                    )

                    self.assertTrue(updated)
                    self.assertEqual(
                        "Evidence applies to `shaft-skills` 10.4.20261126.\n",
                        path.read_text(encoding="utf-8"),
                    )

    def test_rejects_non_version_suffixes_and_non_ascii_digits(self):
        for token in (
            "10.4.20261125+build",
            "10.4.20261125/foo",
            "10.4.20261125.0 as of 2026-11-25.",
            "10.4.\u0662\u0660\u0662\u0666\u0661\u0661\u0662\u0665.1 as of 2026-11-25.",
        ):
            with self.subTest(token=token):
                with tempfile.TemporaryDirectory() as temp:
                    path = Path(temp) / "COMPATIBILITY.md"
                    original = f"Evidence applies to `shaft-skills` {token}\n"
                    path.write_text(original, encoding="utf-8")

                    with self.assertRaisesRegex(ValueError, "evidence version was not found"):
                        MODULE._update_compatibility_evidence(
                            path, "10.4.20261126", "2026-11-26"
                        )

                    self.assertEqual(original, path.read_text(encoding="utf-8"))

    def test_updates_only_the_first_historical_mention(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "COMPATIBILITY.md"
            historical = "Historically, `shaft-skills` 10.3.20261013 as of 2026-10-13 was verified."
            path.write_text(
                "Evidence applies to `shaft-skills` 10.4.20261125 as of 2026-11-25.\n"
                f"{historical}\n",
                encoding="utf-8",
            )

            updated = MODULE._update_compatibility_evidence(
                path, "10.4.20261126", "2026-11-26"
            )

            self.assertTrue(updated)
            text = path.read_text(encoding="utf-8")
            self.assertIn("`shaft-skills` 10.4.20261126 as of 2026-11-26", text)
            self.assertIn(historical, text)

    def test_rejects_compatibility_without_evidence_header(self):
        current = "10.4.20261125"
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            compatibility = _write_release_fixture(
                root, current, "# Compatibility\n\nNo evidence header is declared.\n"
            )

            with self.assertRaisesRegex(ValueError, "evidence version was not found"):
                self.prepare(root, "2026-11-25")

            self.assertNotIn(current, compatibility.read_text(encoding="utf-8"))

    def test_rejects_malformed_compatibility_version_tokens(self):
        current = "10.4.20261125"
        for token in ("10.4.20261125-alpha", "10.4.20261125.1.2"):
            with self.subTest(token=token):
                with tempfile.TemporaryDirectory() as temp:
                    root = Path(temp)
                    compatibility = _write_release_fixture(
                        root,
                        current,
                        f"# Compatibility\n\nEvidence applies to `shaft-skills` {token} as of 2026-11-25.\n",
                    )

                    with self.assertRaisesRegex(ValueError, "evidence version was not found"):
                        self.prepare(root, "2026-11-25")

                    self.assertEqual(
                        f"# Compatibility\n\nEvidence applies to `shaft-skills` {token} as of 2026-11-25.\n",
                        compatibility.read_text(encoding="utf-8"),
                    )

    def test_rejects_missing_compatibility_file(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            compatibility = _write_release_fixture(root, "10.4.20261125", None)

            with self.assertRaises(FileNotFoundError):
                self.prepare(root, "2026-11-25")

            self.assertFalse(compatibility.exists())

    def test_workflow_enforces_ci_ready_release_pr_gates(self):
        workflow = (ROOT / ".github/workflows/prepare-release-pr.yml").read_text(encoding="utf-8")
        self.assertIn("## Riskiest assumption", workflow)
        self.assertIn("N/A — automated release version bump", workflow)
        self.assertIn("--label automated --label release --label skip-release-notes", workflow)
        self.assertIn("--add-label automated --add-label release --add-label skip-release-notes", workflow)
        self.assertIn(
            "python3 -m unittest tests.scripts.test_shaft_skill_tool_caches_ci tests.scripts.test_validate_release_notes",
            workflow,
        )

    def test_prepare_release_refreshes_property_catalog_and_skill_caches_without_drift(self):
        import os
        import shutil
        import sys

        if str(ROOT) not in sys.path:
            sys.path.insert(0, str(ROOT))
        from scripts.ci import generate_property_catalog as prop_gen
        from scripts.ci import generate_shaft_skill_tool_caches as cache_gen

        with tempfile.TemporaryDirectory() as temp:
            ws = Path(temp)
            shutil.copy2(ROOT / "pom.xml", ws / "pom.xml")
            # Copy module poms needed by _module_poms and _shaft_version_poms.
            for pom in ROOT.glob("*/pom.xml"):
                dst = ws / pom.relative_to(ROOT)
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(pom, dst)

            # Copy property interfaces & catalog so prepare_release can mutate Internal.java and regenerate catalog.
            shutil.copytree(
                ROOT / "shaft-engine/src/main/java/com/shaft/properties/internal",
                ws / "shaft-engine/src/main/java/com/shaft/properties/internal",
            )
            cat_dst = ws / "shaft-engine/src/main/resources/META-INF/shaft-engine/property-catalog.json"
            cat_dst.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(
                ROOT / "shaft-engine/src/main/resources/META-INF/shaft-engine/property-catalog.json",
                cat_dst,
            )

            # Link read-only inputs for skill cache regeneration and copy mutable outputs.
            for rel_file in (
                "shaft-mcp/src/main/resources/META-INF/shaft-mcp/tool-index.json",
                "shaft-mcp/src/test/resources/contracts/mcp-tool-schemas.json",
                "shaft-cli/src/main/resources/META-INF/shaft-cli/command-index.json",
                "shaft-cli/src/main/java/com/shaft/commandline/runtime/InProcessStatelessEngine.java",
                "shaft-engine/src/main/java/com/shaft/driver/SHAFT.java",
                "shaft-engine/src/main/java/com/shaft/gui/browser/BrowserActions.java",
                "shaft-engine/src/main/java/com/shaft/gui/element/internal/Actions.java",
                "shaft-engine/src/main/java/com/shaft/gui/element/ElementActions.java",
                "shaft-engine/src/main/java/com/shaft/gui/element/TouchActions.java",
                "shaft-engine/src/main/java/com/shaft/gui/internal/locator/Locator.java",
                "shaft-engine/src/main/java/com/shaft/gui/internal/locator/LocatorBuilder.java",
            ):
                src = ROOT / rel_file
                if src.is_file():
                    dst = ws / rel_file
                    dst.parent.mkdir(parents=True, exist_ok=True)
                    os.symlink(src, dst)
            for rel_dir in (
                "shaft-cli/src/main/java/com/shaft/commandline/command",
                "shaft-engine/src/main/java/com/shaft/api",
                "shaft-engine/src/main/java/com/shaft/db",
                "shaft-engine/src/main/java/com/shaft/cli",
                "shaft-engine/src/main/java/com/shaft/validation",
            ):
                src = ROOT / rel_dir
                if src.is_dir():
                    dst = ws / rel_dir
                    dst.parent.mkdir(parents=True, exist_ok=True)
                    for item in src.rglob("*.java"):
                        rel_item = item.relative_to(ROOT)
                        target = ws / rel_item
                        target.parent.mkdir(parents=True, exist_ok=True)
                        os.symlink(item, target)

            shutil.copytree(ROOT / "shaft-skills", ws / "shaft-skills")
            shutil.copytree(ROOT / "agent-plugins", ws / "agent-plugins")

            current = MODULE.root_version(ws)
            release_date = current.split(".")[2]
            iso_date = f"{release_date[:4]}-{release_date[4:6]}-{release_date[6:8]}"
            _, release_version, changed = MODULE.prepare_release(
                ws,
                iso_date,
                internal_versions={
                    "allure3Version": "3.14.0",
                    "nodeLtsVersion": "24.18.0",
                    "appiumServerVersion": "3.5.2",
                    "appiumInspectorPluginVersion": "2026.5.1",
                    "appiumUiAutomator2DriverVersion": "8.0.1",
                    "appiumXcuitestDriverVersion": "11.17.1",
                    "androidCommandLineToolsVersion": "15641748",
                },
            )

            changed_rel = {p.relative_to(ws).as_posix() for p in changed}
            self.assertIn(
                "shaft-engine/src/main/resources/META-INF/shaft-engine/property-catalog.json",
                changed_rel,
            )
            self.assertIn("shaft-skills/cache/properties.digest.json", changed_rel)
            self.assertIn("shaft-skills/skill-index.json", changed_rel)

            # Verify zero drift on both property-catalog.json and 3-tier skill caches.
            expected_catalog = prop_gen._canonical(
                prop_gen.collect_catalog(ws / "shaft-engine/src/main/java/com/shaft/properties/internal")
            )
            self.assertEqual(expected_catalog, cat_dst.read_text(encoding="utf-8"))
            self.assertIn(release_version, cat_dst.read_text(encoding="utf-8"))
            self.assertEqual([], cache_gen.verify_caches(ws))

    def test_updates_internal_javadoc_default_alongside_annotation(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            _write_release_fixture(
                root,
                "10.4.20261227",
                "# Compatibility\n\nEvidence applies to `shaft-skills` 10.4.20261227 as of 2026-12-27.\n",
            )
            _write(
                root / "shaft-engine/src/main/java/com/shaft/properties/internal/Internal.java",
                "interface Internal {\n"
                "    /**\n"
                "     * Engine version.\n"
                "     *\n"
                "     * <p>Default: {@code 10.4.20261227}. Possible values: version string.\n"
                "     *\n"
                "     * @return version\n"
                "     */\n"
                '    @Key("shaftEngineVersion")\n'
                '    @DefaultValue("10.4.20261227")\n'
                "    String shaftEngineVersion();\n\n"
                '    @DefaultValue("1.0.0")\n'
                "    String dummyVersion();\n"
                "}\n",
            )

            _, release_version, _ = MODULE.prepare_release(
                root,
                "2027-01-01",
                internal_versions={"dummyVersion": "1.0.0"},
            )
            self.assertEqual("10.1.20270101", release_version)
            internal_text = (
                root / "shaft-engine/src/main/java/com/shaft/properties/internal/Internal.java"
            ).read_text(encoding="utf-8")
            self.assertIn("<p>Default: {@code 10.1.20270101}.", internal_text)
            self.assertIn('@DefaultValue("10.1.20270101")', internal_text)


if __name__ == "__main__":
    unittest.main()
