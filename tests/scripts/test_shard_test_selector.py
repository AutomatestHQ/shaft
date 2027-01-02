"""shaft-engine unit-test shards cover exactly the PR Gate selector (#6188)."""

from __future__ import annotations

import contextlib
import io
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import yaml

import sys as _sys; from pathlib import Path as _Path; _sys.path.insert(0, str(_Path(__file__).resolve().parents[2]))  # noqa: E402,E702 - self-locating under python3 -I (#7197)
from scripts.ci.shard_test_selector import (
    append_e2e_unit_exclusions,
    e2e_unit_exclusions,
    entries,
    load_scope_file,
    main as shard_selector_main,
    resolve_unit_test_selector,
    shard_entries,
    unselected_unit_test_classes as _unselected_unit_test_classes,
)
from scripts.ci.validate_quality_configuration import _pr_gate_unit_selectors

ROOT = Path(__file__).resolve().parents[2]
PR_GATE = ROOT / ".github/workflows/pr-gate.yml"
SCOPE_FILE = ROOT / "scripts/ci/unit-test-scope.txt"


def workflow_selector() -> str:
    step = next(
        step
        for step in yaml.safe_load(PR_GATE.read_text(encoding="utf-8"))["jobs"]["unit-tests"]["steps"]
        if step.get("name") == "Run shaft-engine unit tests"
    )
    run = step["run"]
    match = re.search(r"'(-Dtest=[^']*)'", run)
    if match is not None:
        return match.group(1)
    scope_match = re.search(r"--scope-file(?:\s+|=)(\S+)", run)
    root_match = re.search(r"--test-root(?:\s+|=)(\S+)", run)
    if scope_match and root_match:
        return resolve_unit_test_selector(ROOT / scope_match.group(1), ROOT / root_match.group(1))
    raise AssertionError("shaft-engine unit-test step lost its -Dtest selector or --scope-file/--test-root pair")


UNIT_TEST_ROOT = ROOT / "shaft-engine/src/test/java"


def unselected_unit_test_classes(selector: str, test_root: Path = UNIT_TEST_ROOT) -> list[str]:
    """Delegate to ``scripts.ci.shard_test_selector.unselected_unit_test_classes`` (#7310, #8309, #8949)."""
    return _unselected_unit_test_classes(selector, test_root)


class ShardSelectorTest(unittest.TestCase):
    def test_every_unit_test_class_is_in_a_shard_selector(self) -> None:
        missing = unselected_unit_test_classes(workflow_selector())
        self.assertEqual(
            missing,
            [],
            "These *UnitTest classes run in no PR Gate shard, so codecov never counts them. "
            "Add each class name to the -Dtest selector of 'Run shaft-engine unit tests' in "
            ".github/workflows/pr-gate.yml and a matching !%regex[.*Name.*] exclusion to "
            "e2eTests.yml and e2eLocalTests.yml.",
        )

    def test_unselected_unit_test_detection(self) -> None:
        import tempfile

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for relative in (
                "com/shaft/test/unittests/GlobbedUnitTest.java",
                "com/x/NamedUnitTest.java",
                "com/x/ForgottenUnitTest.java",
                "com/x/MobileCrashDetectorTest.java",
                "com/x/BrowserE2eTest.java",
                "com/x/BrowserCaptureAcceptanceTest.java",
                "junitTestPackage/JunitTest.java",
                "testPackage/ManagedAndroidE2ETest.java",
                "com/shaft/api/ApiPerformanceReportTest.java",
            ):
                (root / relative).parent.mkdir(parents=True, exist_ok=True)
                (root / relative).write_text("class X {}", encoding="utf-8")
            self.assertEqual(
                unselected_unit_test_classes("-Dtest=com/shaft/test/unittests/*, NamedUnitTest", root),
                ["com/x/ForgottenUnitTest.java", "com/x/MobileCrashDetectorTest.java"],
            )
            # Case-sensitive suffix and allowlist: non-unit/allowlisted suites stay off shard requirement (#7627, #8309).
            selected = unselected_unit_test_classes("-Dtest=com/shaft/test/unittests/*", root)
            self.assertNotIn("junitTestPackage/JunitTest.java", selected)
            self.assertNotIn("com/shaft/api/ApiPerformanceReportTest.java", selected)
            self.assertIn("com/x/MobileCrashDetectorTest.java", selected)

    def test_union_of_shards_is_exactly_the_selector(self) -> None:
        selector = workflow_selector()
        original = entries(selector)
        positives = [entry for entry in original if not entry.startswith("!")]
        exclusions = [entry for entry in original if entry.startswith("!")]
        total = 5
        shards = [shard_entries(selector, index, total) for index in range(1, total + 1)]
        chosen = [entry for shard in shards for entry in shard if not entry.startswith("!")]
        self.assertCountEqual(positives, chosen, "a class was dropped, added, or duplicated")
        for shard in shards:
            with self.subTest(shard=shard[:2]):
                self.assertTrue([entry for entry in shard if not entry.startswith("!")])
                self.assertEqual(exclusions, [entry for entry in shard if entry.startswith("!")])
        self.assertIn("!RestValidationsBuilderUnitTest", exclusions)

    def test_validator_still_reads_the_full_selector(self) -> None:
        selectors = _pr_gate_unit_selectors(PR_GATE.read_text(encoding="utf-8"))
        self.assertIn("com/shaft/test/unittests/*", selectors)
        self.assertIn("LazyLoadingFixtureLiveTest", selectors)

    def test_round_robin_for_more_shards_is_deterministic_and_complete(self) -> None:
        selector = "-Dtest=pkg/*, A, B, C, D, E, !X"
        shards = [shard_entries(selector, index, 3) for index in (1, 2, 3)]
        self.assertEqual([["pkg/*", "!X"], ["A", "C", "E", "!X"], ["B", "D", "!X"]], shards)
        self.assertEqual(["pkg/*", "A", "B", "!X"], shard_entries("pkg/*, A, B, !X", 1, 1))
        with self.assertRaises(ValueError):
            shard_entries(selector, 3, 2)

    def test_matrix_runs_two_shards_with_per_shard_verification_and_coverage(self) -> None:
        from scripts.ci.select_unit_test_matrix import UNIT_TEST_MODULES, full_matrix_include

        job = yaml.safe_load(PR_GATE.read_text(encoding="utf-8"))["jobs"]["unit-tests"]
        self.assertNotIn("module", job["strategy"]["matrix"])
        self.assertNotIn("shaft-engine", UNIT_TEST_MODULES)
        self.assertEqual(
            "${{ fromJSON(needs.changes.outputs.unit_test_matrix) }}",
            job["strategy"]["matrix"]["include"],
        )
        include = full_matrix_include()
        engine_items = [item for item in include if item["module"] == "shaft-engine"]
        self.assertEqual(
            [
                ("shaft-engine", 1, "shaft-engine-shard-1"),
                ("shaft-engine", 2, "shaft-engine-shard-2"),
                ("shaft-engine", 3, "shaft-engine-shard-3"),
                ("shaft-engine", 4, "shaft-engine-shard-4"),
                ("shaft-engine", 5, "shaft-engine-shard-5"),
            ],
            [(item["module"], item["shard"], item["leg"]) for item in engine_items],
        )
        self.assertIn("matrix.leg || matrix.module", job["name"])
        steps = {step.get("name"): step for step in job["steps"]}
        self.assertIn("--total 5", steps["Run shaft-engine unit tests"]["run"])
        self.assertIn("failed or total == 0", steps["Verify shaft-engine unit test results"]["run"])
        upload = steps["Upload module coverage to Codecov"]
        self.assertEqual("success()", upload["if"])  # #8704 (CI-2): skip partial coverage upload on failed legs
        self.assertIn("matrix.leg || matrix.module", upload["with"]["source-id"])

    def test_an_added_unit_test_left_off_the_shard_selector_fails_the_pre_push_check(self) -> None:
        # #8106: WebScrollTest is a unit test and does not end in UnitTest, so the
        # *UnitTest scan did not fail the commit that left it off -Dtest.
        import tempfile

        from scripts.ci.overlay_pre_push import unselected_unit_test_failures

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            gate = root / ".github/workflows/pr-gate.yml"
            gate.parent.mkdir(parents=True)
            java = root / "shaft-engine/src/test/java"
            java.mkdir(parents=True)
            added = java / "com/shaft/gui/element/internal/WebScrollTest.java"
            added.parent.mkdir(parents=True)
            added.write_text("class WebScrollTest {}", encoding="utf-8")
            e2e = java / "testPackage/ManagedAndroidE2ETest.java"
            e2e.parent.mkdir(parents=True)
            e2e.write_text("class ManagedAndroidE2ETest {}", encoding="utf-8")
            acceptance = java / "com/shaft/gui/browser/internal/BrowserNetworkUploadAcceptanceTest.java"
            acceptance.parent.mkdir(parents=True)
            acceptance.write_text("class BrowserNetworkUploadAcceptanceTest {}", encoding="utf-8")
            relative = "shaft-engine/src/test/java/com/shaft/gui/element/internal/WebScrollTest.java"
            gate.write_text(
                "run: bash scripts/ci/build_retry.sh 2 60 mvn -DskipTests\n"
                "'-Dtest=com/shaft/test/unittests/*, ActionsCoverageUnitTest'\n",
                encoding="utf-8",
            )
            failures = unselected_unit_test_failures(root, [relative])
            self.assertEqual(1, len(failures), failures)
            self.assertIn("WebScrollTest", failures[0])
            self.assertIn("#8106", failures[0])

            gate.write_text(
                "'-Dtest=com/shaft/test/unittests/*, ActionsCoverageUnitTest, WebScrollTest'\n",
                encoding="utf-8",
            )
            self.assertEqual([], unselected_unit_test_failures(root, [relative]))
            self.assertEqual(
                [],
                unselected_unit_test_failures(
                    root,
                    [
                        "shaft-engine/src/test/java/testPackage/ManagedAndroidE2ETest.java",
                        "shaft-engine/src/test/java/com/shaft/gui/browser/internal/BrowserNetworkUploadAcceptanceTest.java",
                        "junitTestPackage/JunitTest.java",
                    ],
                ),
            )

    def test_lpt_balancing_reduces_makespan_and_preserves_exact_union(self) -> None:
        from scripts.ci.shard_test_selector import load_timings

        selector = "-Dtest=pkg/*, HeavyA, HeavyB, MedC, LightD, LightE, LightF, !Excluded"
        timings = {"__glob__": 25.0, "HeavyA": 40.0, "HeavyB": 38.0, "MedC": 20.0}
        shards = [shard_entries(selector, idx, 3, timings=timings) for idx in (1, 2, 3)]
        chosen = [entry for shard in shards for entry in shard if not entry.startswith("!")]
        self.assertCountEqual(["pkg/*", "HeavyA", "HeavyB", "MedC", "LightD", "LightE", "LightF"], chosen)
        self.assertIn("pkg/*", shards[0])
        for shard in shards:
            self.assertEqual(["!Excluded"], [entry for entry in shard if entry.startswith("!")])
            self.assertTrue([entry for entry in shard if not entry.startswith("!")])
        loads = [sum(timings.get(c, timings["__glob__"] if "*" in c else 5.0) for c in shard if not c.startswith("!")) for shard in shards]
        self.assertLessEqual(max(loads) - min(loads), 15.0, loads)
        checked_in = load_timings(ROOT / ".github/shard-timings.json")
        self.assertIn("__glob__", checked_in)

    def test_checked_in_timings_keep_shards_balanced_around_driver_factory(self) -> None:
        from scripts.ci.shard_test_selector import is_glob, load_timings, timing_weight

        timings = load_timings(ROOT / ".github/shard-timings.json")
        selector = workflow_selector()
        loads = []
        for idx in range(1, 6):
            chosen = [entry for entry in shard_entries(selector, idx, 5, timings=timings) if not entry.startswith("!")]
            load = sum(
                timings.get(entry, timings["__glob__"]) if is_glob(entry) else timing_weight(entry, timings)
                for entry in chosen
            )
            loads.append(load)
            if "DriverFactoryHelperCoverageUnitTest" in chosen and timings.get("DriverFactoryHelperCoverageUnitTest", 0.0) > 260.0:
                self.assertEqual(["DriverFactoryHelperCoverageUnitTest"], chosen)
        self.assertLessEqual(max(loads), 240.0, loads)
        self.assertLessEqual(max(loads) - min(loads), 20.0, loads)
        self.assertEqual(
            timings["Rfc8259SiblingEscapeJsonTest"],
            timing_weight("com.shaft.tools.io.internal.Rfc8259SiblingEscapeJsonTest", timings),
        )

    def test_zero_weight_tests_distribute_evenly_across_shards(self) -> None:
        selector = "-Dtest=Z1, Z2, Z3, Z4, Z5, Z6"
        timings = {f"Z{i}": 0.0 for i in range(1, 7)}
        counts = [len(shard_entries(selector, idx, 3, timings=timings)) for idx in (1, 2, 3)]
        self.assertEqual([2, 2, 2], counts)

    def test_verify_test_root_cli_fails_closed_on_unregistered_unit_test(self) -> None:
        """#8949: shard_test_selector --verify-test-root fails closed before Maven runs."""
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for relative in (
                "com/shaft/test/unittests/GlobbedUnitTest.java",
                "com/x/NamedUnitTest.java",
                "com/x/UnregisteredGuardUnitTest.java",
            ):
                (root / relative).parent.mkdir(parents=True, exist_ok=True)
                (root / relative).write_text("class X {}", encoding="utf-8")

            stdout_fail = io.StringIO()
            stderr_fail = io.StringIO()
            with contextlib.redirect_stdout(stdout_fail), contextlib.redirect_stderr(stderr_fail):
                rc = shard_selector_main([
                    "--index", "1",
                    "--total", "5",
                    "--verify-test-root", str(root),
                    "--selector", "-Dtest=com/shaft/test/unittests/*, NamedUnitTest",
                ])
            self.assertEqual(1, rc)
            self.assertEqual("", stdout_fail.getvalue())
            self.assertIn("com/x/UnregisteredGuardUnitTest.java", stderr_fail.getvalue())

            stdout_ok = io.StringIO()
            stderr_ok = io.StringIO()
            with contextlib.redirect_stdout(stdout_ok), contextlib.redirect_stderr(stderr_ok):
                rc_ok = shard_selector_main([
                    "--index", "1",
                    "--total", "5",
                    "--verify-test-root", str(root),
                    "--selector", "-Dtest=com/shaft/test/unittests/*, NamedUnitTest, UnregisteredGuardUnitTest",
                ])
            self.assertEqual(0, rc_ok)
            self.assertIn("com/shaft/test/unittests/*", stdout_ok.getvalue())
            self.assertEqual("", stderr_ok.getvalue())

            stderr_missing_dir = io.StringIO()
            with contextlib.redirect_stderr(stderr_missing_dir):
                rc_missing = shard_selector_main([
                    "--index", "1",
                    "--total", "5",
                    "--verify-test-root", str(root / "does-not-exist"),
                    "--selector=-Dtest=com/shaft/test/unittests/*",
                ])
            self.assertEqual(1, rc_missing)
            self.assertIn("does not exist", stderr_missing_dir.getvalue())

            # Direct subprocess execution under bash -e mirrors pr-gate.yml's Run shaft-engine unit tests step.
            proc = subprocess.run(
                [
                    sys.executable,
                    str(ROOT / "scripts/ci/shard_test_selector.py"),
                    "--index", "1",
                    "--total", "5",
                    "--verify-test-root", str(root),
                    "--selector", "-Dtest=com/shaft/test/unittests/*, NamedUnitTest",
                ],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(1, proc.returncode)
            self.assertIn("com/x/UnregisteredGuardUnitTest.java", proc.stderr)

    def test_single_star_glob_does_not_match_nested_subpackage_like_surefire(self) -> None:
        """#8949: Surefire TestListResolver treats `pkg/*` as single-directory, not recursive."""
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for relative in (
                "com/shaft/test/unittests/TopLevelUnitTest.java",
                "com/shaft/test/unittests/sub/NestedUnitTest.java",
            ):
                (root / relative).parent.mkdir(parents=True, exist_ok=True)
                (root / relative).write_text("class X {}", encoding="utf-8")
            self.assertEqual(
                ["com/shaft/test/unittests/sub/NestedUnitTest.java"],
                unselected_unit_test_classes("-Dtest=com/shaft/test/unittests/*", root),
            )
            self.assertEqual(
                [],
                unselected_unit_test_classes("-Dtest=com/shaft/test/unittests/**", root),
            )
            self.assertEqual(
                [],
                unselected_unit_test_classes("-Dtest=com/shaft/test/unittests/*, NestedUnitTest", root),
            )
            # Non-segment **/ preserves mandatory slash (foo**/bar matches foo/bar, not foobar).
            from scripts.ci.shard_test_selector import _surefire_glob_regex

            pat = _surefire_glob_regex("foo**/bar")
            self.assertIsNotNone(pat.fullmatch("foo/bar"))
            self.assertIsNotNone(pat.fullmatch("fooX/sub/bar"))
            self.assertIsNone(pat.fullmatch("foobar"))

    def test_pr_gate_unit_tests_step_enforces_verify_test_root_before_maven(self) -> None:
        job = yaml.safe_load(PR_GATE.read_text(encoding="utf-8"))["jobs"]["unit-tests"]
        step = next(s for s in job["steps"] if s.get("name") == "Run shaft-engine unit tests")
        run = step["run"]
        self.assertIn("--scope-file scripts/ci/unit-test-scope.txt", run)
        self.assertIn("--test-root shaft-engine/src/test/java", run)
        self.assertIn("--verify-test-root shaft-engine/src/test/java", run)
        self.assertIn('SHARD_TESTS="$(python3 scripts/ci/shard_test_selector.py', run)
        self.assertIn('"-Dtest=$SHARD_TESTS"', run)

    def test_new_unit_test_is_auto_discovered_and_auto_excluded_without_edits(self) -> None:
        """#8971: a new *UnitTest.java enters a shard AND E2E exclusions with zero manifest/workflow edits."""
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            scope = root / "unit-test-scope.txt"
            scope.write_text(
                "# comment line\n\ncom/shaft/test/unittests/*\nLegacyTests\n!RestValidationsBuilderUnitTest\n",
                encoding="utf-8",
            )
            test_root = root / "src/test/java"
            for rel in (
                "com/shaft/test/unittests/GlobbedUnitTest.java",
                "com/example/BrandNewAutoUnitTest.java",
                "com/example/dup/SharedNameUnitTest.java",
                "com/example/other/SharedNameUnitTest.java",
            ):
                p = test_root / rel
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_text("class X {}", encoding="utf-8")

            self.assertEqual(
                ["com/shaft/test/unittests/*", "LegacyTests", "!RestValidationsBuilderUnitTest"],
                load_scope_file(scope),
            )
            resolved = resolve_unit_test_selector(scope, test_root)
            resolved_entries = entries(resolved)
            self.assertIn("BrandNewAutoUnitTest", resolved_entries)
            self.assertIn("com.example.dup.SharedNameUnitTest", resolved_entries)
            self.assertIn("com.example.other.SharedNameUnitTest", resolved_entries)
            self.assertNotIn("GlobbedUnitTest", resolved_entries)
            self.assertEqual(["!RestValidationsBuilderUnitTest"], [e for e in resolved_entries if e.startswith("!")])
            self.assertEqual([], unselected_unit_test_classes(resolved, test_root))

            shards = [shard_entries(resolved, idx, 3) for idx in (1, 2, 3)]
            chosen = [entry for shard in shards for entry in shard if not entry.startswith("!")]
            self.assertIn("BrandNewAutoUnitTest", chosen)

            base_scope = "!%regex[.*Database.*], !%regex[.*LegacyTests.*]"
            exclusions = e2e_unit_exclusions(resolved, base_scope)
            self.assertIn("!%regex[.*com.shaft.test.unittests.*]", exclusions)
            self.assertIn("!%regex[.*BrandNewAutoUnitTest.*]", exclusions)
            self.assertNotIn("!%regex[.*LegacyTests.*]", exclusions)
            self.assertNotIn("!%regex[.*RestValidationsBuilderUnitTest.*]", exclusions)
            self.assertEqual(1, exclusions.count("!%regex[.*SharedNameUnitTest.*]"))

            combined = append_e2e_unit_exclusions(base_scope, scope, test_root)
            self.assertTrue(combined.startswith(base_scope + ", "))
            self.assertIn("!%regex[.*BrandNewAutoUnitTest.*]", combined)

            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                rc = shard_selector_main([
                    "--e2e-exclusions",
                    "--scope-file", str(scope),
                    "--test-root", str(test_root),
                    "--base-scope", base_scope,
                ])
            self.assertEqual(0, rc)
            self.assertEqual(combined, out.getvalue().strip())

            out_no_base = io.StringIO()
            with contextlib.redirect_stdout(out_no_base):
                rc_nb = shard_selector_main([
                    "--e2e-exclusions",
                    "--scope-file", str(scope),
                    "--test-root", str(test_root),
                ])
            self.assertEqual(0, rc_nb)
            self.assertEqual(", ".join(e2e_unit_exclusions(resolved)), out_no_base.getvalue().strip())

    def test_scope_file_does_not_duplicate_auto_discovered_unit_tests(self) -> None:
        """#8971: standard auto-discovered *UnitTest.java files stay out of unit-test-scope.txt."""
        from scripts.ci.unit_test_discovery import iter_shardable_unit_test_sources

        manifest = load_scope_file(SCOPE_FILE)
        manifest_positives = [e for e in manifest if not e.startswith("!") and "*" not in e and "." not in e]
        discovered_stems = {p.stem for p in iter_shardable_unit_test_sources(UNIT_TEST_ROOT)}
        redundant = sorted(set(manifest_positives) & discovered_stems)
        self.assertEqual([], redundant, f"Remove auto-discovered classes from unit-test-scope.txt: {redundant}")

        base_grid = yaml.safe_load((ROOT / ".github/workflows/e2eTests.yml").read_text(encoding="utf-8"))["env"]["GLOBAL_TESTING_SCOPE"]
        base_local = yaml.safe_load((ROOT / ".github/workflows/e2eLocalTests.yml").read_text(encoding="utf-8"))["env"]["GLOBAL_TESTING_SCOPE"]
        resolved_grid = append_e2e_unit_exclusions(base_grid, SCOPE_FILE, UNIT_TEST_ROOT)
        resolved_local = append_e2e_unit_exclusions(base_local, SCOPE_FILE, UNIT_TEST_ROOT)
        self.assertIn("!%regex[.*LazyLoadingFixtureLiveTest.*]", entries(resolved_grid))
        self.assertNotIn("!%regex[.*LazyLoadingFixtureLiveTest.*]", entries(resolved_local))
        self.assertIn("!%regex[.*com.shaft.test.unittests.*]", entries(resolved_local))
        self.assertEqual(
            ["!%regex[.*com.example.unit.*]", "!%regex[.*com.example.deep.*]"],
            e2e_unit_exclusions("-Dtest=com/example/unit/*, com/example/deep/**"),
        )

    def test_capture_and_template_jobs_use_the_shared_maven_cache(self) -> None:
        jobs = yaml.safe_load(PR_GATE.read_text(encoding="utf-8"))["jobs"]
        for name in ("capture-e2e", "template-coupling"):
            with self.subTest(job=name):
                uses = [step.get("uses", "") for step in jobs[name]["steps"]]
                self.assertIn("./.github/actions/cache-maven-repo", uses)


if __name__ == "__main__":
    unittest.main()
