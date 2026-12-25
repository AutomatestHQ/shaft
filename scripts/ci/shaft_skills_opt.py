#!/usr/bin/env python3
"""Offline SkillOpt / SkillLens EE x TE / HDA / BadEvolve specialist optimizer (#8594)."""
from __future__ import annotations

import hashlib
import json
import math
from collections import defaultdict
from pathlib import Path
from typing import Any

CAUSAL_RUBRIC_DIMENSIONS = (
    "failure_mechanism_encoding",
    "actionable_specificity",
    "high_risk_action_blacklist",
)
VALID_SPLITS = ("search", "selection", "untouched_holdout")


def mine_doctor_rca_pairs(records: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Mine recurring Doctor/cluster RCA failure patterns paired with >=1 passing fix."""
    grouped: dict[tuple[str, str], list[dict[str, Any]]] = defaultdict(list)
    for rec in records:
        key = (str(rec.get("cluster_key", "")), str(rec.get("doctor_cause_label", "")))
        if key[0] and key[1]:
            grouped[key].append(rec)
    mined: list[dict[str, Any]] = []
    for (cluster_key, cause_label), items in sorted(grouped.items()):
        failures = [r for r in items if not r.get("passed", False)]
        successes = [r for r in items if r.get("passed", False)]
        if failures and successes:
            ratio = len(successes) / len(items)
            mined.append(
                {
                    "cluster_key": cluster_key,
                    "doctor_cause_label": cause_label,
                    "failure_count": len(failures),
                    "success_count": len(successes),
                    "pool_success_ratio": round(ratio, 4),
                    "clean_trace_ids": sorted({str(r["trace_id"]) for r in successes if r.get("trace_id")}),
                }
            )
    return mined


def score_causal_rubric(candidate: dict[str, Any]) -> dict[str, Any]:
    """Enforce SkillLens 3-dimension causal rubric (banning 7-dim surface plausibility)."""
    scores: dict[str, float] = {}
    for dim in CAUSAL_RUBRIC_DIMENSIONS:
        raw = candidate.get(dim, 0.0)
        try:
            val = float(raw)
        except (TypeError, ValueError):
            val = 0.0
        scores[dim] = max(0.0, min(1.0, val)) if math.isfinite(val) else 0.0
    mean_score = sum(scores.values()) / len(CAUSAL_RUBRIC_DIMENSIONS)
    passed = all(v >= 0.7 for v in scores.values())
    return {"passed": passed, "mean_score": round(mean_score, 4), "dimensions": scores}


def evaluate_ee_te_transfer_matrix(
    baseline_scores: dict[str, float],
    candidate_scores_by_extractor: dict[str, dict[str, float]],
) -> dict[str, Any]:
    """Compute 2-axis SkillLens EE x TE matrix; fail closed on missing, non-finite, or Delta < 0 cells."""
    matrix: dict[str, dict[str, float | None]] = {}
    admitted: list[tuple[str, float]] = []
    rejected: dict[str, list[str]] = {}
    for extractor, tier_scores in sorted(candidate_scores_by_extractor.items()):
        deltas: dict[str, float | None] = {}
        failures: list[str] = []
        for tier, base_raw in sorted(baseline_scores.items()):
            try:
                base = float(base_raw)
            except (TypeError, ValueError):
                deltas[tier] = None
                failures.append(tier)
                continue
            if not math.isfinite(base) or tier not in tier_scores:
                deltas[tier] = None
                failures.append(tier)
                continue
            try:
                cand = float(tier_scores[tier])
            except (TypeError, ValueError):
                deltas[tier] = None
                failures.append(tier)
                continue
            if not math.isfinite(cand):
                deltas[tier] = None
                failures.append(tier)
                continue
            delta = round(cand - base, 6)
            deltas[tier] = delta
            if delta < 0.0:
                failures.append(tier)
        matrix[extractor] = deltas
        if failures or not baseline_scores:
            rejected[extractor] = failures or ["empty_baseline"]
        else:
            numeric_deltas = [d for d in deltas.values() if d is not None]
            avg_delta = sum(numeric_deltas) / max(1, len(numeric_deltas))
            admitted.append((extractor, round(avg_delta, 6)))
    admitted.sort(key=lambda item: (-item[1], item[0]))
    best_extractor = admitted[0][0] if admitted else None
    return {
        "matrix": matrix,
        "admitted_extractors": [e for e, _ in admitted],
        "rejected_negative_transfer": rejected,
        "best_extractor": best_extractor,
        "quarantine_code": None if best_extractor else "negative_transfer_cell",
    }


def autosaddler_four_way_diff(
    baseline_pass: dict[str, bool], candidate_pass: dict[str, bool]
) -> dict[str, Any]:
    """Compute AutoSaddler 4-way diff (fixed | regressed | still_failing | still_passing)."""
    buckets: dict[str, list[str]] = {
        "fixed": [],
        "regressed": [],
        "still_failing": [],
        "still_passing": [],
    }
    for case_id in sorted(set(baseline_pass) | set(candidate_pass)):
        b = bool(baseline_pass.get(case_id, False))
        c = bool(candidate_pass.get(case_id, False))
        if not b and c:
            buckets["fixed"].append(case_id)
        elif b and not c:
            buckets["regressed"].append(case_id)
        elif not b and not c:
            buckets["still_failing"].append(case_id)
        else:
            buckets["still_passing"].append(case_id)
    return {
        "buckets": buckets,
        "gate_no_regression": len(buckets["regressed"]) == 0,
        "net_gain": len(buckets["fixed"]) - len(buckets["regressed"]),
    }


def attribute_fault_plane(trace_record: dict[str, Any]) -> str:
    """TextGrad/Trace 3-plane fault attribution: router vs shaft_code_explore vs specialist_card."""
    if trace_record.get("chosen_skill") != trace_record.get("expected_skill"):
        return "router"
    if not trace_record.get("explore_context_hit", True):
        return "shaft_code_explore"
    return "specialist_card"


def badevolve_corroboration_gate(clean_trace_ids: list[str], *, min_traces: int = 2) -> dict[str, Any]:
    """Require >=2 distinct clean traces before proposing a specialist-card edit (BadEvolve)."""
    unique = sorted({t for t in clean_trace_ids if t})
    return {
        "admitted": len(unique) >= min_traces,
        "corroborating_traces": len(unique),
        "required": min_traces,
    }


def filter_rejected_edits(
    candidates: list[dict[str, Any]], rejected_jsonl_path: Path
) -> list[dict[str, Any]]:
    """Filter out candidate hunks previously recorded in .shaft-skillopt/rejected-edits.jsonl."""
    rejected_hashes: set[str] = set()
    if rejected_jsonl_path.is_file():
        for line in rejected_jsonl_path.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            entry = json.loads(line)
            if "edit_sha256" in entry:
                rejected_hashes.add(entry["edit_sha256"])
    kept: list[dict[str, Any]] = []
    for cand in candidates:
        digest = hashlib.sha256(str(cand.get("diff", "")).encode("utf-8")).hexdigest()
        if digest not in rejected_hashes:
            kept.append({**cand, "edit_sha256": digest})
    return kept


def loo_ablation_prune(
    edits: list[str],
    evaluator: Any,
) -> list[str]:
    """SkillOpt-Sleep Leave-One-Out (LOO) pruning removing edits with <= 0 marginal contribution."""
    full_score = float(evaluator(edits))
    retained: list[str] = []
    for idx, edit in enumerate(edits):
        without = edits[:idx] + edits[idx + 1 :]
        score_without = float(evaluator(without))
        if full_score - score_without > 1e-9:
            retained.append(edit)
    return retained
