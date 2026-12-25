"""Confidence-interval (`mean ± margin (n=N)`) and inconclusive-noise blocker."""

from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Any, Sequence


# Two-tailed 95% Student-t critical values by degrees of freedom (df = n - 1).
_T_CRIT_95 = {
    1: 12.706,
    2: 4.303,
    3: 3.182,
    4: 2.776,
    5: 2.571,
    6: 2.447,
    7: 2.365,
    8: 2.306,
    9: 2.262,
    10: 2.228,
    11: 2.201,
    12: 2.179,
    13: 2.160,
    14: 2.145,
    15: 2.131,
    16: 2.120,
    17: 2.110,
    18: 2.101,
    19: 2.093,
    20: 2.086,
    21: 2.080,
    22: 2.074,
    23: 2.069,
    24: 2.064,
    25: 2.060,
    26: 2.056,
    27: 2.052,
    28: 2.048,
    29: 2.045,
    30: 2.042,
}


@dataclass(frozen=True)
class ConfidenceInterval:
    mean: float
    margin: float
    n: int
    lower: float
    upper: float
    stdev: float
    formatted: str

    def to_schema_dict(self, *, clamp_unit: bool = False) -> dict[str, Any]:
        mean_val = round(self.mean, 4)
        margin_val = round(self.margin, 4)
        if clamp_unit:
            mean_val = min(1.0, max(0.0, mean_val))
            margin_val = min(1.0, max(0.0, margin_val))
        return {
            "mean": mean_val,
            "margin": margin_val,
            "n": self.n,
            "formatted": f"{mean_val:.3f} ± {margin_val:.3f} (n={self.n})",
        }


def _t_critical_95(df: int) -> float:
    if df <= 0:
        return 0.0
    if df in _T_CRIT_95:
        return _T_CRIT_95[df]
    return 1.96


def _to_finite_floats(values: Sequence[float]) -> list[float]:
    floats: list[float] = []
    for raw in values:
        if isinstance(raw, bool):
            raise ValueError(f"Boolean value is not numeric: {raw!r}")
        val = float(raw)
        if not math.isfinite(val):
            raise ValueError(f"Non-finite numeric value: {raw!r}")
        floats.append(val)
    return floats


def confidence_interval(values: Sequence[float], *, precision: int = 3) -> ConfidenceInterval:
    """Calculate two-sided 95% CI formatted as `mean ± margin (n=N)`."""
    n = len(values)
    if n == 0:
        raise ValueError("values must not be empty")
    floats = _to_finite_floats(values)
    mean = sum(floats) / n
    if n == 1:
        stdev = 0.0
        margin = 0.0
    else:
        variance = sum((x - mean) ** 2 for x in floats) / (n - 1)
        stdev = math.sqrt(variance)
        margin = _t_critical_95(n - 1) * (stdev / math.sqrt(n))
    formatted = f"{mean:.{precision}f} ± {margin:.{precision}f} (n={n})"
    return ConfidenceInterval(
        mean=mean,
        margin=margin,
        n=n,
        lower=mean - margin,
        upper=mean + margin,
        stdev=stdev,
        formatted=formatted,
    )


def verdict(left: list[float], right: list[float]) -> str:
    """Backwards-compatible fail-closed span-overlap verdict."""
    if not left or not right:
        return "INCONCLUSIVE"
    try:
        left_vals = _to_finite_floats(left)
        right_vals = _to_finite_floats(right)
    except (TypeError, ValueError):
        return "INCONCLUSIVE"
    left_mean = sum(left_vals) / len(left_vals)
    right_mean = sum(right_vals) / len(right_vals)
    left_span = max(left_vals) - min(left_vals)
    right_span = max(right_vals) - min(right_vals)
    if abs(left_mean - right_mean) <= (left_span + right_span) / 2:
        return "INCONCLUSIVE"
    return "CONCLUSIVE"


def _coefficient_of_variation(ci: ConfidenceInterval) -> float:
    if ci.stdev == 0.0:
        return 0.0
    if ci.mean == 0.0:
        return float("inf")
    return ci.stdev / abs(ci.mean)


def compare_distributions(
    left: Sequence[float],
    right: Sequence[float],
    *,
    min_samples: int = 3,
    max_cv: float = 0.35,
) -> dict[str, Any]:
    """Fail-closed CI & variance comparison emitting INCONCLUSIVE when noisy, non-finite, or overlapping."""
    if len(left) < min_samples or len(right) < min_samples:
        return {
            "status": "INCONCLUSIVE",
            "reason": f"insufficient samples (need >= {min_samples} per arm)",
        }

    try:
        left_ci = confidence_interval(left)
        right_ci = confidence_interval(right)
    except (TypeError, ValueError) as exc:
        return {
            "status": "INCONCLUSIVE",
            "reason": f"invalid numeric samples: {exc}",
        }

    left_cv = _coefficient_of_variation(left_ci)
    right_cv = _coefficient_of_variation(right_ci)
    if left_cv > max_cv or right_cv > max_cv:
        return {
            "status": "INCONCLUSIVE",
            "reason": f"excessive variance (cv left={left_cv:.3f}, right={right_cv:.3f}, max={max_cv})",
            "left": left_ci.formatted,
            "right": right_ci.formatted,
        }

    overlaps = not (left_ci.upper < right_ci.lower or right_ci.upper < left_ci.lower)
    if overlaps:
        return {
            "status": "INCONCLUSIVE",
            "reason": "95% confidence intervals overlap",
            "left": left_ci.formatted,
            "right": right_ci.formatted,
        }

    winner = "left" if left_ci.mean > right_ci.mean else "right"
    return {
        "status": "CONCLUSIVE",
        "winner": winner,
        "left": left_ci.formatted,
        "right": right_ci.formatted,
    }
