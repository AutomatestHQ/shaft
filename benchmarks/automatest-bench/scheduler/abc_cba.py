"""Counterbalanced ABC-CBA RMIT trial scheduler for AutomatestBench."""

from __future__ import annotations

import random
from dataclasses import dataclass
from typing import Any, Iterable, Sequence


CONTENDERS = ("SHAFT", "Playwright MCP", "Browser-Use", "raw VLM")


@dataclass(frozen=True)
class TrialPlan:
    protocol: str
    seed: int
    rounds: int
    cooldown_ms: int
    rows: tuple[tuple[str, ...], ...]
    is_balanced: bool

    def to_schema_dict(self) -> dict[str, Any]:
        return {
            "protocol": self.protocol,
            "seed": self.seed,
            "rounds": self.rounds,
            "balanced": self.is_balanced,
            "cooldown_ms": self.cooldown_ms,
        }


def schedule(
    seed: int,
    rounds: int = 2,
    contenders: Sequence[str] = CONTENDERS,
) -> list[list[str]]:
    if not contenders:
        raise ValueError("contenders must not be empty")
    rng = random.Random(seed)
    base = list(contenders)
    rng.shuffle(base)
    rows: list[list[str]] = []
    for index in range(max(1, rounds)):
        order = base[index % len(base) :] + base[: index % len(base)]
        rows.append(order)
        rows.append(list(reversed(order)))
    return rows


def balanced(rows: Iterable[list[str]], contenders: Sequence[str] = CONTENDERS) -> bool:
    row_list = list(rows)
    if not row_list:
        return False
    positions = {name: [0] * len(contenders) for name in contenders}
    for row in row_list:
        if len(row) != len(contenders):
            return False
        for index, name in enumerate(row):
            if name not in positions:
                return False
            positions[name][index] += 1
    return all(len(set(counts)) == 1 and counts[0] > 0 for counts in positions.values())


def build_plan(
    seed: int,
    rounds: int = 4,
    *,
    cooldown_ms: int = 250,
    contenders: Sequence[str] = CONTENDERS,
) -> TrialPlan:
    if cooldown_ms < 0:
        raise ValueError("cooldown_ms must be >= 0")
    rows = schedule(seed=seed, rounds=rounds, contenders=contenders)
    return TrialPlan(
        protocol="ABC-CBA",
        seed=seed,
        rounds=max(1, rounds),
        cooldown_ms=cooldown_ms,
        rows=tuple(tuple(row) for row in rows),
        is_balanced=balanced(rows, contenders=contenders),
    )
