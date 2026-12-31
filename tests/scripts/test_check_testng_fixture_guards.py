"""Unit tests for scripts/ci/check_testng_fixture_guards.py (#8852/#8853/#8866 RSI)."""

from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

import sys as _sys; from pathlib import Path as _Path; _sys.path.insert(0, str(_Path(__file__).resolve().parents[2]))  # noqa: E402,E702 - self-locating under python3 -I (#7197)
from scripts.ci import check_testng_fixture_guards as guard

ROOT = Path(__file__).resolve().parents[2]


def _seed_workflows(root: Path, scope: str = "!%regex[.*TestNgLifecycleFixtures.*]") -> None:
    wf_dir = root / ".github/workflows"
    wf_dir.mkdir(parents=True, exist_ok=True)
    for name in ("e2eTests.yml", "e2eLocalTests.yml"):
        (wf_dir / name).write_text(
            f'env:\n  GLOBAL_TESTING_SCOPE: "{scope}"\n',
            encoding="utf-8",
        )


def _write_java(root: Path, rel: str, content: str) -> None:
    target = root / "shaft-engine/src/test/java" / rel
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(content, encoding="utf-8")


class CheckTestNgFixtureGuardsTest(unittest.TestCase):
    def test_live_repository_passes(self) -> None:
        self.assertEqual([], guard.validate_repository(ROOT))

    def test_flags_unguarded_before_suite_in_non_test_class(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _seed_workflows(root, "!%regex[.*BadLifecycleFixture.*]")
            _write_java(
                root,
                "com/shaft/listeners/BadLifecycleFixture.java",
                """
                package com.shaft.listeners;
                import org.testng.annotations.BeforeSuite;
                import org.testng.annotations.Test;
                public class BadLifecycleFixture {
                    @BeforeSuite(alwaysRun = true)
                    public void poisonSuite() {
                        throw new IllegalStateException("boom");
                    }
                    @Test
                    public void run() {
                        System.out.println("side effect");
                    }
                }
                """,
            )
            errors = guard.validate_repository(root)
            self.assertEqual(1, len(errors))
            self.assertEqual("unguarded-testng-fixture-annotation", errors[0]["code"])
            self.assertIn("@BeforeSuite", errors[0]["message"])
            self.assertIn("@Test", errors[0]["message"])

    def test_flags_missing_e2e_scope_exclusion_even_when_guarded(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _seed_workflows(root, "!%regex[.*OtherFixture.*]")
            _write_java(
                root,
                "com/shaft/listeners/SampleLifecycleFixture.java",
                """
                package com.shaft.listeners;
                import org.testng.annotations.BeforeSuite;
                import org.testng.annotations.Test;
                final class SampleLifecycleFixture {
                    private static boolean isProgrammaticRun() { return false; }
                    public static class Inner {
                        @BeforeSuite
                        public void init() {
                            if (!isProgrammaticRun()) { return; }
                            System.out.println("guarded");
                        }
                        @Test
                        public void emptyNoop() {}
                    }
                }
                """,
            )
            errors = guard.validate_repository(root)
            codes = [e["code"] for e in errors]
            self.assertEqual(["unexcluded-testng-fixture", "unexcluded-testng-fixture"], codes)

    def test_allows_guarded_and_excluded_fixture(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _seed_workflows(root, "!%regex[.*SampleLifecycleFixture.*]")
            _write_java(
                root,
                "com/shaft/listeners/SampleLifecycleFixture.java",
                """
                package com.shaft.listeners;
                import org.testng.annotations.BeforeSuite;
                import org.testng.annotations.Test;
                final class SampleLifecycleFixture {
                    private static boolean isProgrammaticRun() { return false; }
                    public static class Inner {
                        @BeforeSuite
                        public void init() {
                            if (!isProgrammaticRun()) { return; }
                            System.out.println("guarded");
                        }
                        @Test
                        public void emptyNoop() {}
                    }
                }
                """,
            )
            self.assertEqual([], guard.validate_repository(root))

    def test_ignores_commented_out_annotations_and_abstract_bases_without_suite_hooks(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _seed_workflows(root)
            _write_java(
                root,
                "com/shaft/api/CommentedOnlyHelper.java",
                """
                package com.shaft.api;
                import org.testng.annotations.Test;
                public class CommentedOnlyHelper {
                    // @Test
                    /* @BeforeSuite */
                    public void helper() {
                        String doc = "@BeforeSuite @Test";
                    }
                }
                """,
            )
            _write_java(
                root,
                "testPackage/AbstractBase.java",
                """
                package testPackage;
                import org.testng.annotations.BeforeClass;
                abstract public class AbstractBase {
                    @BeforeClass
                    public void setup() {}
                }
                """,
            )
            self.assertEqual([], guard.validate_repository(root))

    def test_flags_fqn_annotations_without_import(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _seed_workflows(root, "!%regex[.*FqnFixture.*]")
            _write_java(
                root,
                "com/shaft/listeners/FqnFixture.java",
                """
                package com.shaft.listeners;
                public class FqnFixture {
                    @org.testng.annotations.BeforeSuite
                    public void poison() {
                        throw new IllegalStateException("fqn boom");
                    }
                }
                """,
            )
            errors = guard.validate_repository(root)
            self.assertEqual(["unguarded-testng-fixture-annotation"], [e["code"] for e in errors])
            self.assertIn("@BeforeSuite", errors[0]["message"])

    def test_handles_stacked_annotations_with_brace_array_initializers(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _seed_workflows(root, "!%regex[.*StackedFixture.*]")
            _write_java(
                root,
                "com/shaft/listeners/StackedFixture.java",
                """
                package com.shaft.listeners;
                import org.testng.annotations.BeforeSuite;
                import org.testng.annotations.Test;
                public class StackedFixture {
                    private static boolean isProgrammaticRun() { return false; }
                    @BeforeSuite
                    @SuppressWarnings({"unchecked", "rawtypes"})
                    public void guardedSuite() {
                        if (!isProgrammaticRun()) { return; }
                        System.out.println("ok");
                    }
                    @Test
                    @SuppressWarnings({"unchecked"})
                    public void unguardedEvil() {
                        throw new RuntimeException("boom");
                    }
                }
                """,
            )
            errors = guard.validate_repository(root)
            self.assertEqual(["unguarded-testng-fixture-annotation"], [e["code"] for e in errors])
            self.assertIn("@Test", errors[0]["message"])
            self.assertNotIn("@BeforeSuite", errors[0]["message"])

    def test_flags_class_level_test_annotation_on_non_test_file(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _seed_workflows(root, "!%regex[.*ClassAnnotatedHelper.*]")
            _write_java(
                root,
                "com/shaft/listeners/ClassAnnotatedHelper.java",
                """
                package com.shaft.listeners;
                import org.testng.annotations.Test;
                @Test
                public class ClassAnnotatedHelper {
                    public void runsImplicitly() {
                        System.out.println("poison");
                    }
                }
                """,
            )
            errors = guard.validate_repository(root)
            self.assertEqual(["class-level-testng-annotation"], [e["code"] for e in errors])

    def test_exclusion_matching_is_boundary_aware_and_fails_closed_on_missing_workflows(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            # Scope excludes TestNgLifecycleFixtures, NOT short stem "Fixtures"
            _seed_workflows(root, "!%regex[.*TestNgLifecycleFixtures.*]")
            _write_java(
                root,
                "com/shaft/listeners/Fixtures.java",
                """
                package com.shaft.listeners;
                import org.testng.annotations.BeforeSuite;
                public class Fixtures {
                    private static boolean isProgrammaticRun() { return false; }
                    @BeforeSuite
                    public void guarded() { if (!isProgrammaticRun()) { return; } }
                }
                """,
            )
            errors = guard.validate_repository(root)
            self.assertEqual(["unexcluded-testng-fixture", "unexcluded-testng-fixture"], [e["code"] for e in errors])

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "shaft-engine/src/test/java").mkdir(parents=True)
            errors = guard.validate_repository(root)
            self.assertEqual(["missing-e2e-workflow", "missing-e2e-workflow"], [e["code"] for e in errors])

    def test_standard_test_suffix_files_are_exempt(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _seed_workflows(root)
            _write_java(
                root,
                "com/shaft/listeners/LegitSuiteTest.java",
                """
                package com.shaft.listeners;
                import org.testng.annotations.BeforeSuite;
                import org.testng.annotations.Test;
                public class LegitSuiteTest {
                    @BeforeSuite
                    public void setup() { System.out.println("ok"); }
                    @Test
                    public void works() { System.out.println("ok"); }
                }
                """,
            )
            self.assertEqual([], guard.validate_repository(root))


if __name__ == "__main__":
    unittest.main()
