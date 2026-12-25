"""Ensure benchmarks/automatest-bench is importable during unittest discovery from any cwd."""

from __future__ import annotations

import sys
from pathlib import Path


_BENCH_ROOT = str(Path(__file__).resolve().parents[1])
if _BENCH_ROOT not in sys.path:
    sys.path.insert(0, _BENCH_ROOT)
