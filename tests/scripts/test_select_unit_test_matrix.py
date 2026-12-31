"""Unit and contract tests for reverse-dependency unit-test matrix selection (#8748)."""

from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

import yaml

import sys as _sys; from pathlib import Path as _Path; _sys.path.insert(0, str(_Path(__file__).resolve().parents[2]))  # noqa: E402,E702 - self-locating under python3 -I (#7197)
from scripts.ci import select_unit_test_matrix as selector

ROOT = Path(__file__).resolve().parents[2]
PR_GATE = ROOT / ".github/workflows/pr-gate.yml"


def _modules_from(entries: list[dict[str, object]]) -> set[str]:
    return {str(item["module"]) for item in entries}


class SelectUnitTestMatrixTest(unittest.TestCase):
    def test_leaf_module_shaft_mcp_runs_only_shaft_mcp(self) -> None:
        entries, mode = selector.select_unit_test_matrix(
            ["shaft-mcp/src/main/java/com/shaft/mcp/ShaftMcpApplication.java"],
            event_name="pull_request",
            labels={"bug"},
            root=ROOT,
        )
        self.assertEqual("scoped", mode)
        self.assertEqual([{"module": "shaft-mcp"}], entries)

    def test_mid_tier_pilot_core_runs_dependents_without_shaft_engine(self) -> None:
        entries, mode = selector.select_unit_test_matrix(
            ["shaft-pilot-core/src/main/java/com/shaft/pilot/agent/LocalAgentService.java"],
            event_name="pull_request",
            labels={"bug"},
            root=ROOT,
        )
        self.assertEqual("scoped", mode)
        modules = _modules_from(entries)
        self.assertIn("shaft-pilot-core", modules)
        self.assertIn("shaft-doctor", modules)
        self.assertIn("shaft-mcp", modules)
        self.assertIn("shaft-capture", modules)
        self.assertNotIn("shaft-engine", modules)
        self.assertNotIn("shaft-browserstack", modules)
        self.assertNotIn("shaft-video", modules)

    def test_shaft_engine_change_includes_all_five_shards_and_dependents(self) -> None:
        entries, mode = selector.select_unit_test_matrix(
            ["shaft-engine/src/main/java/com/shaft/cli/FileActions.java"],
            event_name="pull_request",
            labels={"bug"},
            root=ROOT,
        )
        self.assertIn(mode, {"scoped", "full"})
        engine_legs = [
            (item["module"], item["shard"], item["leg"])
            for item in entries
            if item["module"] == "shaft-engine"
        ]
        self.assertEqual(
            [
                ("shaft-engine", 1, "shaft-engine-shard-1"),
                ("shaft-engine", 2, "shaft-engine-shard-2"),
                ("shaft-engine", 3, "shaft-engine-shard-3"),
                ("shaft-engine", 4, "shaft-engine-shard-4"),
                ("shaft-engine", 5, "shaft-engine-shard-5"),
            ],
            engine_legs,
        )
        # #8748 LPT order: critical-path shaft-engine shards must schedule first.
        self.assertEqual(
            ["shaft-engine-shard-1", "shaft-engine-shard-2", "shaft-engine-shard-3", "shaft-engine-shard-4", "shaft-engine-shard-5"],
            [entry.get("leg") for entry in entries[:5]],
        )
        self.assertIn("shaft-mcp", _modules_from(entries))

    def test_shaft_engine_test_only_change_runs_only_engine_shards(self) -> None:
        entries, mode = selector.select_unit_test_matrix(
            ["shaft-engine/src/test/java/com/shaft/cli/FileActionsTests.java"],
            event_name="pull_request",
            labels={"bug"},
            root=ROOT,
        )
        self.assertEqual("scoped", mode)
        self.assertEqual(
            [
                {"module": "shaft-engine", "shard": 1, "leg": "shaft-engine-shard-1"},
                {"module": "shaft-engine", "shard": 2, "leg": "shaft-engine-shard-2"},
                {"module": "shaft-engine", "shard": 3, "leg": "shaft-engine-shard-3"},
                {"module": "shaft-engine", "shard": 4, "leg": "shaft-engine-shard-4"},
                {"module": "shaft-engine", "shard": 5, "leg": "shaft-engine-shard-5"},
            ],
            entries,
        )

    def test_test_only_change_still_propagates_to_explicit_test_jar_consumers(self) -> None:
        # assert-justified: synthetic Maven POM XML fixture testing <type>test-jar</type> propagation
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            root_pom = "\n".join([
                '<project xmlns="http://maven.apache.org/POM/4.0.0">',
                "  <modules>",
                "    <module>shaft-engine</module>",
                "    <module>shaft-mcp</module>",
                "    <module>shaft-visual</module>",
                "  </modules>",
                "</project>",
            ])
            (root / "pom.xml").write_text(root_pom, encoding="utf-8")
            poms = {
                "shaft-engine": [
                    '<project xmlns="http://maven.apache.org/POM/4.0.0">',
                    "  <artifactId>shaft-engine</artifactId>",
                    "</project>",
                ],
                "shaft-mcp": [
                    '<project xmlns="http://maven.apache.org/POM/4.0.0">',
                    "  <artifactId>shaft-mcp</artifactId>",
                    "  <dependencies><dependency>",
                    "    <groupId>io.github.shafthq</groupId>",
                    "    <artifactId>shaft-engine</artifactId>",
                    "    <type>test-jar</type>",
                    "  </dependency></dependencies>",
                    "</project>",
                ],
                "shaft-visual": [
                    '<project xmlns="http://maven.apache.org/POM/4.0.0">',
                    "  <artifactId>shaft-visual</artifactId>",
                    "  <dependencies><dependency>",
                    "    <groupId>io.github.shafthq</groupId>",
                    "    <artifactId>shaft-engine</artifactId>",
                    "  </dependency></dependencies>",
                    "</project>",
                ],
            }
            for mod, lines in poms.items():
                (root / mod).mkdir()
                (root / mod / "pom.xml").write_text("\n".join(lines), encoding="utf-8")
            entries, mode = selector.select_unit_test_matrix(
                ["shaft-engine/src/test/java/com/shaft/SampleTest.java"],
                event_name="pull_request",
                labels={"bug"},
                root=root,
            )
            self.assertEqual("scoped", mode)
            modules = _modules_from(entries)
            self.assertEqual({"shaft-engine", "shaft-mcp"}, modules)

    def test_root_pom_bom_push_ci_full_and_failure_keep_full_fanout(self) -> None:
        expected_count = len(selector.UNIT_TEST_MODULES) + selector.SHAFT_ENGINE_SHARDS
        cases = [
            (["pom.xml"], "pull_request", set(), False),
            (["shaft-bom/pom.xml"], "pull_request", set(), False),
            ([".github/actions/cache-maven-repo/action.yml"], "pull_request", set(), False),
            ([".github/workflows/pr-gate.yml"], "pull_request", set(), False),
            (["scripts/ci/build_retry.sh"], "pull_request", set(), False),
            (["scripts/ci/flaky_report.py"], "pull_request", set(), False),
            (["shaft-mcp/src/main/java/X.java"], "push", set(), False),
            (["shaft-mcp/src/main/java/X.java"], "pull_request", {"ci:full"}, False),
            (["shaft-mcp/src/main/java/X.java"], "pull_request", set(), True),
            (None, "pull_request", set(), False),
        ]
        for files, event_name, labels, force_full in cases:
            with self.subTest(files=files, event_name=event_name, labels=labels, force_full=force_full):
                entries, mode = selector.select_unit_test_matrix(
                    files,
                    event_name=event_name,
                    labels=labels,
                    force_full=force_full,
                    root=ROOT,
                )
                self.assertEqual("full", mode)
                self.assertEqual(expected_count, len(entries))

    def test_unrelated_files_yield_empty_matrix(self) -> None:
        entries, mode = selector.select_unit_test_matrix(
            ["README.md", "docs/guide.md"],
            event_name="pull_request",
            labels={"skip-release-notes"},
            root=ROOT,
        )
        self.assertEqual("empty", mode)
        self.assertEqual([], entries)

    def test_cli_main_outputs_and_fails_closed_when_files_missing(self) -> None:
        import contextlib
        import io

        expected_full = len(selector.UNIT_TEST_MODULES) + selector.SHAFT_ENGINE_SHARDS
        with tempfile.TemporaryDirectory() as tmp:
            files_file = Path(tmp) / "files.txt"
            files_file.write_text("shaft-visual/src/main/java/X.java\n", encoding="utf-8")
            buf = io.StringIO()
            with contextlib.redirect_stdout(buf):
                rc = selector.main([
                    "--event-name", "pull_request",
                    "--labels", '["bug"]',
                    "--files-file", str(files_file),
                    "--root", str(ROOT),
                ])
            self.assertEqual(0, rc)
            parsed = dict(line.split("=", 1) for line in buf.getvalue().splitlines())
            self.assertEqual("true", parsed["has_unit_tests"])
            self.assertEqual("scoped", parsed["unit_test_mode"])
            self.assertEqual([{"module": "shaft-visual"}], json.loads(parsed["unit_test_matrix"]))

            # Missing --files-file or --files-failed on pull_request must fail closed to full fan-out.
            for extra_args in (
                ["--event-name", "pull_request", "--root", str(ROOT)],
                ["--event-name", "pull_request", "--files-file", str(Path(tmp) / "missing.txt"), "--root", str(ROOT)],
                ["--event-name", "pull_request", "--files-file", str(files_file), "--files-failed", "--root", str(ROOT)],
                ["--event-name", "pull_request", "--files-file", str(files_file), "--force-full", "--root", str(ROOT)],
            ):
                with self.subTest(args=extra_args):
                    out = io.StringIO()
                    with contextlib.redirect_stdout(out):
                        self.assertEqual(0, selector.main(extra_args))
                    kv = dict(line.split("=", 1) for line in out.getvalue().splitlines())
                    self.assertEqual("full", kv["unit_test_mode"])
                    self.assertEqual(expected_full, len(json.loads(kv["unit_test_matrix"])))

    def test_unit_test_modules_stay_in_sync_with_pr_gate_filters(self) -> None:
        workflow = yaml.safe_load(PR_GATE.read_text(encoding="utf-8"))
        filter_step = next(
            step for step in workflow["jobs"]["changes"]["steps"] if step.get("id") == "filter"
        )
        filters = yaml.safe_load(filter_step["with"]["filters"])
        filter_modules = {
            pattern.split("/", 1)[0]
            for pattern in [*filters["javacore"], *filters["capture"]]
            if pattern.endswith("/**")
        }
        expected = set(selector.UNIT_TEST_MODULES) | {selector.SHAFT_ENGINE_MODULE}
        self.assertEqual(expected, filter_modules)

    def test_report_aggregate_java_imports_stay_within_declared_aggregate_targets(self) -> None:
        import re

        allowed_packages = ("com.shaft.reportaggregate.", "com.shaft.doctor.")
        for java_file in (ROOT / "report-aggregate" / "src").rglob("*.java"):
            for line in java_file.read_text(encoding="utf-8").splitlines():
                match = re.match(r"^\s*import\s+(?:static\s+)?(com\.shaft\.[A-Za-z0-9_.*]+);", line)
                if match:
                    imported = match.group(1)
                    self.assertTrue(
                        imported.startswith(allowed_packages),
                        f"{java_file} imports {imported}; update AGGREGATE_ONLY_DEPENDENTS in select_unit_test_matrix.py",
                    )

    def test_pr_gate_wires_dynamic_unit_test_matrix(self) -> None:
        workflow = yaml.safe_load(PR_GATE.read_text(encoding="utf-8"))
        changes = workflow["jobs"]["changes"]
        self.assertIn("unit_test_matrix", changes["outputs"])
        self.assertIn("has_unit_tests", changes["outputs"])
        self.assertIn("build_config", changes["outputs"])
        unit_tests = workflow["jobs"]["unit-tests"]
        self.assertIn("needs.changes.outputs.has_unit_tests == 'true'", unit_tests["if"])
        self.assertIn("needs.changes.outputs.build_config == 'true'", unit_tests["if"])
        self.assertEqual(
            "${{ fromJSON(needs.changes.outputs.unit_test_matrix) }}",
            unit_tests["strategy"]["matrix"]["include"],
        )
        filter_step = next(
            step for step in changes["steps"] if step.get("id") == "filter"
        )
        filters = yaml.safe_load(filter_step["with"]["filters"])
        self.assertEqual(["shaft-bom/**", ".mvn/**"], filters["build_config"])

        for bom_or_mvn in (["shaft-bom/pom.xml"], [".mvn/jvm.config"]):
            entries, mode = selector.select_unit_test_matrix(
                bom_or_mvn,
                event_name="pull_request",
                labels={"skip-release-notes"},
                root=ROOT,
            )
            self.assertEqual("full", mode)
            self.assertEqual(len(selector.full_matrix_include()), len(entries))


if __name__ == "__main__":
    unittest.main()
