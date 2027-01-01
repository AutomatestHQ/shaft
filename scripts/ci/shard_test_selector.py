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


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--index", type=int, required=True)
    parser.add_argument("--total", type=int, required=True)
    parser.add_argument("--selector", required=True)
    parser.add_argument("--timings", type=Path, default=None)
    parser.add_argument(
        "--verify-test-root",
        type=Path,
        default=None,
        help="Fail closed if any shardable *UnitTest.java/*Test.java under this root is omitted from --selector.",
    )
    args = parser.parse_args(argv)
    if args.verify_test_root is not None:
        if not args.verify_test_root.is_dir():
            print(
                f"::error::--verify-test-root directory does not exist: {args.verify_test_root}",
                file=sys.stderr,
            )
            return 1
        missing = unselected_unit_test_classes(args.selector, args.verify_test_root)
        if missing:
            listed = ", ".join(missing)
            print(
                f"::error::Unregistered unit test classes omitted from -Dtest selector ({len(missing)}): {listed}. "
                "Add each class name to the -Dtest selector of 'Run shaft-engine unit tests' in "
                ".github/workflows/pr-gate.yml (and matching !%regex[.*Name.*] exclusions in "
                "e2eTests.yml and e2eLocalTests.yml).",
                file=sys.stderr,
            )
            return 1
    timings = load_timings(args.timings) if args.timings is not None else None
    print(",".join(shard_entries(args.selector, args.index, args.total, timings=timings)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
