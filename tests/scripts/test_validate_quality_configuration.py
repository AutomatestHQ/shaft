import tempfile
import unittest
from pathlib import Path

import sys as _sys; from pathlib import Path as _Path; _sys.path.insert(0, str(_Path(__file__).resolve().parents[2]))  # noqa: E402,E702 - self-locating under python3 -I (#7197)
from scripts.ci.validate_quality_configuration import (
    validate_browser_matrix_scope_policy,
    validate_codeql_build_mode,
    validate_grid_jobs_skip_infrastructure_tests,
    validate_maven_jvm_configuration,
    validate_pr_gate_shaft_engine_unit_selectors,
    validate_quality_configuration,
    validate_scheduled_build_retry,
    validate_surefire_jacoco_arg_lines,
    validate_windows_appium_retry,
    validate_workflow_coverage_policy,
    validate_workflow_readme_inventory,
)

PLAYWRIGHT_GRID_EXCLUSION = "!%regex[.*playwright.*PlaywrightActionsE2ETest.*]"
LAZY_GRID_EXCLUSION = "!%regex[.*LazyLoadingFixtureLiveTest.*]"
UNIT_PACKAGE_EXCLUSION = "!%regex[.*com.shaft.test.unittests.*]"


def workflow_scope(*tokens: str) -> str:
    return f'env:\n  GLOBAL_TESTING_SCOPE: "{", ".join(tokens)}"\n'


def pr_gate_unit_job(selector_lines: str, step_name: str = "Run shaft-engine unit tests") -> str:
    indented_selector = "\n".join(f"          {line}" for line in selector_lines.splitlines())
    return (
        "jobs:\n"
        "  unit-tests:\n"
        "    steps:\n"
        f"      - name: {step_name}\n"
        "        run: >-\n"
        "          mvn --batch-mode -pl shaft-engine test\n"
        f"{indented_selector}\n"
    )


class WorkflowReadmeInventoryTest(unittest.TestCase):
    def test_requires_every_active_workflow_in_local_inventory(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "pr-gate.yml").write_text("name: PR Gate\n", encoding="utf-8")
            (workflows / "live-tools-nightly.yml").write_text("name: Live tools\n", encoding="utf-8")
            (workflows / "README.md").write_text(
                "## Active inventory\n\n"
                "| File | Trigger |\n"
                "|---|---|\n"
                "| `pr-gate.yml` | pull request |\n\n"
                "`live-tools-nightly.yml` is mentioned outside the table.\n",
                encoding="utf-8",
            )

            self.assertEqual(
                validate_workflow_readme_inventory(root),
                [".github/workflows/README.md is missing active workflow: live-tools-nightly.yml"],
            )

            (workflows / "README.md").write_text(
                "## Active inventory\n\n"
                "| File | Trigger |\n"
                "|---|---|\n"
                "| `pr-gate.yml` | pull request |\n"
                "| `live-tools-nightly.yml` | nightly |\n",
                encoding="utf-8",
            )
            self.assertEqual(validate_workflow_readme_inventory(root), [])


def missing_coverage_error(workflow: str, job: str) -> str:
    return (
        f".github/workflows/{workflow} job {job!r} runs JVM tests without "
        "upload-jacoco-coverage or post-test-report"
    )


class ValidateQualityConfigurationTest(unittest.TestCase):
    def test_scheduled_builds_retry_only_restartable_launches(self):
        workflow = """
jobs:
  acceptance:
    steps:
      - run: bash scripts/ci/build_retry.sh 2 60 mvn package -DskipTests
      - run: mvn test -Dtest=AcceptanceTest
"""

        self.assertEqual(validate_scheduled_build_retry({"scheduled.yml": workflow}), [])

    def test_scheduled_build_retry_rejects_unwrapped_prep_and_allows_wrapped_tests(self):
        workflow = """
jobs:
  acceptance:
    steps:
      - run: mvn package -DskipTests
      - run: bash scripts/ci/build_retry.sh 2 60 mvn test -Dtest=AcceptanceTest
"""

        self.assertEqual(
            validate_scheduled_build_retry({"scheduled.yml": workflow}),
            ["scheduled.yml job 'acceptance' restartable build must use build_retry.sh"],
        )

    def test_windows_appium_prepares_dependencies_with_retry_then_runs_tests_once(self):
        workflow = """
jobs:
  Windows_Appium_Desktop_Local:
    steps:
      - name: Prepare dependencies
        run: bash scripts/ci/build_retry.sh 2 60 mvn -pl shaft-engine -am -e test "-DskipTests"
      - name: Run tests
        run: |
          Start-Appium
          mvn -pl shaft-engine -am -e test "-DrunWindowsDesktopE2E=true"
"""

        self.assertEqual(validate_windows_appium_retry(workflow), [])

    def test_windows_appium_runtime_test_cannot_be_wrapped_for_retry(self):
        workflow = """
jobs:
  Windows_Appium_Desktop_Local:
    steps:
      - name: Prepare dependencies
        run: bash scripts/ci/build_retry.sh 2 60 mvn -pl shaft-engine -am -e test "-DskipTests"
      - name: Run tests
        run: |
          Start-Appium
          bash scripts/ci/build_retry.sh 2 60 mvn -pl shaft-engine -am -e test "-DrunWindowsDesktopE2E=true"
"""

        self.assertEqual(
            validate_windows_appium_retry(workflow),
            [
                "e2eLocalTests.yml Windows Appium dependency preparation must use transfer-only retry "
                "and the runtime test must execute once"
            ],
        )

    def test_repository_configuration_is_valid(self):
        self.assertEqual(validate_quality_configuration(), [])

    def test_dependabot_npm_setup_must_include_appium_windows(self):
        from scripts.ci.validate_quality_configuration import _dependabot_covers_npm_setup_directories

        missing_windows = """
version: 2
updates:
  - package-ecosystem: "npm"
    directories:
      - "/shaft-infrastructure/src/main/resources/com/shaft/infrastructure/appium"
      - "/shaft-infrastructure/src/main/resources/com/shaft/infrastructure/appium-ios"
      - "/shaft-infrastructure/src/main/resources/com/shaft/infrastructure/reporting"
"""
        errors = _dependabot_covers_npm_setup_directories(missing_windows)
        self.assertEqual(1, len(errors))
        self.assertIn("appium-windows", errors[0])

        complete = missing_windows + '      - "/shaft-infrastructure/src/main/resources/com/shaft/infrastructure/appium-windows"\n'
        self.assertEqual([], _dependabot_covers_npm_setup_directories(complete))

    def test_live_pr_gate_includes_rfc8259_and_threadlocal_guards(self):
        self.assertEqual(validate_pr_gate_shaft_engine_unit_selectors(), [])

    def test_pr_gate_shaft_engine_unit_selector_requires_rfc8259_and_threadlocal_guards(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "pr-gate.yml").write_text(
                pr_gate_unit_job("'-Dtest=com/shaft/test/unittests/*, FailureTraceReporterTest'"),
                encoding="utf-8",
            )
            self.assertEqual(
                validate_pr_gate_shaft_engine_unit_selectors(root),
                [
                    "pr-gate.yml shaft-engine -Dtest must include "
                    "com.shaft.tools.io.internal.Rfc8259SiblingEscapeJsonTest, "
                    "testPackage.ThreadLocalGuiTeardownGuardTest"
                ],
            )

    def test_grid_run_tests_must_not_also_make_infrastructure_modules(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "e2eTests.yml").write_text(
                "jobs:\n"
                "  Ubuntu_Firefox_Grid:\n"
                "    steps:\n"
                "      - name: Run tests\n"
                '        run: mvn -pl shaft-engine -am -e test "-Dtest=${GLOBAL_TESTING_SCOPE}"\n'
                "  Ubuntu_Chrome_Grid:\n"
                "    steps:\n"
                "      - name: Run tests\n"
                '        run: mvn -pl shaft-engine -e test "-Dtest=${GLOBAL_TESTING_SCOPE}"\n'
                "  Ubuntu_MicrosoftEdge_Grid:\n"
                "    steps:\n"
                "      - name: Run tests\n"
                '        run: mvn -pl shaft-engine -e test "-Dtest=${GLOBAL_TESTING_SCOPE}"\n',
                encoding="utf-8",
            )

            self.assertEqual(
                validate_grid_jobs_skip_infrastructure_tests(root),
                [
                    "e2eTests.yml job 'Ubuntu_Firefox_Grid' Run tests must not use -am "
                    "(shaft-infrastructure JUnit tests ignore GLOBAL_TESTING_SCOPE)"
                ],
            )

    def test_live_grid_jobs_skip_infrastructure_tests(self):
        self.assertEqual(validate_grid_jobs_skip_infrastructure_tests(), [])

    def test_grid_run_tests_accepts_shaft_engine_without_also_make(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "e2eTests.yml").write_text(
                "jobs:\n"
                "  Ubuntu_Firefox_Grid:\n"
                "    steps:\n"
                "      - name: Run tests\n"
                '        run: mvn -pl shaft-engine -e test "-Dtest=${GLOBAL_TESTING_SCOPE}"\n'
                "  Ubuntu_Chrome_Grid:\n"
                "    steps:\n"
                "      - name: Run tests\n"
                '        run: mvn -pl shaft-engine -e test "-Dtest=${GLOBAL_TESTING_SCOPE}"\n'
                "  Ubuntu_MicrosoftEdge_Grid:\n"
                "    steps:\n"
                "      - name: Run tests\n"
                '        run: mvn -pl shaft-engine -e test "-Dtest=${GLOBAL_TESTING_SCOPE}"\n',
                encoding="utf-8",
            )

            self.assertEqual(validate_grid_jobs_skip_infrastructure_tests(root), [])

    def test_codeql_uses_explicit_manual_build_mode(self):
        root = Path(__file__).resolve().parents[2]
        security_workflow = (root / ".github" / "workflows" / "security.yml").read_text(
            encoding="utf-8"
        )

        self.assertEqual(validate_codeql_build_mode(security_workflow), [])

    def test_codeql_validator_rejects_missing_or_different_build_mode(self):
        workflow = (
            "jobs:\n"
            "  codeql:\n"
            "    steps:\n"
            "      - uses: github/codeql-action/init@v4\n"
            "        with:\n"
            "          languages: java\n"
        )

        error = ["CodeQL initialization must use explicit manual build mode"]
        self.assertEqual(validate_codeql_build_mode(workflow), error)
        self.assertEqual(validate_codeql_build_mode(f"{workflow}          build-mode: none\n"), error)
        self.assertEqual(validate_codeql_build_mode(f"{workflow}          build-mode: manual\n"), [])

    def test_codeql_validator_returns_error_for_malformed_workflow_shapes(self):
        error = ["CodeQL initialization must use explicit manual build mode"]
        malformed_workflows = {
            "null jobs": "jobs:\n",
            "scalar jobs": "jobs: codeql\n",
            "null codeql job": "jobs:\n  codeql:\n",
            "scalar codeql job": "jobs:\n  codeql: analyze\n",
            "null steps": "jobs:\n  codeql:\n    steps:\n",
            "scalar steps": "jobs:\n  codeql:\n    steps: init\n",
            "scalar step": "jobs:\n  codeql:\n    steps:\n      - init\n",
            "null with": (
                "jobs:\n"
                "  codeql:\n"
                "    steps:\n"
                "      - uses: github/codeql-action/init@v4\n"
                "        with:\n"
            ),
            "scalar with": (
                "jobs:\n"
                "  codeql:\n"
                "    steps:\n"
                "      - uses: github/codeql-action/init@v4\n"
                "        with: manual\n"
            ),
        }

        for scenario, workflow in malformed_workflows.items():
            with self.subTest(scenario=scenario):
                self.assertEqual(validate_codeql_build_mode(workflow), error)

    def test_codeql_validator_rejects_yaml_boolean_build_mode(self):
        workflow = (
            "jobs:\n"
            "  codeql:\n"
            "    steps:\n"
            "      - uses: github/codeql-action/init@v4\n"
            "        with:\n"
            "          build-mode: yes\n"
        )

        self.assertEqual(
            validate_codeql_build_mode(workflow),
            ["CodeQL initialization must use explicit manual build mode"],
        )

    def test_local_browser_matrix_excludes_pr_gate_owned_unit_tests(self):
        root = Path(__file__).resolve().parents[2]
        local_e2e_workflow = (root / ".github" / "workflows" / "e2eLocalTests.yml").read_text(
            encoding="utf-8"
        )
        grid_e2e_workflow = (root / ".github" / "workflows" / "e2eTests.yml").read_text(
            encoding="utf-8"
        )
        self.assertIn("--e2e-exclusions", local_e2e_workflow)
        self.assertIn("--scope-file scripts/ci/unit-test-scope.txt", local_e2e_workflow)
        self.assertIn("--e2e-exclusions", grid_e2e_workflow)
        self.assertIn("--scope-file scripts/ci/unit-test-scope.txt", grid_e2e_workflow)

    def test_dynamic_browser_matrix_scope_rejects_missing_exclusions_wiring_or_manifest(self):
        from scripts.ci.validate_quality_configuration import LOCAL_BROWSER_SCOPE_JOBS, NATIVE_SELENIUM_GRID_JOBS

        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            scope_file = root / "scripts" / "ci" / "unit-test-scope.txt"
            scope_file.parent.mkdir(parents=True)
            scope_file.write_text("com/shaft/test/unittests/*\nExampleUnitTest\n", encoding="utf-8")

            grid_jobs = "\n".join(
                f"  {name}:\n    steps:\n      - name: Run tests\n"
                "        run: python3 scripts/ci/shard_test_selector.py --e2e-exclusions "
                "--scope-file scripts/ci/unit-test-scope.txt --test-root shaft-engine/src/test/java\n"
                for name in NATIVE_SELENIUM_GRID_JOBS
            )
            local_jobs = "\n".join(
                f"  {name}:\n    steps:\n      - name: Run tests\n"
                "        run: python3 scripts/ci/shard_test_selector.py --e2e-exclusions "
                "--scope-file scripts/ci/unit-test-scope.txt --test-root shaft-engine/src/test/java\n"
                for name in LOCAL_BROWSER_SCOPE_JOBS
            )
            (workflows / "e2eTests.yml").write_text(
                workflow_scope("!%regex[.*DatabaseActions.*]", PLAYWRIGHT_GRID_EXCLUSION, LAZY_GRID_EXCLUSION)
                + "jobs:\n" + grid_jobs,
                encoding="utf-8",
            )
            (workflows / "e2eLocalTests.yml").write_text(
                workflow_scope("!%regex[.*DatabaseActions.*]") + "jobs:\n" + local_jobs,
                encoding="utf-8",
            )
            (workflows / "pr-gate.yml").write_text(
                pr_gate_unit_job(
                    "python3 scripts/ci/shard_test_selector.py --scope-file scripts/ci/unit-test-scope.txt "
                    "--test-root shaft-engine/src/test/java"
                ),
                encoding="utf-8",
            )
            self.assertEqual([], validate_browser_matrix_scope_policy(root))

            # Removing --e2e-exclusions from one local job fails closed.
            (workflows / "e2eLocalTests.yml").write_text(
                workflow_scope("!%regex[.*DatabaseActions.*]")
                + "jobs:\n"
                + local_jobs.replace("--e2e-exclusions", "", 1),
                encoding="utf-8",
            )
            errors = validate_browser_matrix_scope_policy(root)
            self.assertEqual(1, len(errors))
            self.assertIn("Windows_Edge_Local", errors[0])

            # Removing unit-test-scope.txt fails closed.
            (workflows / "e2eLocalTests.yml").write_text(
                workflow_scope("!%regex[.*DatabaseActions.*]") + "jobs:\n" + local_jobs,
                encoding="utf-8",
            )
            scope_file.unlink()
            errors_missing = validate_browser_matrix_scope_policy(root)
            self.assertEqual(1, len(errors_missing))
            self.assertIn("unit-test-scope.txt", errors_missing[0])

    def test_rejects_local_browser_scope_that_omits_pr_gate_owned_unit_tests(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "e2eTests.yml").write_text(
                workflow_scope(
                    "!%regex[.*DatabaseActions.*]",
                    PLAYWRIGHT_GRID_EXCLUSION,
                    LAZY_GRID_EXCLUSION,
                    UNIT_PACKAGE_EXCLUSION,
                    "!%regex[.*ExampleUnitTest.*]",
                ),
                encoding="utf-8",
            )
            (workflows / "e2eLocalTests.yml").write_text(
                workflow_scope("!%regex[.*DatabaseActions.*]"),
                encoding="utf-8",
            )
            (workflows / "pr-gate.yml").write_text(
                pr_gate_unit_job("'-Dtest=com/shaft/test/unittests/*, ExampleUnitTest'"),
                encoding="utf-8",
            )

            self.assertEqual(
                validate_browser_matrix_scope_policy(root),
                [
                    "e2eLocalTests.yml must exclude PR-gate-owned unit tests: "
                    "!%regex[.*com.shaft.test.unittests.*], !%regex[.*ExampleUnitTest.*]"
                ],
            )

    def test_rejects_browser_exclusion_that_loses_pr_gate_ownership(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            local_scope = workflow_scope(
                UNIT_PACKAGE_EXCLUSION,
                "!%regex[.*ExampleUnitTest.*]",
            )
            (workflows / "e2eTests.yml").write_text(
                workflow_scope(
                    PLAYWRIGHT_GRID_EXCLUSION,
                    LAZY_GRID_EXCLUSION,
                    UNIT_PACKAGE_EXCLUSION,
                    "!%regex[.*ExampleUnitTest.*]",
                ),
                encoding="utf-8",
            )
            (workflows / "e2eLocalTests.yml").write_text(local_scope, encoding="utf-8")
            (workflows / "pr-gate.yml").write_text(
                pr_gate_unit_job("'-Dtest=com/shaft/test/unittests/*'"),
                encoding="utf-8",
            )

            self.assertEqual(
                validate_browser_matrix_scope_policy(root),
                [
                    "pr-gate.yml must retain unit-test ownership for browser-matrix exclusions: "
                    "ExampleUnitTest"
                ],
            )

    def test_rejects_grid_only_exclusion_in_local_browser_scope(self):
        for forbidden in (
            PLAYWRIGHT_GRID_EXCLUSION,
            LAZY_GRID_EXCLUSION,
        ):
            with self.subTest(forbidden=forbidden), tempfile.TemporaryDirectory() as temp_dir:
                root = Path(temp_dir)
                workflows = root / ".github" / "workflows"
                workflows.mkdir(parents=True)
                (workflows / "e2eTests.yml").write_text(
                    workflow_scope(
                        "!%regex[.*DatabaseActions.*]",
                        PLAYWRIGHT_GRID_EXCLUSION,
                        LAZY_GRID_EXCLUSION,
                        UNIT_PACKAGE_EXCLUSION,
                    ),
                    encoding="utf-8",
                )
                (workflows / "e2eLocalTests.yml").write_text(
                    workflow_scope("!%regex[.*DatabaseActions.*]", forbidden, UNIT_PACKAGE_EXCLUSION),
                    encoding="utf-8",
                )
                (workflows / "pr-gate.yml").write_text(
                    pr_gate_unit_job("'-Dtest=com/shaft/test/unittests/*'"),
                    encoding="utf-8",
                )

                self.assertEqual(
                    validate_browser_matrix_scope_policy(root),
                    [
                        "e2eLocalTests.yml contains exclusions outside the shared "
                        f"local-browser scope: {forbidden}"
                    ],
                )

    def test_pr_gate_ownership_requires_exact_positive_selector(self):
        selector_lines = {
            "comment-only": (
                "# '-Dtest=com/shaft/test/unittests/*, ExampleUnitTest'\n"
                "'-Dtest=com/shaft/test/unittests/*'"
            ),
            "negative": "'-Dtest=com/shaft/test/unittests/*, !ExampleUnitTest'",
            "prefix-collision": "'-Dtest=com/shaft/test/unittests/*, ExampleUnitTestExtra'",
        }
        for scenario, selector in selector_lines.items():
            with self.subTest(scenario=scenario), tempfile.TemporaryDirectory() as temp_dir:
                root = Path(temp_dir)
                workflows = root / ".github" / "workflows"
                workflows.mkdir(parents=True)
                local_scope = workflow_scope(
                    UNIT_PACKAGE_EXCLUSION,
                    "!%regex[.*ExampleUnitTest.*]",
                )
                (workflows / "e2eTests.yml").write_text(
                    workflow_scope(
                        PLAYWRIGHT_GRID_EXCLUSION,
                        LAZY_GRID_EXCLUSION,
                        UNIT_PACKAGE_EXCLUSION,
                        "!%regex[.*ExampleUnitTest.*]",
                    ),
                    encoding="utf-8",
                )
                (workflows / "e2eLocalTests.yml").write_text(local_scope, encoding="utf-8")
                (workflows / "pr-gate.yml").write_text(
                    pr_gate_unit_job(selector),
                    encoding="utf-8",
                )

                self.assertEqual(
                    validate_browser_matrix_scope_policy(root),
                    [
                        "pr-gate.yml must retain unit-test ownership for browser-matrix "
                        "exclusions: ExampleUnitTest"
                    ],
                )

    def test_requires_each_grid_only_exclusion_exactly_once(self):
        for missing in (PLAYWRIGHT_GRID_EXCLUSION, LAZY_GRID_EXCLUSION):
            with self.subTest(missing=missing), tempfile.TemporaryDirectory() as temp_dir:
                root = Path(temp_dir)
                workflows = root / ".github" / "workflows"
                workflows.mkdir(parents=True)
                grid_scope = [PLAYWRIGHT_GRID_EXCLUSION, LAZY_GRID_EXCLUSION, UNIT_PACKAGE_EXCLUSION]
                grid_scope.remove(missing)
                (workflows / "e2eTests.yml").write_text(workflow_scope(*grid_scope), encoding="utf-8")
                (workflows / "e2eLocalTests.yml").write_text(
                    workflow_scope(UNIT_PACKAGE_EXCLUSION),
                    encoding="utf-8",
                )
                (workflows / "pr-gate.yml").write_text(
                    pr_gate_unit_job("'-Dtest=com/shaft/test/unittests/*'"),
                    encoding="utf-8",
                )

                self.assertEqual(
                    validate_browser_matrix_scope_policy(root),
                    [f"e2eTests.yml must contain each grid-only exclusion exactly once: {missing}"],
                )

    def test_ignores_unit_selector_outside_the_owning_job_and_step(self):
        unrelated_selector = "'-Dtest=com/shaft/test/unittests/*, ExampleUnitTest'"
        scenarios = {
            "disabled-job": (
                "jobs:\n"
                "  disabled-tests:\n"
                "    if: false\n"
                "    steps:\n"
                "      - name: Run shaft-engine unit tests\n"
                "        run: >-\n"
                f"          {unrelated_selector}\n"
                + pr_gate_unit_job("'-Dtest=com/shaft/test/unittests/*'").removeprefix("jobs:\n")
            ),
            "wrong-step": pr_gate_unit_job(unrelated_selector, step_name="Document unit selectors")
            + "      - name: Run shaft-engine unit tests\n"
            + "        run: >-\n"
            + "          '-Dtest=com/shaft/test/unittests/*'\n",
            "unnamed-disabled-step": pr_gate_unit_job("'-Dtest=com/shaft/test/unittests/*'")
            + "      - if: false\n"
            + "        run: >-\n"
            + f"          {unrelated_selector}\n",
        }
        for scenario, pr_gate in scenarios.items():
            with self.subTest(scenario=scenario), tempfile.TemporaryDirectory() as temp_dir:
                root = Path(temp_dir)
                workflows = root / ".github" / "workflows"
                workflows.mkdir(parents=True)
                (workflows / "e2eTests.yml").write_text(
                    workflow_scope(
                        PLAYWRIGHT_GRID_EXCLUSION,
                        LAZY_GRID_EXCLUSION,
                        UNIT_PACKAGE_EXCLUSION,
                        "!%regex[.*ExampleUnitTest.*]",
                    ),
                    encoding="utf-8",
                )
                (workflows / "e2eLocalTests.yml").write_text(
                    workflow_scope(UNIT_PACKAGE_EXCLUSION, "!%regex[.*ExampleUnitTest.*]"),
                    encoding="utf-8",
                )
                (workflows / "pr-gate.yml").write_text(pr_gate, encoding="utf-8")

                self.assertEqual(
                    validate_browser_matrix_scope_policy(root),
                    [
                        "pr-gate.yml must retain unit-test ownership for browser-matrix "
                        "exclusions: ExampleUnitTest"
                    ],
                )

    def test_browser_matrix_scope_policy_fails_closed_when_workflow_is_missing(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "e2eTests.yml").write_text("", encoding="utf-8")

            self.assertEqual(
                validate_browser_matrix_scope_policy(root),
                [
                    "browser-matrix scope policy is missing workflow files: "
                    "e2eLocalTests.yml, pr-gate.yml"
                ],
            )

    def test_rejects_java_25_only_maven_startup_option(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            (root / ".mvn").mkdir()
            (root / ".mvn" / "jvm.config").write_text(
                "--sun-misc-unsafe-memory-access=allow\n",
                encoding="utf-8",
            )

            self.assertEqual(
                validate_maven_jvm_configuration(root),
                [
                    "Maven JVM configuration must guard Java 25-only options "
                    "for the dependency submission Java 21 runtime"
                ],
            )

    def test_accepts_guarded_java_25_maven_startup_option(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            (root / ".mvn").mkdir()
            (root / ".mvn" / "jvm.config").write_text(
                "-XX:+IgnoreUnrecognizedVMOptions\n"
                "--sun-misc-unsafe-memory-access=allow\n",
                encoding="utf-8",
            )

            self.assertEqual(validate_maven_jvm_configuration(root), [])

    def test_rejects_surefire_arg_line_that_drops_jacoco_injection(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            module = root / "shaft-visual"
            module.mkdir()
            (module / "pom.xml").write_text(
                """<project xmlns="http://maven.apache.org/POM/4.0.0">
    <build>
        <plugins>
            <plugin>
                <artifactId>maven-surefire-plugin</artifactId>
                <configuration>
                    <argLine>${surefireArgLine} ${mockitoAgentArgLine}</argLine>
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>""",
                encoding="utf-8",
            )

            self.assertEqual(
                validate_surefire_jacoco_arg_lines(root),
                ["shaft-visual Surefire argLine must preserve JaCoCo's @{argLine} injection"],
            )

    def test_rejects_optional_jacoco_coverage_in_workflows(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "e2eTests.yml").write_text(
                "steps:\n"
                "  - uses: ./.github/actions/post-test-report\n"
                "    with:\n"
                "      require-coverage: false\n",
                encoding="utf-8",
            )

            self.assertEqual(
                validate_workflow_coverage_policy(root),
                [
                    ".github/workflows/e2eTests.yml must not mark JaCoCo coverage "
                    "optional with 'require-coverage: false'"
                ],
            )

    def test_rejects_jvm_test_job_without_jacoco_upload(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "pr-gate.yml").write_text(
                "jobs:\n"
                "  java-tests:\n"
                "    steps:\n"
                "      - name: Run Java tests\n"
                "        run: mvn --batch-mode -pl shaft-cli test\n",
                encoding="utf-8",
            )

            self.assertEqual(
                validate_workflow_coverage_policy(root),
                [missing_coverage_error("pr-gate.yml", "java-tests")],
            )

    def test_rejects_jvm_test_job_when_only_sibling_job_uploads_coverage(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "coverage.yaml").write_text(
                "jobs:\n"
                "  java-tests:\n"
                "    steps:\n"
                "      - run: |\n"
                "          mvn --batch-mode\n"
                "          -pl shaft-cli test\n"
                "  unrelated-upload:\n"
                "    steps:\n"
                "      - uses: ./.github/actions/upload-jacoco-coverage\n",
                encoding="utf-8",
            )

            self.assertEqual(
                validate_workflow_coverage_policy(root),
                [missing_coverage_error("coverage.yaml", "java-tests")],
            )

    def test_accepts_same_job_coverage_actions_and_ignores_skip_tests_setup(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "coverage.yml").write_text(
                "jobs:\n"
                "  direct-upload:\n"
                "    steps:\n"
                "      - run: mvn -pl shaft-cli test\n"
                "      - if: always()\n"
                "        uses: ./.github/actions/upload-jacoco-coverage\n"
                "  post-test-report:\n"
                "    steps:\n"
                "      - run: gradle -p shaft-intellij test\n"
                "      - if: always()\n"
                "        uses: ./.github/actions/post-test-report\n"
                "  setup-only:\n"
                "    steps:\n"
                "      - run: mvn -pl shaft-mcp -am install -DskipTests\n",
                encoding="utf-8",
            )

            self.assertEqual(validate_workflow_coverage_policy(root), [])

    def test_accepts_conjunction_of_individually_safe_coverage_guards(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "coverage.yml").write_text(
                "jobs:\n"
                "  combined-safe-guards:\n"
                "    steps:\n"
                "      - id: pilot_tests\n"
                "        run: mvn -pl shaft-pilot-core test\n"
                "      - if: always() && github.event_name != 'pull_request' && steps.pilot_tests.outcome != 'skipped'\n"
                "        uses: ./.github/actions/upload-jacoco-coverage\n"
                "  single-event-guard:\n"
                "    steps:\n"
                "      - run: mvn test\n"
                "      - if: always() && github.event_name != 'pull_request'\n"
                "        uses: ./.github/actions/upload-jacoco-coverage\n"
                "  single-outcome-guard:\n"
                "    steps:\n"
                "      - id: unit_tests\n"
                "        run: mvn test\n"
                "      - if: always() && steps.unit_tests.outcome != 'skipped'\n"
                "        uses: ./.github/actions/upload-jacoco-coverage\n",
                encoding="utf-8",
            )

            self.assertEqual(validate_workflow_coverage_policy(root), [])

    def test_detects_maven_wrapper_lifecycle_and_explicit_skip_tests_false(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "coverage.yml").write_text(
                "jobs:\n"
                "  wrapper-verify:\n"
                "    steps:\n"
                "      - run: ./mvnw --batch-mode verify\n"
                "  tests-enabled:\n"
                "    steps:\n"
                "      - run: mvn test -DskipTests=false\n",
                encoding="utf-8",
            )

            self.assertEqual(
                validate_workflow_coverage_policy(root),
                [
                    missing_coverage_error("coverage.yml", "wrapper-verify"),
                    missing_coverage_error("coverage.yml", "tests-enabled"),
                ],
            )

    def test_ignores_echoed_commands_and_rejects_disabled_or_fake_coverage_steps(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "coverage.yml").write_text(
                "jobs:\n"
                "  echo-only:\n"
                "    steps:\n"
                "      - run: echo mvn test\n"
                "  disabled-upload:\n"
                "    steps:\n"
                "      - run: mvn test\n"
                "      - if: false\n"
                "        uses: ./.github/actions/upload-jacoco-coverage\n"
                "  fake-upload:\n"
                "    steps:\n"
                "      - run: |\n"
                "          echo 'uses: ./.github/actions/upload-jacoco-coverage'\n"
                "          mvn test\n",
                encoding="utf-8",
            )

            self.assertEqual(
                validate_workflow_coverage_policy(root),
                [
                    missing_coverage_error("coverage.yml", "disabled-upload"),
                    missing_coverage_error("coverage.yml", "fake-upload"),
                ],
            )

    def test_rejects_coverage_that_cannot_run_after_the_last_test_on_main(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "coverage.yml").write_text(
                "jobs:\n"
                "  before-test:\n"
                "    steps:\n"
                "      - if: always()\n"
                "        uses: ./.github/actions/upload-jacoco-coverage\n"
                "      - run: mvn verify\n"
                "  wrong-ref:\n"
                "    steps:\n"
                "      - run: mvn test\n"
                "      - if: always() && github.ref == 'refs/heads/not-main'\n"
                "        uses: ./.github/actions/upload-jacoco-coverage\n"
                "  success-only:\n"
                "    steps:\n"
                "      - run: gradle test\n"
                "      - uses: ./.github/actions/upload-jacoco-coverage\n"
                "  constant-false:\n"
                "    steps:\n"
                "      - run: mvn test\n"
                "      - if: always() && false\n"
                "        uses: ./.github/actions/upload-jacoco-coverage\n"
                "  pull-request-only:\n"
                "    steps:\n"
                "      - run: mvn test\n"
                "      - if: always() && github.event_name == 'pull_request'\n"
                "        uses: ./.github/actions/upload-jacoco-coverage\n"
                "  unmatched-environment:\n"
                "    steps:\n"
                "      - run: mvn test\n"
                "      - if: always() && env.NEVER_SET != ''\n"
                "        uses: ./.github/actions/upload-jacoco-coverage\n",
                encoding="utf-8",
            )

            self.assertEqual(
                validate_workflow_coverage_policy(root),
                [
                    missing_coverage_error("coverage.yml", "before-test"),
                    missing_coverage_error("coverage.yml", "wrong-ref"),
                    missing_coverage_error("coverage.yml", "success-only"),
                    missing_coverage_error("coverage.yml", "constant-false"),
                    missing_coverage_error("coverage.yml", "pull-request-only"),
                    missing_coverage_error("coverage.yml", "unmatched-environment"),
                ],
            )

    def test_detects_environment_prefixed_jvm_test_command(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            workflows.mkdir(parents=True)
            (workflows / "coverage.yml").write_text(
                "jobs:\n"
                "  environment-prefix:\n"
                "    steps:\n"
                "      - run: FOO=bar JAVA_TOOL_OPTIONS=-Xmx1g mvn test\n",
                encoding="utf-8",
            )

            self.assertEqual(
                validate_workflow_coverage_policy(root),
                [missing_coverage_error("coverage.yml", "environment-prefix")],
            )

    def test_detects_jvm_tests_inside_local_composite_action(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            action = root / ".github" / "actions" / "intellij-verify"
            workflows.mkdir(parents=True)
            action.mkdir(parents=True)
            action.joinpath("action.yml").write_text(
                "runs:\n"
                "  using: composite\n"
                "  steps:\n"
                "    - shell: bash\n"
                "      run: bash scripts/ci/build_retry.sh 2 15 bash shaft-intellij/gradlew -p shaft-intellij check\n",
                encoding="utf-8",
            )
            (workflows / "coverage.yml").write_text(
                "jobs:\n"
                "  intellij:\n"
                "    steps:\n"
                "      - uses: ./.github/actions/intellij-verify\n",
                encoding="utf-8",
            )

            self.assertEqual(
                validate_workflow_coverage_policy(root),
                [missing_coverage_error("coverage.yml", "intellij")],
            )

    def test_ignores_composite_jvm_tests_when_verify_input_is_false(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            workflows = root / ".github" / "workflows"
            action = root / ".github" / "actions" / "intellij-verify"
            workflows.mkdir(parents=True)
            action.mkdir(parents=True)
            action.joinpath("action.yml").write_text(
                "inputs:\n"
                "  verify:\n"
                "    default: 'true'\n"
                "  publish:\n"
                "    default: 'false'\n"
                "runs:\n"
                "  using: composite\n"
                "  steps:\n"
                "    - if: inputs.verify != 'false'\n"
                "      shell: bash\n"
                "      run: bash scripts/ci/build_retry.sh 2 15 bash shaft-intellij/gradlew -p shaft-intellij check\n"
                "    - if: inputs.publish == 'true'\n"
                "      shell: bash\n"
                "      run: bash shaft-intellij/gradlew -p shaft-intellij signPlugin publishPlugin\n",
                encoding="utf-8",
            )
            (workflows / "publish-intellij-plugin.yml").write_text(
                "jobs:\n"
                "  verify:\n"
                "    steps:\n"
                "      - uses: ./.github/actions/intellij-verify\n"
                "      - if: always()\n"
                "        uses: ./.github/actions/upload-jacoco-coverage\n"
                "  publish:\n"
                "    steps:\n"
                "      - uses: ./.github/actions/intellij-verify\n"
                "        with:\n"
                "          publish: 'true'\n"
                "          verify: 'false'\n",
                encoding="utf-8",
            )

            self.assertEqual(validate_workflow_coverage_policy(root), [])

    def test_reports_missing_aggregate_module(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            (root / "pom.xml").write_text(
                '<project xmlns="http://maven.apache.org/POM/4.0.0"><modules/></project>',
                encoding="utf-8",
            )
            (root / ".github" / "workflows").mkdir(parents=True)
            (root / ".github" / "actions").mkdir(parents=True)
            (root / "shaft-engine").mkdir()
            (root / ".github" / "dependabot.yml").write_text("", encoding="utf-8")
            (root / ".github" / "workflows" / "coverage-readiness.yml").write_text("", encoding="utf-8")
            (root / ".github" / "workflows" / "security.yml").write_text("", encoding="utf-8")
            (root / ".github" / "workflows" / "e2eTests.yml").write_text("", encoding="utf-8")
            (root / "shaft-engine" / "pom.xml").write_text("", encoding="utf-8")

            errors = validate_quality_configuration(root)

            self.assertIn("root pom.xml must include report-aggregate", errors)
            self.assertIn("report-aggregate/pom.xml is missing", errors)


    def test_yaml_and_pom_caches_reuse_parsed_asts(self):
        from scripts.ci import validate_quality_configuration as vqc
        vqc._cached_yaml_text.cache_clear()
        vqc._cached_pom_root.cache_clear()
        self.assertEqual([], vqc.validate_quality_configuration(vqc.ROOT))
        misses_1 = vqc._cached_yaml_text.cache_info().misses
        self.assertEqual([], vqc.validate_quality_configuration(vqc.ROOT))
        self.assertEqual(misses_1, vqc._cached_yaml_text.cache_info().misses)
        self.assertGreater(vqc._cached_pom_root.cache_info().hits, 0)

    def test_dashboard_shade_configuration_requires_log4j_transformer_and_jsonassert_exclude(self):
        from scripts.ci.validate_quality_configuration import ROOT, _validate_dashboard_shade_configuration

        self.assertEqual(_validate_dashboard_shade_configuration(ROOT), [])

        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            (root / "shaft-dashboard").mkdir()
            (root / "shaft-dashboard" / "pom.xml").write_text(
                """<project xmlns="http://maven.apache.org/POM/4.0.0">
                  <build><plugins><plugin>
                    <groupId>org.apache.maven.plugins</groupId>
                    <artifactId>maven-shade-plugin</artifactId>
                    <executions><execution><id>shade-standalone-jar</id><configuration>
                      <filters/>
                      <transformers/>
                    </configuration></execution></executions>
                  </plugin></plugins></build>
                </project>""",
                encoding="utf-8",
            )
            errors = _validate_dashboard_shade_configuration(root)
            self.assertEqual(len(errors), 3)
            self.assertTrue(any("log4j-transform-maven-shade-plugin-extensions" in e for e in errors))
            self.assertTrue(any("Log4j2PluginCacheFileTransformer" in e for e in errors))
            self.assertTrue(any("JSONString.class" in e for e in errors))

    def test_pr_gate_summary_fan_in_requires_non_exempt_jobs(self):
        from scripts.ci.validate_quality_configuration import ROOT, _validate_pr_gate_summary_fan_in

        self.assertEqual(_validate_pr_gate_summary_fan_in(ROOT), [])

        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            wf_dir = root / ".github" / "workflows"
            wf_dir.mkdir(parents=True)
            (wf_dir / "pr-gate.yml").write_text(
                """jobs:
  changes: {}
  unit-tests: {}
  unchecked-job: {}
  mutation-testing: {}
  main-red-reaction: {}
  summary:
    needs:
      - changes
      - unchecked-job
    steps:
      - name: Evaluate leg results
        env:
          CHANGES_RESULT: ${{ needs.changes.result }}
          UNCHECKED_RESULT: ${{ needs.unchecked-job.result }}
        run: |
          echo "| changes | ${CHANGES_RESULT} |"
          echo "| unchecked-job | ${UNCHECKED_RESULT} |"
          for result in "${CHANGES_RESULT}"; do echo "$result"; done
""",
                encoding="utf-8",
            )
            errors = _validate_pr_gate_summary_fan_in(root)
            self.assertTrue(any("unit-tests" in e for e in errors))
            self.assertTrue(any("loop is missing ${UNCHECKED_RESULT}" in e for e in errors))
            self.assertFalse(any("mutation-testing" in e for e in errors))
            self.assertFalse(any("main-red-reaction" in e for e in errors))


if __name__ == "__main__":
    unittest.main()
