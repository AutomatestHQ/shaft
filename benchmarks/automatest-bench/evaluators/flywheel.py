"""Provider-neutral 5-stage Eval Flywheel (Prepare -> Run -> Grade -> Analyze/Cluster -> Compare)."""

from __future__ import annotations

from collections import Counter
from dataclasses import dataclass
from typing import Any, Callable, Mapping, Sequence


@dataclass(frozen=True)
class GradedTrace:
    scenario_id: str
    multi_turn_task_success: float
    multi_turn_trajectory_quality: float
    multi_turn_tool_use_quality: float
    expected_specialist: str
    actual_specialist: str
    failure_tags: tuple[str, ...]

    def to_dict(self) -> dict[str, Any]:
        return {
            "scenario_id": self.scenario_id,
            "multi_turn_task_success": round(self.multi_turn_task_success, 4),
            "multi_turn_trajectory_quality": round(self.multi_turn_trajectory_quality, 4),
            "multi_turn_tool_use_quality": round(self.multi_turn_tool_use_quality, 4),
            "expected_specialist": self.expected_specialist,
            "actual_specialist": self.actual_specialist,
            "failure_tags": list(self.failure_tags),
        }


def prepare_stage(scenarios: Sequence[Mapping[str, Any]]) -> list[dict[str, Any]]:
    """Stage 1 (Prepare): normalize scenarios into deterministic UTF-8 task payloads."""
    prepared: list[dict[str, Any]] = []
    for item in scenarios:
        prepared.append(
            {
                "scenario_id": str(item["id"]),
                "expected_specialist": str(item.get("expected_specialist", "shaft-developer")),
                "expected_tools": list(item.get("expected_tools", [])),
                "max_steps": int(item.get("max_steps", 10)),
            }
        )
    return prepared


def run_stage(
    prepared: Sequence[Mapping[str, Any]],
    executor: Callable[[Mapping[str, Any]], Mapping[str, Any]],
) -> list[dict[str, Any]]:
    """Stage 2 (Run): execute each prepared task through the supplied deterministic runner."""
    return [dict(executor(task)) for task in prepared]


def grade_trace(trace: Mapping[str, Any]) -> GradedTrace:
    """Stage 3 (Grade): compute task_success, trajectory_quality, and tool_use_quality."""
    scenario_id = str(trace["scenario_id"])
    task_success = 1.0 if bool(trace.get("task_succeeded")) else 0.0

    expected_specialist = str(trace.get("expected_specialist", "shaft-developer"))
    specialists_invoked = [str(s) for s in trace.get("specialists_invoked", [expected_specialist])]
    unique_specialists = set(specialists_invoked)
    if not specialists_invoked:
        actual_specialist = "none"
    elif len(unique_specialists) == 1:
        actual_specialist = specialists_invoked[0]
    else:
        non_expected = [s for s in specialists_invoked if s != expected_specialist]
        actual_specialist = non_expected[0] if non_expected else specialists_invoked[0]
    redundant_retries = max(0, int(trace.get("redundant_retries", 0)))

    failure_tags: list[str] = []
    single_specialist_ok = len(unique_specialists) == 1 and actual_specialist == expected_specialist
    if not single_specialist_ok:
        failure_tags.append(f"specialist_collision:{expected_specialist}->{actual_specialist}")
    if redundant_retries > 0:
        failure_tags.append("redundant_retries")

    trajectory_penalty = 0.0 if single_specialist_ok else 0.5
    trajectory_penalty += min(0.5, redundant_retries * 0.15)
    trajectory_quality = max(0.0, 1.0 - trajectory_penalty)

    tool_calls = list(trace.get("tool_calls", []))
    if not tool_calls:
        tool_use_quality = 0.0
        failure_tags.append("no_tool_calls")
    else:
        valid_calls = sum(1 for call in tool_calls if bool(call.get("schema_valid", True)))
        tool_use_quality = valid_calls / len(tool_calls)
        if valid_calls < len(tool_calls):
            failure_tags.append("invalid_tool_schema")

    if task_success == 0.0:
        failure_tags.append("task_failed")

    return GradedTrace(
        scenario_id=scenario_id,
        multi_turn_task_success=task_success,
        multi_turn_trajectory_quality=trajectory_quality,
        multi_turn_tool_use_quality=tool_use_quality,
        expected_specialist=expected_specialist,
        actual_specialist=actual_specialist,
        failure_tags=tuple(failure_tags),
    )


def cluster_losses(graded: Sequence[GradedTrace]) -> dict[str, Any]:
    """Stage 4 (Analyze/Cluster): group failures by collision pairs and loss tags."""
    collision_pairs: Counter[str] = Counter()
    tag_counts: Counter[str] = Counter()
    for item in graded:
        if item.expected_specialist != item.actual_specialist:
            collision_pairs[f"{item.expected_specialist} -> {item.actual_specialist}"] += 1
        for tag in item.failure_tags:
            tag_counts[tag] += 1

    count = len(graded)
    summary = {
        "multi_turn_task_success": round(sum(x.multi_turn_task_success for x in graded) / count, 4) if count else 0.0,
        "multi_turn_trajectory_quality": round(sum(x.multi_turn_trajectory_quality for x in graded) / count, 4) if count else 0.0,
        "multi_turn_tool_use_quality": round(sum(x.multi_turn_tool_use_quality for x in graded) / count, 4) if count else 0.0,
    }
    return {
        "count": count,
        "summary": summary,
        "collision_pairs": dict(collision_pairs.most_common()),
        "loss_clusters": dict(tag_counts.most_common()),
    }


def compare_runs(before: Sequence[GradedTrace], after: Sequence[GradedTrace]) -> dict[str, Any]:
    """Stage 5 (Compare): ID-paired, 0.0-safe, UTF-8-safe before/after comparator."""
    before_by_id = {item.scenario_id: item for item in before}
    after_by_id = {item.scenario_id: item for item in after}
    shared_ids = sorted(set(before_by_id.keys()) & set(after_by_id.keys()))

    metrics = (
        "multi_turn_task_success",
        "multi_turn_trajectory_quality",
        "multi_turn_tool_use_quality",
    )
    deltas: dict[str, dict[str, float]] = {}
    for metric in metrics:
        before_vals = [float(getattr(before_by_id[sid], metric)) for sid in shared_ids]
        after_vals = [float(getattr(after_by_id[sid], metric)) for sid in shared_ids]
        b_mean = (sum(before_vals) / len(before_vals)) if before_vals else 0.0
        a_mean = (sum(after_vals) / len(after_vals)) if after_vals else 0.0
        # 0.0-safe delta: never divide by zero when baseline is 0.0
        deltas[metric] = {
            "before": round(b_mean, 4),
            "after": round(a_mean, 4),
            "absolute_delta": round(a_mean - b_mean, 4),
        }

    regressions = [
        sid
        for sid in shared_ids
        if after_by_id[sid].multi_turn_task_success < before_by_id[sid].multi_turn_task_success
    ]
    improvements = [
        sid
        for sid in shared_ids
        if after_by_id[sid].multi_turn_task_success > before_by_id[sid].multi_turn_task_success
    ]
    return {
        "paired_count": len(shared_ids),
        "before_only_ids": sorted(set(before_by_id.keys()) - set(after_by_id.keys())),
        "after_only_ids": sorted(set(after_by_id.keys()) - set(before_by_id.keys())),
        "metrics": deltas,
        "regressions": regressions,
        "improvements": improvements,
    }


def run_five_stage_flywheel(
    scenarios: Sequence[Mapping[str, Any]],
    executor: Callable[[Mapping[str, Any]], Mapping[str, Any]],
    *,
    baseline_graded: Sequence[GradedTrace] | None = None,
) -> dict[str, Any]:
    prepared = prepare_stage(scenarios)
    traces = run_stage(prepared, executor)
    graded = [grade_trace(trace) for trace in traces]
    analysis = cluster_losses(graded)
    comparison = compare_runs(baseline_graded if baseline_graded is not None else graded, graded)
    return {
        "prepared_count": len(prepared),
        "graded": [item.to_dict() for item in graded],
        "analysis": analysis,
        "comparison": comparison,
    }
