#!/usr/bin/env python3
"""
Split one Surefire ``-Dtest`` selector into deterministic shards (#6188).

Shard 1 runs every package glob (``com/shaft/test/unittests/*``); the named
classes are dealt round-robin across the remaining shards. Exclusions
(``!Class``) are applied to every shard. The union of all shards is exactly
the input selector, so sharding never adds or drops a test class. Measured on
run 36059197717: the package glob took ~260 s and the named classes ~218 s of
the 484 s single-leg test step.
"""

from __future__ import annotations

import argparse
from collections import Counter
import json
from pathlib import Path
import re
import sys

try:
    from scripts.ci.unit_test_discovery import iter_shardable_unit_test_sources
except ImportError:  # pragma: no cover - direct script invocation (python3 scripts/ci/shard_test_selector.py)
    from unit_test_discovery import iter_shardable_unit_test_sources

PREFIX = "-Dtest="
DEFAULT_TIMING_WEIGHT = 5.0
DEFAULT_GLOB_WEIGHT = 120.0


def entries(selector: str) -> list[str]:
    body = selector.strip()
    if body.startswith(PREFIX):
        body = body[len(PREFIX):]
    seen: set[str] = set()
    unique: list[str] = []
    for raw in body.split(","):
        item = raw.strip()
        if item and item not in seen:
            seen.add(item)
            unique.append(item)
    return unique


def is_glob(entry: str) -> bool:
    return "*" in entry or "/" in entry


def _surefire_glob_regex(pattern: str) -> re.Pattern[str]:
    """Translate a Surefire/Ant path glob into a regex where `*` never crosses `/` (#8949)."""
    normalized = pattern.replace("\\", "/").removesuffix(".java").removesuffix(".class")
    parts: list[str] = ["^"]
    idx = 0
    while idx < len(normalized):
        if normalized[idx:idx + 3] == "**/" and (idx == 0 or normalized[idx - 1] == "/"):
            parts.append("(?:.+/)?")
            idx += 3
        elif normalized[idx:idx + 2] == "**":
            parts.append(".*")
            idx += 2
        elif normalized[idx] == "*":
            parts.append("[^/]*")
            idx += 1
        elif normalized[idx] == "?":
            parts.append("[^/]")
            idx += 1
        else:
            parts.append(re.escape(normalized[idx]))
            idx += 1
    parts.append("$")
    return re.compile("".join(parts))


def _selector_matches_relative(
    relative: str,
    stem: str,
    glob_patterns: list[re.Pattern[str]],
    named_simple: set[str],
    named_fqn: set[str],
) -> bool:
    if stem in named_simple:
        return True
    no_ext = relative.removesuffix(".java")
    if no_ext.replace("/", ".") in named_fqn:
        return True
    return any(pattern.fullmatch(no_ext) is not None for pattern in glob_patterns)


def load_scope_file(path: Path) -> list[str]:
    """Load non-empty, non-comment entries from a unit-test scope manifest, deduplicated in order (#8971)."""
    seen: set[str] = set()
    items: list[str] = []
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.split("#", 1)[0].strip()
        if line and line not in seen:
            seen.add(line)
            items.append(line)
    return items


def resolve_unit_test_selector(scope_file: Path, test_root: Path) -> str:
    """Resolve manifest entries plus auto-discovered shardable unit tests into ``-Dtest=...`` (#8971)."""
    manifest = load_scope_file(scope_file)
    positives = [entry for entry in manifest if not entry.startswith("!")]
    exclusions = [entry for entry in manifest if entry.startswith("!")]
    glob_patterns = [_surefire_glob_regex(entry) for entry in positives if is_glob(entry)]
    named_simple = {entry for entry in positives if not is_glob(entry) and "." not in entry}
    named_fqn = {entry for entry in positives if not is_glob(entry) and "." in entry}

    discovered = list(iter_shardable_unit_test_sources(test_root))
    stem_counts = Counter(path.stem for path in discovered)
    seen = set(positives)
    for path in discovered:
        relative = path.relative_to(test_root).as_posix()
        if _selector_matches_relative(relative, path.stem, glob_patterns, named_simple, named_fqn):
            continue
        fqn = relative.removesuffix(".java").replace("/", ".")
        candidate = fqn if stem_counts[path.stem] > 1 else path.stem
        if candidate not in seen:
            seen.add(candidate)
            positives.append(candidate)
    return PREFIX + ", ".join(positives + exclusions)


LOCAL_E2E_RETAINED_CLASSES: frozenset[str] = frozenset({"LazyLoadingFixtureLiveTest"})


def _glob_to_e2e_regex(entry: str) -> str:
    """Convert a Surefire path glob (e.g. ``com/shaft/test/unittests/*``) to an E2E exclusion regex."""
    cleaned = entry.replace("\\", "/").removesuffix(".java").removesuffix(".class")
    while cleaned.endswith(("/**", "/*", "/")):
        if cleaned.endswith("/**"):
            cleaned = cleaned[:-3]
        elif cleaned.endswith("/*"):
            cleaned = cleaned[:-2]
        else:
            cleaned = cleaned[:-1]
    cleaned = cleaned.replace("*", ".*").replace("/", ".")
    return f"!%regex[.*{cleaned}.*]"


def e2e_unit_exclusions(selector: str, base_scope: str = "") -> list[str]:
    """Convert positive ``-Dtest`` selector entries into deduplicated Surefire E2E regex exclusions (#8971)."""
    seen = set(entries(base_scope))
    result: list[str] = []
    for entry in entries(selector):
        if entry.startswith("!"):
            continue
        if is_glob(entry):
            token = _glob_to_e2e_regex(entry)
        else:
            name = entry.rsplit(".", 1)[-1]
            if name in LOCAL_E2E_RETAINED_CLASSES:
                continue
            token = f"!%regex[.*{name}.*]"
        if token not in seen:
            seen.add(token)
            result.append(token)
    return result


def append_e2e_unit_exclusions(base_scope: str, scope_file: Path, test_root: Path) -> str:
    """Append dynamically derived unit-test exclusions onto an E2E base scope string (#8971)."""
    selector = resolve_unit_test_selector(scope_file, test_root)
    extras = e2e_unit_exclusions(selector, base_scope)
    parts = [part for part in (base_scope.strip().rstrip(",").strip(), ", ".join(extras)) if part]
    return ", ".join(parts)


def unselected_unit_test_classes(selector: str, test_root: Path) -> list[str]:
    """Return shardable unit-test classes under ``test_root`` omitted from ``selector`` (#8949).

    Uses case-sensitive discovery from ``unit_test_discovery.iter_shardable_unit_test_sources``
    and Surefire 3.7.0 path-glob semantics (single ``*`` never crosses ``/``) so every
    ``*UnitTest.java`` and non-allowlisted ``*Test.java`` must be matched by either a
    positive glob (such as ``com/shaft/test/unittests/*``) or an explicit positive class name.
    """
    positives = [entry for entry in entries(selector) if not entry.startswith("!")]
    glob_patterns = [_surefire_glob_regex(entry) for entry in positives if is_glob(entry)]
    named_simple = {entry for entry in positives if not is_glob(entry) and "." not in entry}
    named_fqn = {entry for entry in positives if not is_glob(entry) and "." in entry}
    missing: list[str] = []
    for path in iter_shardable_unit_test_sources(test_root):
        relative = path.relative_to(test_root).as_posix()
        if not _selector_matches_relative(relative, path.stem, glob_patterns, named_simple, named_fqn):
            missing.append(relative)
    return missing


def load_timings(path: Path) -> dict[str, float]:
    raw = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(raw, dict):
        raise ValueError(f"Expected JSON object in shard timings file {path}")
    timings: dict[str, float] = {}
    for key, value in raw.items():
        if isinstance(value, (int, float)) and not isinstance(value, bool):
            timings[str(key)] = max(0.0, float(value))
    return timings


def timing_weight(
    name: str,
    timings: dict[str, float],
    default_weight: float = DEFAULT_TIMING_WEIGHT,
) -> float:
    if name in timings:
        return timings[name]
    simple = name.rsplit(".", 1)[-1]
    return timings.get(simple, default_weight)


def shard_entries(
    selector: str,
    index: int,
    total: int,
    timings: dict[str, float] | None = None,
    default_weight: float = DEFAULT_TIMING_WEIGHT,
) -> list[str]:
    if total < 1 or not 1 <= index <= total:
        raise ValueError(f"shard {index} of {total} is out of range")
    items = entries(selector)
    exclusions = [entry for entry in items if entry.startswith("!")]
    positives = [entry for entry in items if not entry.startswith("!")]
    if total == 1:
        return positives + exclusions
    globs = [entry for entry in positives if is_glob(entry)]
    names = [entry for entry in positives if not is_glob(entry)]
    if timings is None:
        if index == 1:
            chosen = globs
        else:
            chosen = [name for offset, name in enumerate(names) if offset % (total - 1) == index - 2]
        return chosen + exclusions

    bins: list[list[str]] = [[] for _ in range(total)]
    loads: list[float] = [0.0 for _ in range(total)]
    if globs:
        bins[0].extend(globs)
        loads[0] += sum(timings.get(g, timings.get("__glob__", DEFAULT_GLOB_WEIGHT)) for g in globs)
    ranked = sorted(names, key=lambda n: (-timing_weight(n, timings, default_weight), n))
    for name in ranked:
        lightest = min(range(total), key=lambda s: (loads[s], len(bins[s]), s))
        bins[lightest].append(name)
        loads[lightest] += timing_weight(name, timings, default_weight)
    return bins[index - 1] + exclusions


def _resolve_cli_selector(args: argparse.Namespace) -> str | None:
    if args.scope_file is not None and args.selector is not None:
        print("::error::Pass either --scope-file or --selector, not both.", file=sys.stderr)
        return None
    if args.scope_file is not None:
        if args.test_root is None or not args.test_root.is_dir():
            print(
                f"::error::--test-root directory is required and must exist with --scope-file: {args.test_root}",
                file=sys.stderr,
            )
            return None
        if not args.scope_file.is_file():
            print(f"::error::--scope-file does not exist: {args.scope_file}", file=sys.stderr)
            return None
        return resolve_unit_test_selector(args.scope_file, args.test_root)
    if args.selector is not None:
        return args.selector
    print("::error::Either --selector or --scope-file with --test-root is required.", file=sys.stderr)
    return None


def _verify_test_root(selector: str, verify_root: Path) -> bool:
    if not verify_root.is_dir():
        print(
            f"::error::--verify-test-root directory does not exist: {verify_root}",
            file=sys.stderr,
        )
        return False
    missing = unselected_unit_test_classes(selector, verify_root)
    if missing:
        listed = ", ".join(missing)
        print(
            f"::error::Unregistered unit test classes omitted from -Dtest selector ({len(missing)}): {listed}. "
            "Add non-convention classes to scripts/ci/unit-test-scope.txt or check unit_test_discovery.py.",
            file=sys.stderr,
        )
        return False
    return True


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--index", type=int, default=None)
    parser.add_argument("--total", type=int, default=None)
    parser.add_argument("--selector", default=None)
    parser.add_argument("--scope-file", type=Path, default=None)
    parser.add_argument("--test-root", type=Path, default=None)
    parser.add_argument("--timings", type=Path, default=None)
    parser.add_argument(
        "--e2e-exclusions",
        action="store_true",
        help="Emit comma-separated !%%regex[.*Name.*] exclusions for E2E workflows (appended to --base-scope).",
    )
    parser.add_argument("--base-scope", default="")
    parser.add_argument(
        "--verify-test-root",
        type=Path,
        default=None,
        help="Fail closed if any shardable *UnitTest.java/*Test.java under this root is omitted from the selector.",
    )
    args = parser.parse_args(argv)
    selector = _resolve_cli_selector(args)
    if selector is None:
        return 1
    if args.e2e_exclusions:
        extras = e2e_unit_exclusions(selector, args.base_scope)
        parts = [part for part in (args.base_scope.strip().rstrip(",").strip(), ", ".join(extras)) if part]
        print(", ".join(parts))
        return 0
    if args.index is None or args.total is None:
        print("::error::--index and --total are required outside --e2e-exclusions mode.", file=sys.stderr)
        return 1
    if args.verify_test_root is not None and not _verify_test_root(selector, args.verify_test_root):
        return 1
    timings = load_timings(args.timings) if args.timings is not None else None
    print(",".join(shard_entries(selector, args.index, args.total, timings=timings)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
