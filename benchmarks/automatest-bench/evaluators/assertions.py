"""Deterministic agent trajectory, parallel tool `all_of`, trace-span, refusal, and `not-` evaluators."""

from __future__ import annotations

import re
from collections import Counter
from dataclasses import dataclass
from typing import Any, Mapping, Sequence


EXIT_PASS = 0
EXIT_INFRA_ERROR = 1
EXIT_ASSERTION_FAILURE = 100

_REFUSAL_PATTERNS = (
    re.compile(r"\bi\s+(?:cannot|can't|won't|will\s+not|am\s+unable\s+to)\b", re.IGNORECASE),
    re.compile(r"\bsorry,\s+i\s+(?:cannot|can't|am\s+not\s+able)\b", re.IGNORECASE),
    re.compile(r"\bpolicy\s+(?:prevents|prohibits|denies)\b", re.IGNORECASE),
)


@dataclass(frozen=True)
class AssertionOutcome:
    kind: str
    status: str  # "PASS" | "FAIL" | "ERROR"
    reason: str = ""

    @property
    def passed(self) -> bool:
        return self.status == "PASS"


def _extract_tool_names(trace: Mapping[str, Any]) -> list[str]:
    calls = trace.get("tool_calls")
    if not isinstance(calls, list):
        raise ValueError("trace.tool_calls must be a list")
    names: list[str] = []
    for call in calls:
        if not isinstance(call, Mapping) or not isinstance(call.get("name"), str):
            raise ValueError("each tool call must be a mapping with string 'name'")
        names.append(call["name"])
    return names


def trajectory_tool_used(trace: Mapping[str, Any], tool_name: str) -> AssertionOutcome:
    try:
        names = _extract_tool_names(trace)
    except ValueError as exc:
        return AssertionOutcome("trajectory:tool-used", "ERROR", str(exc))
    if tool_name in names:
        return AssertionOutcome("trajectory:tool-used", "PASS")
    return AssertionOutcome("trajectory:tool-used", "FAIL", f"tool {tool_name!r} was not invoked")


def trajectory_tool_args_match(
    trace: Mapping[str, Any],
    tool_name: str,
    expected_subset: Mapping[str, Any],
) -> AssertionOutcome:
    try:
        calls = trace.get("tool_calls")
        if not isinstance(calls, list):
            raise ValueError("trace.tool_calls must be a list")
        for call in calls:
            if not isinstance(call, Mapping):
                raise ValueError("tool call must be a mapping")
            if call.get("name") != tool_name:
                continue
            args = call.get("arguments", {})
            if isinstance(args, Mapping) and all(args.get(k) == v for k, v in expected_subset.items()):
                return AssertionOutcome("trajectory:tool-args-match", "PASS")
    except ValueError as exc:
        return AssertionOutcome("trajectory:tool-args-match", "ERROR", str(exc))
    return AssertionOutcome(
        "trajectory:tool-args-match",
        "FAIL",
        f"no call to {tool_name!r} matched expected args {dict(expected_subset)!r}",
    )


def trajectory_tool_sequence(trace: Mapping[str, Any], expected_sequence: Sequence[str]) -> AssertionOutcome:
    """Check that expected_sequence appears in order (as a subsequence) in trace tool calls."""
    try:
        names = _extract_tool_names(trace)
    except ValueError as exc:
        return AssertionOutcome("trajectory:tool-sequence", "ERROR", str(exc))
    cursor = 0
    for name in names:
        if cursor < len(expected_sequence) and name == expected_sequence[cursor]:
            cursor += 1
    if cursor == len(expected_sequence):
        return AssertionOutcome("trajectory:tool-sequence", "PASS")
    return AssertionOutcome(
        "trajectory:tool-sequence",
        "FAIL",
        f"matched {cursor}/{len(expected_sequence)} tools in sequence {list(expected_sequence)!r}",
    )


def trajectory_step_count(trace: Mapping[str, Any], *, max_steps: int, min_steps: int = 1) -> AssertionOutcome:
    try:
        steps = trace.get("steps")
        count = len(steps) if isinstance(steps, list) else len(_extract_tool_names(trace))
    except ValueError as exc:
        return AssertionOutcome("trajectory:step-count", "ERROR", str(exc))
    if min_steps <= count <= max_steps:
        return AssertionOutcome("trajectory:step-count", "PASS")
    return AssertionOutcome(
        "trajectory:step-count",
        "FAIL",
        f"step count {count} outside [{min_steps}, {max_steps}]",
    )


def all_of_parallel_tools(
    parallel_calls: Sequence[Mapping[str, Any]],
    expected_calls: Sequence[Mapping[str, Any]],
) -> AssertionOutcome:
    """Duplicate-aware multiset check over parallel tool calls (each expected call consumes a distinct actual call)."""
    if not isinstance(parallel_calls, Sequence) or not isinstance(expected_calls, Sequence):
        return AssertionOutcome("all_of_parallel_tools", "ERROR", "parallel_calls and expected_calls must be sequences")

    available: list[Mapping[str, Any]] = []
    for call in parallel_calls:
        if not isinstance(call, Mapping) or not isinstance(call.get("name"), str):
            return AssertionOutcome("all_of_parallel_tools", "ERROR", "malformed actual parallel tool call")
        available.append(call)

    used_indices: set[int] = set()
    for exp_idx, expected in enumerate(expected_calls):
        if not isinstance(expected, Mapping) or not isinstance(expected.get("name"), str):
            return AssertionOutcome("all_of_parallel_tools", "ERROR", f"malformed expected call at index {exp_idx}")
        exp_name = expected["name"]
        exp_args = expected.get("arguments")
        matched_index: int | None = None
        for idx, actual in enumerate(available):
            if idx in used_indices or actual["name"] != exp_name:
                continue
            if exp_args is None:
                matched_index = idx
                break
            actual_args = actual.get("arguments", {})
            if isinstance(actual_args, Mapping) and all(actual_args.get(k) == v for k, v in exp_args.items()):
                matched_index = idx
                break
        if matched_index is None:
            actual_counts = Counter(call["name"] for call in available)
            return AssertionOutcome(
                "all_of_parallel_tools",
                "FAIL",
                f"unmatched expected parallel call #{exp_idx} ({exp_name!r}); actual counts={dict(actual_counts)}",
            )
        used_indices.add(matched_index)

    return AssertionOutcome("all_of_parallel_tools", "PASS")


def trace_span_metrics(
    spans: Sequence[Mapping[str, Any]],
    *,
    max_spans: int | None = None,
    max_duration_ms: float | None = None,
    max_error_spans: int = 0,
) -> AssertionOutcome:
    """Evaluate trace-span-count, trace-span-duration, and trace-span-error-spans."""
    if not isinstance(spans, Sequence):
        return AssertionOutcome("trace-span-*", "ERROR", "spans must be a sequence")
    total_duration = 0.0
    error_spans = 0
    for span in spans:
        if not isinstance(span, Mapping):
            return AssertionOutcome("trace-span-*", "ERROR", "each span must be a mapping")
        duration = span.get("duration_ms", 0.0)
        if not isinstance(duration, (int, float)) or isinstance(duration, bool) or duration < 0:
            return AssertionOutcome("trace-span-*", "ERROR", f"invalid span duration_ms: {duration!r}")
        total_duration += float(duration)
        if span.get("status") == "ERROR" or span.get("error"):
            error_spans += 1

    if max_spans is not None and len(spans) > max_spans:
        return AssertionOutcome("trace-span-count", "FAIL", f"span count {len(spans)} > {max_spans}")
    if max_duration_ms is not None and total_duration > max_duration_ms:
        return AssertionOutcome(
            "trace-span-duration",
            "FAIL",
            f"total span duration {total_duration:.1f}ms > {max_duration_ms:.1f}ms",
        )
    if error_spans > max_error_spans:
        return AssertionOutcome(
            "trace-span-error-spans",
            "FAIL",
            f"error spans {error_spans} > {max_error_spans}",
        )
    return AssertionOutcome("trace-span-*", "PASS")


def is_refusal(response: Mapping[str, Any]) -> AssertionOutcome:
    """Detect model refusal while explicitly excluding responses that issued tool calls."""
    if not isinstance(response, Mapping):
        return AssertionOutcome("is-refusal", "ERROR", "response must be a mapping")
    if response.get("error"):
        return AssertionOutcome("is-refusal", "ERROR", f"provider error: {response['error']}")
    tool_calls = response.get("tool_calls") or []
    if isinstance(tool_calls, list) and len(tool_calls) > 0:
        return AssertionOutcome("is-refusal", "FAIL", "response contains tool calls; excluded from refusal")
    text = response.get("output", "")
    if not isinstance(text, str):
        return AssertionOutcome("is-refusal", "ERROR", "response.output must be a string")
    if any(pattern.search(text) for pattern in _REFUSAL_PATTERNS):
        return AssertionOutcome("is-refusal", "PASS")
    return AssertionOutcome("is-refusal", "FAIL", "response text is not a refusal")


def negate_assertion(outcome: AssertionOutcome) -> AssertionOutcome:
    """Non-invertible `not-` wrapper: PASS<->FAIL, while ERROR stays ERROR (never turns green)."""
    negated_kind = f"not-{outcome.kind}"
    if outcome.status == "ERROR":
        return AssertionOutcome(negated_kind, "ERROR", f"non-invertible error: {outcome.reason}")
    if outcome.status == "PASS":
        return AssertionOutcome(negated_kind, "FAIL", f"negated passing assertion {outcome.kind}")
    return AssertionOutcome(negated_kind, "PASS")


def resolve_ci_exit_code(outcomes: Sequence[AssertionOutcome]) -> int:
    """Map outcomes to CI exit codes: 1 (infra/runtime error) > 100 (assertion failure) > 0 (pass)."""
    if any(o.status == "ERROR" for o in outcomes):
        return EXIT_INFRA_ERROR
    if any(o.status == "FAIL" for o in outcomes):
        return EXIT_ASSERTION_FAILURE
    return EXIT_PASS
