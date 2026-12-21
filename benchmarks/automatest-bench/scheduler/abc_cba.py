"""Counterbalanced ABC-CBA trial scheduler for AutomatestBench."""

from __future__ import annotations

import random
from typing import Iterable


CONTENDERS = ("SHAFT", "Playwright MCP", "Browser-Use", "raw VLM")


def schedule(seed: int, rounds: int = 2) -> list[list[str]]:
    rng = random.Random(seed)
    base = list(CONTENDERS)
    rng.shuffle(base)
    rows: list[list[str]] = []
    for index in range(max(1, rounds)):
        order = base[index % len(base) :] + base[: index % len(base)]
        rows.append(order)
        rows.append(list(reversed(order)))
    return rows


def balanced(rows: Iterable[list[str]]) -> bool:
    positions = {name: [0] * len(CONTENDERS) for name in CONTENDERS}
    for row in rows:
        for index, name in enumerate(row):
            positions[name][index] += 1
    return all(len(set(counts)) == 1 for counts in positions.values())
