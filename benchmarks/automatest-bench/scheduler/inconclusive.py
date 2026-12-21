"""Fail closed when confidence intervals overlap."""

from __future__ import annotations


def verdict(left: list[float], right: list[float]) -> str:
    if not left or not right:
        return "INCONCLUSIVE"
    left_mean = sum(left) / len(left)
    right_mean = sum(right) / len(right)
    left_span = max(left) - min(left)
    right_span = max(right) - min(right)
    if abs(left_mean - right_mean) <= (left_span + right_span) / 2:
        return "INCONCLUSIVE"
    return "CONCLUSIVE"
