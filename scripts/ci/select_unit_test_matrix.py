#!/usr/bin/env python3
"""Select the PR Gate unit-test matrix via Maven reverse dependencies (#8748).

Leaf-module PRs (for example `shaft-mcp/**`) only test changed modules plus
their transitive reverse dependents instead of fanning out all 17 module legs
and 5 `shaft-engine` shards. Core/BOM/root-POM changes, `push` to `main`,
`.github/actions/**`, `ci:full` PRs, and fallback error paths keep full fan-out.
"""

from __future__ import annotations

import argparse
import json
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Iterable

ROOT = Path(__file__).resolve().parents[2]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}

# Heaviest modules first after shaft-engine shards so LPT scheduling avoids
# starving slow legs behind 2-minute modules when runner concurrency saturates (#8748).
UNIT_TEST_MODULES: tuple[str, ...] = (
    "shaft-dashboard",
    "shaft-mcp",
    "shaft-dashboard-maven-plugin",
    "shaft-capture",
    "report-aggregate",
    "shaft-infrastructure",
    "shaft-pilot-core",
    "shaft-doctor",
    "shaft-ai",
    "shaft-heal",
    "shaft-capture-proxy",
    "shaft-browserstack",
    "shaft-video",
    "shaft-visual",
    "shaft-ui-match",
    "shaft-sikulix",
    "shaft-ocr",
)
SHAFT_ENGINE_MODULE = "shaft-engine"
SHAFT_ENGINE_SHARDS = 5

# `report-aggregate` declares all modules in pom.xml solely for aggregate JaCoCo
# reporting; its only Java import is `com.shaft.doctor.shard.*`. Propagating
# every leaf module into `report-aggregate` would force `mvn -pl report-aggregate
# -am install` to recompile the entire reactor on every leaf PR.
AGGREGATE_ONLY_DEPENDENTS: dict[str, frozenset[str]] = {
    "report-aggregate": frozenset({"shaft-doctor"}),
}

FULL_FANOUT_EXACT_FILES: frozenset[str] = frozenset(
    {
        "pom.xml",
        ".github/shard-timings.json",
        ".github/workflows/pr-gate.yml",
        "scripts/ci/build_retry.sh",
        "scripts/ci/flaky_report.py",
        "scripts/ci/shard_test_selector.py",
        "scripts/ci/unit-test-scope.txt",
        "scripts/ci/unit_test_discovery.py",
        "scripts/ci/select_unit_test_matrix.py",
        "scripts/ci/mvn_offline_probe.sh",
    }
)
FULL_FANOUT_PREFIXES: tuple[str, ...] = (
    "shaft-bom/",
    ".mvn/",
    ".github/actions/",
)


def parse_reactor_modules(root: Path = ROOT) -> list[str]:
    """Return reactor module directory names declared in root `pom.xml`."""
    pom_root = ET.parse(root / "pom.xml").getroot()  # nosec B314 - trusted repository pom.xml.
    modules: list[str] = []
    for elem in pom_root.findall("m:modules/m:module", NS):
        if elem.text and elem.text.strip():
            modules.append(elem.text.strip())
    return modules


def build_reverse_dependencies(root: Path = ROOT) -> dict[str, set[str]]:
    """Build `module -> set(direct reverse dependents)` from reactor POMs."""
    reverse, _ = build_dependency_graphs(root)
    return reverse


def build_dependency_graphs(root: Path = ROOT) -> tuple[dict[str, set[str]], dict[str, set[str]]]:
    """Build `(main_reverse_deps, test_jar_reverse_deps)` from reactor POMs."""
    modules = parse_reactor_modules(root)
    artifact_to_module: dict[str, str] = {}
    direct_deps: dict[str, set[str]] = {}
    direct_test_jar_deps: dict[str, set[str]] = {}

    for module in modules:
        pom_path = root / module / "pom.xml"
        if not pom_path.is_file():
            continue
        pom_root = ET.parse(pom_path).getroot()  # nosec B314 - trusted repository pom.xml.
        artifact_id = (pom_root.findtext("m:artifactId", namespaces=NS) or "").strip()
        if artifact_id:
            artifact_to_module[artifact_id] = module
        deps: set[str] = set()
        test_jar_deps: set[str] = set()
        for dep in pom_root.findall(".//m:dependencies/m:dependency", NS):
            group = (dep.findtext("m:groupId", namespaces=NS) or "").strip()
            aid = (dep.findtext("m:artifactId", namespaces=NS) or "").strip()
            dep_type = (dep.findtext("m:type", namespaces=NS) or "").strip()
            classifier = (dep.findtext("m:classifier", namespaces=NS) or "").strip()
            if group in ("io.github.shafthq", "${project.groupId}") and aid:
                deps.add(aid)
                if dep_type == "test-jar" or classifier == "tests":
                    test_jar_deps.add(aid)
        direct_deps[module] = deps
        direct_test_jar_deps[module] = test_jar_deps

    reverse: dict[str, set[str]] = {m: set() for m in modules}
    test_jar_reverse: dict[str, set[str]] = {m: set() for m in modules}
    for module, dep_aids in direct_deps.items():
        allowed_targets = AGGREGATE_ONLY_DEPENDENTS.get(module)
        for aid in dep_aids:
            target = artifact_to_module.get(aid)
            if not target or target == module:
                continue
            if allowed_targets is not None and target not in allowed_targets:
                continue
            reverse.setdefault(target, set()).add(module)
    for module, dep_aids in direct_test_jar_deps.items():
        for aid in dep_aids:
            target = artifact_to_module.get(aid)
            if target and target != module:
                test_jar_reverse.setdefault(target, set()).add(module)
    return reverse, test_jar_reverse


def transitive_dependents(
    changed_modules: Iterable[str],
    reverse_deps: dict[str, set[str]],
) -> set[str]:
    """Return `changed_modules` plus all transitive reverse dependents."""
    selected: set[str] = set()
    stack: list[str] = []
    for mod in changed_modules:
        if mod in reverse_deps and mod not in selected:
            selected.add(mod)
            stack.append(mod)
    while stack:
        current = stack.pop()
        for dependent in reverse_deps.get(current, ()):
            if dependent not in selected:
                selected.add(dependent)
                stack.append(dependent)
    return selected


def requires_full_fanout(
    changed_files: Iterable[str],
    *,
    event_name: str,
    labels: set[str],
    force_full: bool = False,
) -> bool:
    """Return True when the full 22-leg unit-test matrix must run."""
    if force_full or event_name == "push" or "ci:full" in labels:
        return True
    for raw_path in changed_files:
        path = raw_path.strip().replace("\\", "/")
        while path.startswith("./"):
            path = path[2:]
        if not path:
            continue
        if path in FULL_FANOUT_EXACT_FILES or path.startswith(FULL_FANOUT_PREFIXES):
            return True
    return False


def build_matrix_include(selected_modules: set[str]) -> list[dict[str, object]]:
    """Build deterministic GitHub Actions `strategy.matrix.include` entries.

    Schedules the 5 critical-path `shaft-engine` shards first (LPT order) so
    they acquire runners immediately instead of queuing behind short leaf
    modules (#8748).
    """
    entries: list[dict[str, object]] = []
    if SHAFT_ENGINE_MODULE in selected_modules:
        for shard in range(1, SHAFT_ENGINE_SHARDS + 1):
            entries.append(
                {
                    "module": SHAFT_ENGINE_MODULE,
                    "shard": shard,
                    "leg": f"shaft-engine-shard-{shard}",
                }
            )
    entries.extend({"module": mod} for mod in UNIT_TEST_MODULES if mod in selected_modules)
    return entries


def full_matrix_include() -> list[dict[str, object]]:
    """Return the complete 22-leg matrix (17 modules + 5 shaft-engine shards)."""
    return build_matrix_include(set(UNIT_TEST_MODULES) | {SHAFT_ENGINE_MODULE})


def select_unit_test_matrix(
    changed_files: list[str] | None,
    *,
    event_name: str,
    labels: set[str],
    force_full: bool = False,
    root: Path = ROOT,
) -> tuple[list[dict[str, object]], str]:
    """Select matrix entries and mode (`full`, `scoped`, `empty`).

    Passing `changed_files=None` signals a file-discovery failure and fails
    closed to the full matrix so tests are never silently skipped.
    """
    if changed_files is None:
        return full_matrix_include(), "full"
    if requires_full_fanout(
        changed_files,
        event_name=event_name,
        labels=labels,
        force_full=force_full,
    ):
        return full_matrix_include(), "full"

    reverse_deps, test_jar_reverse_deps = build_dependency_graphs(root)
    main_changed_modules: set[str] = set()
    test_only_changed_modules: set[str] = set()
    for raw_path in changed_files:
        path = raw_path.strip().replace("\\", "/")
        while path.startswith("./"):
            path = path[2:]
        if not path or "/" not in path:
            continue
        top, rest = path.split("/", 1)
        if top not in reverse_deps:
            continue
        if rest.startswith("src/test/"):
            test_only_changed_modules.add(top)
        else:
            main_changed_modules.add(top)

    affected = transitive_dependents(main_changed_modules, reverse_deps)
    # Test-only edits (`<module>/src/test/**`) are not packaged into main JARs;
    # run the module itself plus transitive `<type>test-jar</type>` / `<classifier>tests</classifier>`
    # consumers and their downstream dependents (#8856).
    combined_reverse = {
        mod: set(reverse_deps.get(mod, ())) | set(test_jar_reverse_deps.get(mod, ()))
        for mod in set(reverse_deps) | set(test_jar_reverse_deps)
    }
    for mod in test_only_changed_modules:
        affected.add(mod)
        affected.update(transitive_dependents(test_jar_reverse_deps.get(mod, ()), combined_reverse))
    unit_targets = set(UNIT_TEST_MODULES) | {SHAFT_ENGINE_MODULE}
    selected = affected & unit_targets
    if not selected:
        return [], "empty"
    if selected == unit_targets:
        return full_matrix_include(), "full"
    return build_matrix_include(selected), "scoped"


def parse_labels(raw: str) -> set[str]:
    """Parse a JSON array or comma-separated label string safely."""
    text = raw.strip()
    if not text or text == "null":
        return set()
    try:
        parsed = json.loads(text)
    except json.JSONDecodeError:
        return {item.strip() for item in text.split(",") if item.strip()}
    if isinstance(parsed, list):
        return {item.strip() for item in parsed if isinstance(item, str) and item.strip()}
    return set()


def format_outputs(entries: list[dict[str, object]], mode: str) -> str:
    """Format key=value lines for `$GITHUB_OUTPUT`."""
    payload = json.dumps(entries, separators=(",", ":"))
    has_tests = "true" if entries else "false"
    return (
        f"unit_test_matrix={payload}\n"
        f"has_unit_tests={has_tests}\n"
        f"unit_test_mode={mode}\n"
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--event-name", required=True)
    parser.add_argument("--labels", default="[]")
    parser.add_argument("--force-full", action="store_true")
    parser.add_argument("--files-file", type=Path)
    parser.add_argument("--files-failed", action="store_true")
    parser.add_argument("--root", type=Path, default=ROOT)
    args = parser.parse_args(argv)

    changed_files: list[str] | None
    if args.files_failed:
        changed_files = None
    elif args.files_file is not None and args.files_file.is_file():
        try:
            changed_files = args.files_file.read_text(encoding="utf-8").splitlines()
        except OSError:
            changed_files = None
    elif args.event_name == "push":
        changed_files = []
    else:
        changed_files = None

    entries, mode = select_unit_test_matrix(
        changed_files,
        event_name=args.event_name,
        labels=parse_labels(args.labels),
        force_full=args.force_full,
        root=args.root.resolve(),
    )
    sys.stdout.write(format_outputs(entries, mode))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
