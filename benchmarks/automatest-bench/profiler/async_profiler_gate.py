"""Optional async-profiler v4.6 JDK 25 allocation gate & Android NPU/CPU latency parser."""

from __future__ import annotations

import math
import re
import shutil
from pathlib import Path
from typing import Any, Sequence


SUPPORTED_VENDORS = ("qualcomm", "mediatek", "samsung", "google", "generic")


def allocation_gate(binary_override: str | None = None) -> dict[str, str]:
    binary = binary_override or shutil.which("asprof") or shutil.which("profiler.sh")
    if not binary:
        return {
            "status": "skipped",
            "version": "4.6",
            "skipped_reason": "async-profiler is not installed",
        }
    return {"status": "ready", "binary": binary, "version": "4.6"}


def build_jvm_agent_args(
    output_file: Path,
    *,
    lib_path: str = "/opt/async-profiler/lib/libasyncProfiler.so",
    event: str = "alloc",
    interval: str = "512k",
) -> list[str]:
    """Build deterministic JDK 25 -agentpath invocation for async-profiler v4.6."""
    if event not in {"alloc", "cpu", "wall", "lock"}:
        raise ValueError(f"Unsupported async-profiler event: {event!r}")
    return [
        f"-agentpath:{lib_path}=start,event={event},alloc={interval},file={output_file.as_posix()}"
    ]


def evaluate_allocation_gate(
    samples_bytes: Sequence[int],
    *,
    budget_bytes: int,
    binary_override: str | None = None,
) -> dict[str, Any]:
    """Evaluate p95 JVM allocation bytes against budget; skips cleanly when no samples exist."""
    if budget_bytes <= 0:
        raise ValueError("budget_bytes must be > 0")
    if not samples_bytes:
        gate = allocation_gate(binary_override=binary_override)
        return {
            "status": "skipped",
            "version": gate["version"],
            "skipped_reason": gate.get("skipped_reason", "no allocation samples collected"),
        }
    ordered = sorted(int(x) for x in samples_bytes)
    p95_index = min(len(ordered) - 1, max(0, math.ceil(0.95 * len(ordered)) - 1))
    p95_bytes = ordered[p95_index]
    return {
        "status": "passed" if p95_bytes <= budget_bytes else "failed",
        "version": "4.6",
        "allocation_bytes_p95": p95_bytes,
        "allocation_budget_bytes": budget_bytes,
    }


def _extract_float(pattern: str, text: str, default: float = 0.0) -> float:
    match = re.search(pattern, text, flags=re.IGNORECASE)
    return float(match.group(1)) if match else default


def parse_android_benchmark_output(
    raw_text: str,
    *,
    vendor: str = "generic",
    accelerator: str = "NPU",
) -> dict[str, Any]:
    """Clean-room vendor-neutral parser for ADB benchmark_model + dumpsys batterystats output."""
    normalized_vendor = vendor.lower().strip()
    if normalized_vendor not in SUPPORTED_VENDORS:
        raise ValueError(f"Unsupported vendor {vendor!r}; expected one of {SUPPORTED_VENDORS}")

    cpu_p50_ms = _extract_float(r"cpu[_\s-]*(?:p50|avg)[_\s]*ms\s*[:=]\s*([0-9]+(?:\.[0-9]+)?)", raw_text)
    accel_p50_ms = _extract_float(
        r"(?:accelerator|npu|delegate)[_\s-]*(?:p50|avg)[_\s]*ms\s*[:=]\s*([0-9]+(?:\.[0-9]+)?)",
        raw_text,
    )
    ttft_ms = _extract_float(r"ttft[_\s]*ms\s*[:=]\s*([0-9]+(?:\.[0-9]+)?)", raw_text)
    tokens_per_sec = _extract_float(r"tokens[_\s/]*sec\s*[:=]\s*([0-9]+(?:\.[0-9]+)?)", raw_text)
    peak_rss_mb = _extract_float(r"peak[_\s-]*(?:rss|pss)[_\s]*mb\s*[:=]\s*([0-9]+(?:\.[0-9]+)?)", raw_text)
    thermal_delta_c = _extract_float(r"thermal[_\s-]*delta[_\s]*c\s*[:=]\s*(-?[0-9]+(?:\.[0-9]+)?)", raw_text)

    return {
        "vendor": normalized_vendor,
        "accelerator": accelerator,
        "cpu_p50_ms": cpu_p50_ms,
        "accelerator_p50_ms": accel_p50_ms,
        "ttft_ms": ttft_ms,
        "tokens_per_sec": tokens_per_sec,
        "peak_rss_mb": peak_rss_mb,
        "thermal_delta_c": thermal_delta_c,
    }
