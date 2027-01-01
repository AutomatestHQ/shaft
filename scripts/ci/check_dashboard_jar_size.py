#!/usr/bin/env python3
"""Enforce the standalone shaft-dashboard JAR size budget gate (#8874, D18-A)."""

from __future__ import annotations

import argparse
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_MAX_BYTES = 10 * 1024 * 1024  # 10 MiB hard CI ceiling (D18-A)
TARGET_SLIM_BYTES = 5 * 1024 * 1024   # 5 MiB slim core target (#8874)


def find_standalone_jar(target_dir: Path) -> Path:
    """Locate the single shaded shaft-dashboard-*-standalone.jar under target_dir."""
    jars = sorted(
        p for p in target_dir.glob("shaft-dashboard-*-standalone.jar")
        if p.is_file() and not p.name.startswith("original-")
    )
    if len(jars) != 1:
        raise FileNotFoundError(
            f"Expected exactly 1 shaft-dashboard-*-standalone.jar in {target_dir}, found {len(jars)}: {jars}"
        )
    return jars[0]


def check_jar_size(
    jar_path: Path,
    *,
    max_bytes: int = DEFAULT_MAX_BYTES,
    target_bytes: int = TARGET_SLIM_BYTES,
) -> tuple[bool, str]:
    """Return (passed, human_summary) for jar_path against max_bytes."""
    if not jar_path.is_file():
        return False, f"Standalone JAR not found: {jar_path}"
    size = jar_path.stat().st_size
    mib = size / (1024 * 1024)
    max_mib = max_bytes / (1024 * 1024)
    target_mib = target_bytes / (1024 * 1024)
    if size > max_bytes:
        return (
            False,
            f"FAIL: {jar_path.name} is {size:,} bytes ({mib:.2f} MiB), exceeding "
            f"the {max_mib:.1f} MiB CI budget gate ({max_bytes:,} bytes).",
        )
    note = "" if size <= target_bytes else f" (above {target_mib:.1f} MiB slim target)"
    return (
        True,
        f"OK: {jar_path.name} is {size:,} bytes ({mib:.2f} MiB) <= {max_mib:.1f} MiB budget{note}.",
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, default=None, help="Explicit standalone JAR path")
    parser.add_argument(
        "--target-dir",
        type=Path,
        default=ROOT / "shaft-dashboard/target",
        help="Directory containing shaft-dashboard-*-standalone.jar",
    )
    parser.add_argument("--max-bytes", type=int, default=DEFAULT_MAX_BYTES)
    parser.add_argument("--target-bytes", type=int, default=TARGET_SLIM_BYTES)
    args = parser.parse_args(argv)

    try:
        jar_path = args.jar if args.jar is not None else find_standalone_jar(args.target_dir)
    except FileNotFoundError as exc:
        print(f"::error::{exc}", file=sys.stderr)
        return 1

    ok, message = check_jar_size(jar_path, max_bytes=args.max_bytes, target_bytes=args.target_bytes)
    if ok:
        print(message)
        return 0
    print(f"::error::{message}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
