"""Loader and contract validator for the 30-scenario AutomatestBench corpus."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any


CORPUS_PATH = Path(__file__).resolve().parent / "scenarios-30.json"
EXPECTED_SUITE_COUNTS = {"web": 15, "hybrid": 10, "fullstack": 5}
REQUIRED_DRIFT_IDS = {"D1", "D2", "D3", "D4", "D5", "D6"}
PERMISSIVE_SPDX = {"MIT", "Apache-2.0", "BSD-3-Clause", "ISC", "CC0-1.0"}


def load_corpus(path: Path = CORPUS_PATH) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8"))


def _validate_scenario(
    idx: int,
    scenario: Any,
    seen_ids: set[str],
    suite_counts: dict[str, int],
    drift_ids: set[str],
    errors: list[str],
) -> int:
    if not isinstance(scenario, dict):
        errors.append(f"scenarios[{idx}]: must be an object")
        return 0
    sid = scenario.get("id")
    if not isinstance(sid, str) or not sid:
        errors.append(f"scenarios[{idx}]: missing id")
        return 0
    if sid in seen_ids:
        errors.append(f"duplicate scenario id: {sid}")
    seen_ids.add(sid)

    suite = scenario.get("suite")
    if suite in suite_counts:
        suite_counts[suite] += 1
    else:
        errors.append(f"{sid}: invalid suite {suite!r}")

    if scenario.get("split") not in {"train", "test"}:
        errors.append(f"{sid}: invalid split {scenario.get('split')!r}")

    if scenario.get("spdx_license") not in PERMISSIVE_SPDX:
        errors.append(f"{sid}: non-permissive SPDX {scenario.get('spdx_license')!r}")

    drift = scenario.get("drift_id")
    if drift is None:
        return 0
    drift_ids.add(drift)
    if drift != "D6":
        return 0
    if scenario.get("negative_oracle") is True:
        return 1
    errors.append(f"{sid}: D6 product_bug scenario must set negative_oracle=true")
    return 0


def validate_corpus(corpus: dict[str, Any]) -> list[str]:
    errors: list[str] = []
    if corpus.get("schema") != "automatest.bench.corpus/v1":
        errors.append(f"unexpected corpus schema: {corpus.get('schema')!r}")
    if corpus.get("spdx_license") not in PERMISSIVE_SPDX:
        errors.append(f"non-permissive corpus SPDX license: {corpus.get('spdx_license')!r}")

    scenarios = corpus.get("scenarios")
    if not isinstance(scenarios, list):
        return errors + ["scenarios must be a list"]

    if len(scenarios) != 30:
        errors.append(f"expected 30 scenarios, found {len(scenarios)}")

    seen_ids: set[str] = set()
    suite_counts = {"web": 0, "hybrid": 0, "fullstack": 0}
    drift_ids: set[str] = set()
    d6_negative_count = sum(
        _validate_scenario(idx, scenario, seen_ids, suite_counts, drift_ids, errors)
        for idx, scenario in enumerate(scenarios)
    )

    for suite_name, expected in EXPECTED_SUITE_COUNTS.items():
        if suite_counts[suite_name] != expected:
            errors.append(f"suite {suite_name}: expected {expected}, found {suite_counts[suite_name]}")

    missing_drifts = sorted(REQUIRED_DRIFT_IDS - drift_ids)
    if missing_drifts:
        errors.append(f"missing drift track coverage: {missing_drifts}")

    if d6_negative_count == 0:
        errors.append("at least one D6 negative_oracle=true scenario is required")

    return errors


def filter_scenarios(
    corpus: dict[str, Any],
    *,
    suite: str = "all",
    split: str | None = None,
) -> list[dict[str, Any]]:
    scenarios = list(corpus.get("scenarios", []))
    if suite != "all":
        scenarios = [item for item in scenarios if item.get("suite") == suite]
    if split is not None:
        scenarios = [item for item in scenarios if item.get("split") == split]
    return scenarios
