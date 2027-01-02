"""Tests for scripts/ci/validate_workflow_test_gating.py (issue #6870)."""

from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

import sys as _sys; from pathlib import Path as _Path; _sys.path.insert(0, str(_Path(__file__).resolve().parents[2]))  # noqa: E402,E702 - self-locating under python3 -I (#7197)
from scripts.ci import validate_workflow_test_gating as gating

ENGINE_POM = "<project><testFailureIgnore>true</testFailureIgnore></project>"


class WorkflowTestGatingTest(unittest.TestCase):
    def _root(self, workflow: str) -> Path:
        root = Path(tempfile.mkdtemp())
        (root / "shaft-engine").mkdir()
        (root / "shaft-engine/pom.xml").write_text(ENGINE_POM, encoding="utf-8")
        (root / "shaft-mcp").mkdir()
        (root / "shaft-mcp/pom.xml").write_text("<project/>", encoding="utf-8")
        (root / ".github/workflows").mkdir(parents=True)
        (root / ".github/workflows/w.yml").write_text(workflow, encoding="utf-8")
        return root

    def test_engine_tests_without_assertion_are_flagged(self) -> None:
        root = self._root("jobs:\n  e2e:\n    steps:\n      - name: Run tests\n        run: mvn -pl shaft-engine test\n")
        findings = gating.validate(root)
        self.assertEqual(1, len(findings))
        self.assertIn("Run tests", findings[0])

    def test_continue_on_error_without_assertion_is_flagged(self) -> None:
        root = self._root("jobs:\n  e2e:\n    steps:\n      - name: Run\n        continue-on-error: true\n"
                          "        run: mvn -pl shaft-mcp test\n")
        self.assertEqual(1, len(gating.validate(root)))

    def test_later_report_assertion_and_gating_modules_pass(self) -> None:
        root = self._root("jobs:\n  e2e:\n    steps:\n      - name: Run\n        continue-on-error: true\n"
                          "        run: mvn -pl shaft-engine test\n"
                          "      - uses: ./.github/actions/post-test-report\n"
                          "  mcp:\n    steps:\n      - run: mvn -pl shaft-mcp test\n"
                          "      - run: mvn -pl shaft-engine install -DskipTests\n")
        self.assertEqual([], gating.validate(root))


    def test_pr_gate_paths_filter_flags_missing_or_unwired_script_tests(self) -> None:
        root = self._root("jobs:\n  x:\n    steps: []\n")
        (root / "tests/scripts").mkdir(parents=True)
        (root / "tests/scripts/test_wired.py").write_text("class T: pass\n", encoding="utf-8")
        (root / "tests/scripts/test_unwired.py").write_text("class T: pass\n", encoding="utf-8")
        (root / ".github/workflows/pr-gate.yml").write_text(
            "jobs:\n"
            "  changes:\n"
            "    steps:\n"
            "      - id: filter\n"
            "        with:\n"
            "          filters: |\n"
            "            g:\n"
            "              - 'tests/scripts/test_wired.py'\n"
            "              - 'tests/scripts/test_unwired.py'\n"
            "              - 'tests/scripts/test_missing.py'\n"
            "  run-scripts:\n"
            "    steps:\n"
            "      - run: python3 -m unittest tests.scripts.test_wired\n",
            encoding="utf-8",
        )
        findings = gating.validate(root)
        self.assertEqual(2, len(findings), findings)
        self.assertTrue(any("test_missing.py" in f for f in findings))
        self.assertTrue(any("test_unwired.py" in f for f in findings))

    def test_windows_powershell_unquoted_dotted_maven_property_is_flagged(self) -> None:
        root = self._root(
            "jobs:\n"
            "  cli:\n"
            "    runs-on: ${{ matrix.os }}\n"
            "    strategy:\n"
            "      matrix:\n"
            "        os: ${{ fromJSON(needs.changes.outputs.cli_os) }}\n"
            "    steps:\n"
            "      - name: Build CLI\n"
            "        run: |\n"
            "          mvn -pl shaft-cli `\n"
            "            install '-Dfoo=a#b' -Djacoco.skip=true '-Dgpg.skip'\n"
            "      - name: Non-Windows only OK\n"
            "        if: runner.os != 'Windows'\n"
            "        run: mvn -pl shaft-cli install -Dmaven.javadoc.skip=true\n"
            "  win:\n"
            "    runs-on: windows-2025\n"
            "    steps:\n"
            "      - name: Bash step OK\n"
            "        shell: bash\n"
            "        run: mvn -pl shaft-cli install -DskipTests -Dmaven.javadoc.skip=true\n"
            "      - name: Quoted PowerShell OK\n"
            "        run: mvn -pl shaft-cli install -DskipTests '-Djacoco.skip=true' '-Dmaven.source.skip=true'\n"
        )
        findings = gating.validate(root)
        self.assertEqual(1, len(findings), findings)
        self.assertIn("-Djacoco.skip=true", findings[0])
        self.assertIn("Build CLI", findings[0])

    def test_windows_powershell_mid_token_hash_and_negated_runner_os_are_flagged(self) -> None:
        root = self._root(
            "jobs:\n"
            "  win:\n"
            "    runs-on: windows-2025\n"
            "    steps:\n"
            "      - name: Mid-token hash test selector\n"
            "        run: mvn test -Dtest=MyClass#myMethod -Djacoco.skip=true # trailing -Dignored.prop=1\n"
            "      - name: Quoted-prefix mid-token hash test selector\n"
            "        run: mvn test -Dtest=\"MyClass\"#myMethod -Dmaven.test.failure.ignore=false\n"
            "      - name: Negated Linux guard\n"
            "        if: \"!(runner.os == 'Linux')\"\n"
            "        run: mvn test -Dmaven.javadoc.skip=true\n"
            "      - name: Negated compound guard\n"
            "        if: always() && !(steps.a.outputs.b == '1' && runner.os == 'macOS')\n"
            "        run: mvn test -Dmaven.source.skip=true\n"
            "      - name: Positive Linux compound guard OK\n"
            "        if: ${{ always() && (runner.os == 'Linux') }}\n"
            "        run: mvn test -Dmaven.javadoc.skip=true\n"
        )
        findings = gating.validate(root)
        self.assertEqual(4, len(findings), findings)
        joined = "\n".join(findings)
        self.assertIn("Mid-token hash test selector", joined)
        self.assertIn("Quoted-prefix mid-token hash test selector", joined)
        self.assertIn("-Dmaven.test.failure.ignore=false", joined)
        self.assertIn("-Djacoco.skip=true", joined)
        self.assertNotIn("-Dignored.prop=1", joined)
        self.assertIn("Negated Linux guard", joined)
        self.assertIn("Negated compound guard", joined)

    def test_shaft_engine_selector_guard_flags_missing_verify_inline_subshell_and_unregistered_test(self) -> None:
        root = self._root("jobs:\n  x:\n    steps: []\n")
        ut = root / "shaft-engine/src/test/java/com/shaft/foo/OmittedGuardUnitTest.java"
        ut.parent.mkdir(parents=True)
        ut.write_text("class OmittedGuardUnitTest {}", encoding="utf-8")
        (root / ".github/workflows/pr-gate.yml").write_text(
            "jobs:\n"
            "  unit-tests:\n"
            "    steps:\n"
            "      - name: Run shaft-engine unit tests\n"
            "        run: >-\n"
            "          bash scripts/ci/mvn_offline_probe.sh -pl shaft-engine test\n"
            "          \"-Dtest=$(python3 scripts/ci/shard_test_selector.py --index 1 --total 5 --selector\n"
            "          '-Dtest=com/shaft/test/unittests/*'\n"
            "          )\"\n",
            encoding="utf-8",
        )
        findings = gating.shaft_engine_selector_guard_findings(root)
        self.assertEqual(3, len(findings), findings)
        joined = "\n".join(findings)
        self.assertIn("--verify-test-root shaft-engine/src/test/java", joined)
        self.assertIn("shell variable", joined)
        self.assertIn("com/shaft/foo/OmittedGuardUnitTest.java", joined)

        # Missing single-quoted '-Dtest=...' selector and unquoted -Dtest=$(...) also fail closed.
        (root / ".github/workflows/pr-gate.yml").write_text(
            "jobs:\n"
            "  unit-tests:\n"
            "    steps:\n"
            "      - name: Run shaft-engine unit tests\n"
            "        run: mvn -pl shaft-engine test -Dtest=$(python3 scripts/ci/shard_test_selector.py --verify-test-root /tmp)\n",
            encoding="utf-8",
        )
        missing_sel = gating.shaft_engine_selector_guard_findings(root)
        self.assertEqual(3, len(missing_sel), missing_sel)
        self.assertTrue(any("--scope-file/--test-root pair" in f for f in missing_sel), missing_sel)

        # --scope-file pointing at a missing manifest fails closed; valid manifest + test-root passes.
        (root / ".github/workflows/pr-gate.yml").write_text(
            "jobs:\n"
            "  unit-tests:\n"
            "    steps:\n"
            "      - name: Run shaft-engine unit tests\n"
            "        run: |\n"
            '          SHARD_TESTS="$(python3 scripts/ci/shard_test_selector.py --index 1 --total 5 '
            "--scope-file scripts/ci/unit-test-scope.txt --test-root shaft-engine/src/test/java "
            '--verify-test-root shaft-engine/src/test/java)"\n',
            encoding="utf-8",
        )
        missing_manifest = gating.shaft_engine_selector_guard_findings(root)
        self.assertEqual(1, len(missing_manifest), missing_manifest)
        self.assertIn("missing --scope-file", missing_manifest[0])

        scope_file = root / "scripts/ci/unit-test-scope.txt"
        scope_file.parent.mkdir(parents=True)
        scope_file.write_text("com/shaft/test/unittests/*\n", encoding="utf-8")
        self.assertEqual([], gating.shaft_engine_selector_guard_findings(root))

        # Narrowed prefix path under shaft-engine/src/test/java must also fail closed.
        (root / ".github/workflows/pr-gate.yml").write_text(
            "jobs:\n"
            "  unit-tests:\n"
            "    steps:\n"
            "      - name: Run shaft-engine unit tests\n"
            "        run: |\n"
            "          SHARD_TESTS=\"$(python3 scripts/ci/shard_test_selector.py --index 1 --total 5 --verify-test-root shaft-engine/src/test/java/com/shaft/test/unittests --selector \\\n"
            "          '-Dtest=com/shaft/test/unittests/*, OmittedGuardUnitTest'\n"
            "          )\"\n",
            encoding="utf-8",
        )
        narrowed = gating.shaft_engine_selector_guard_findings(root)
        self.assertEqual(1, len(narrowed), narrowed)
        self.assertIn("--verify-test-root shaft-engine/src/test/java", narrowed[0])

    def test_repository_workflows_are_gated(self) -> None:
        self.assertEqual([], gating.validate())


if __name__ == "__main__":
    unittest.main()
