#!/usr/bin/env python3
"""Deterministic local-inference compositor parity & cost oracle (#NSP-SH-E1).

Verifies ABBA interleaved throughput, 0-ULP / exact-token-SHA parity,
degenerate-loop quarantine (PR #121 placebo guard), verify-row cost inequality
(E[a] > c_W - 1 + delta), native-MTP double-speculation blocking, and XKV1
hybrid KV + GatedDeltaNet prefix-slot integrity for shaft-mcp local healing.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import struct
import sys
import zlib
from pathlib import Path
from typing import Any

XKV1_MAGIC = b"XKV1"
MAX_SLOT_BYTES = 2048 * 1024 * 1024
_HEADER_FMT = "<4sI32sII"
_HEADER_SIZE = struct.calcsize(_HEADER_FMT)
_NATIVE_MTP_FLAGS = ("--mtp", "--draft-mtp")
_EXTERNAL_DRAFT_FLAGS = ("--model-draft", "--draft-model", "--draft", "--spec-type")


def evaluate_verify_row_cost(expected_accepted: float, verify_cost_cw: float, delta: float = 0.05) -> dict[str, Any]:
    """Check the verify-row cost law: E[a] > c_W - 1 + delta."""
    try:
        vals = [float(x) for x in (expected_accepted, verify_cost_cw, delta)]
    except (TypeError, ValueError):
        return {"ok": False, "reason": "non_finite_input"}
    if not all(math.isfinite(x) for x in vals):
        return {"ok": False, "reason": "non_finite_input"}
    exp_acc, cw, dlt = vals
    threshold = cw - 1.0 + dlt
    ok = exp_acc > threshold
    return {
        "ok": ok,
        "expected_accepted": exp_acc,
        "threshold": round(threshold, 6),
        "margin": round(exp_acc - threshold, 6),
        "reason": "ok" if ok else "cost_law_violation",
    }


def detect_double_speculation(argv: list[str]) -> dict[str, Any]:
    """Reject external speculative drafters stacked on native MTP."""
    tokens = [a.split("=", 1)[0] for a in argv]
    has_mtp = any(t in _NATIVE_MTP_FLAGS for t in tokens)
    has_ext = [t for t in tokens if t in _EXTERNAL_DRAFT_FLAGS]
    if has_mtp and has_ext:
        return {"ok": False, "reason": "double_speculation_mtp_forbidden", "conflicts": sorted(set(has_ext))}
    return {"ok": True, "has_native_mtp": has_mtp, "reason": "ok"}


def detect_degenerate_loop(token_ids: list[int], max_repeat_run: int = 8, min_unique_ngram: float = 0.35) -> bool:
    """Flag degenerate repetition loops (PR #121 placebo quarantine)."""
    if len(token_ids) < 8:
        return False
    run = 1
    for i in range(1, len(token_ids)):
        run = run + 1 if token_ids[i] == token_ids[i - 1] else 1
        if run >= max_repeat_run:
            return True
    ngrams = [tuple(token_ids[i : i + 4]) for i in range(len(token_ids) - 3)]
    return (len(set(ngrams)) / len(ngrams)) < min_unique_ngram


def evaluate_abba_parity(
    legs: list[dict[str, Any]],
    *,
    min_speedup: float = 1.02,
    ulp_budget: int = 0,
) -> dict[str, Any]:
    """Verify strict ABBA interleaved throughput, exact token SHA, and ULP parity."""
    if not math.isfinite(min_speedup) or min_speedup <= 0.0:
        return {"ok": False, "reason": "invalid_min_speedup"}
    if [leg.get("label") for leg in legs] != ["A", "B", "B", "A"]:
        return {"ok": False, "reason": "invalid_abba_order"}
    try:
        tps = [float(leg.get("tok_per_s")) for leg in legs]
    except (TypeError, ValueError):
        return {"ok": False, "reason": "invalid_throughput"}
    if any(not math.isfinite(v) or v <= 0.0 for v in tps):
        return {"ok": False, "reason": "invalid_throughput"}
    a1, b1, b2, a2 = tps
    speedup = math.sqrt((b1 / a1) * (b2 / a2))
    shas = [leg.get("token_sha256") for leg in legs]
    valid_shas = all(isinstance(s, str) and bool(s.strip()) for s in shas)
    a_shas = {shas[0], shas[3]}
    b_shas = {shas[1], shas[2]}
    reasons: list[str] = []
    if not valid_shas or len(a_shas) != 1 or len(b_shas) != 1 or a_shas != b_shas:
        reasons.append("token_sha_mismatch")
    try:
        ulps = [int(leg["max_ulp"]) if "max_ulp" in leg else 0 for leg in legs]
    except (TypeError, ValueError):
        return {"ok": False, "reason": "invalid_max_ulp"}
    if any(u < 0 for u in ulps):
        return {"ok": False, "reason": "invalid_max_ulp"}
    max_ulp = max(ulps)
    if max_ulp > ulp_budget:
        reasons.append("ulp_budget_exceeded")
    if any(detect_degenerate_loop(list(leg.get("token_ids") or [])) for leg in legs):
        reasons.append("degenerate_loop_quarantine")
    if speedup < min_speedup:
        reasons.append("placebo_or_regression")
    return {"ok": not reasons, "speedup": round(speedup, 4), "max_ulp": max_ulp, "reasons": reasons}


def descriptor_sha256(descriptor: dict[str, Any]) -> bytes:
    """Canonical SHA-256 digest of model/quant/tokenizer/RoPE/GDN descriptor."""
    canonical = json.dumps(descriptor, sort_keys=True, separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(canonical).digest()


def verify_xkv1_slot(blob: bytes, expected_descriptor: dict[str, Any], max_bytes: int = MAX_SLOT_BYTES) -> dict[str, Any]:
    """Validate XKV1 hybrid KV + GatedDeltaNet prefix-slot integrity."""
    if len(blob) < _HEADER_SIZE:
        return {"ok": False, "reason": "truncated_header"}
    if len(blob) > max_bytes:
        return {"ok": False, "reason": "slot_size_exceeded"}
    magic, version, desc_hash, payload_len, stored_crc = struct.unpack(_HEADER_FMT, blob[:_HEADER_SIZE])
    if magic != XKV1_MAGIC:
        return {"ok": False, "reason": "bad_magic"}
    if version != 1:
        return {"ok": False, "reason": "unsupported_version"}
    if len(blob) != _HEADER_SIZE + payload_len:
        return {"ok": False, "reason": "trailing_or_missing_bytes"}
    if desc_hash != descriptor_sha256(expected_descriptor):
        return {"ok": False, "reason": "descriptor_mismatch"}
    payload = blob[_HEADER_SIZE:]
    actual_crc = zlib.crc32(payload) & 0xFFFFFFFF
    if actual_crc != stored_crc:
        return {"ok": False, "reason": "crc32_mismatch"}
    return {"ok": True, "payload_bytes": payload_len, "crc32": f"{actual_crc:08x}", "reason": "ok"}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report", type=Path, required=True, help="JSON report with legs, cost, and launch_argv")
    args = parser.parse_args(argv)
    data = json.loads(args.report.read_text(encoding="utf-8"))
    results = {
        "abba": evaluate_abba_parity(data["legs"]),
        "cost": evaluate_verify_row_cost(**data["cost"]),
        "mtp_guard": detect_double_speculation(data.get("launch_argv", [])),
    }
    ok = all(r["ok"] for r in results.values())
    print(json.dumps({"ok": ok, "results": results}, sort_keys=True))
    return 0 if ok else 2


if __name__ == "__main__":
    sys.exit(main())
