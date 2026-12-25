#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Pure-stdlib CI oracle for 3FSK NVMe KV-slot tiering in SHAFT (#3FS-SH-E1).

Verifies:
  1. Cold-prefill vs warm-NVMe-restore deterministic selector-healing parity
     (exact output token SHA-256 + canonical selector equivalence, quarantining
     -ctv q4_0 KV quantization drift when selector fidelity drops below 1.0).
  2. CRAQ clean/dirty versioned cache consistency across concurrent parallel
     JUnit/TestNG healing threads.
  3. NVMe bandwidth crossover gate (warm restore speedup >= 5.0x on >= 16,384
     token contexts; flags sub-crossover short prompts).
  4. 3FSK 4 KiB-aligned slot framing, IEEE CRC-32 checksums, and hybrid
     recurrent-checkpoint integrity.
"""
from __future__ import annotations

import argparse
import errno
import hashlib
import hmac
import json
import math
import os
import re
import stat
import struct
import sys
import zlib
from pathlib import Path
from typing import Any, Sequence

MAGIC_3FSK = b"3FSK"
FORMAT_VERSION = 1
HEADER_FIXED_FMT = "<4sIIIII"
HEADER_FIXED_SIZE = struct.calcsize(HEADER_FIXED_FMT)
BLOCK_ALIGN_BYTES = 4096
CHUNK_TOKENS = 256
FLAG_RECURRENT_CHECKPOINT = 0x1
MAX_REPORT_BYTES = 4 * 1024 * 1024

CROSSOVER_MIN_TOKENS = 16384
CROSSOVER_MIN_SPEEDUP = 5.0
MIN_SELECTOR_FIDELITY = 1.0

_HEX64_RE = re.compile(r"^[0-9a-f]{64}$")
_QUOTED_WS_RE = re.compile(r"('(?:\\.|[^'])*'|\"(?:\\.|[^\"])*\")|\s+")
_CODEC_SPLIT_RE = re.compile(r"[\s,;:=/'\"]+")
_QUANT_DRIFT_CODECS = frozenset({"q4_0", "q4_1", "ctv-q4_0", "iq4_nl"})
_VALID_CRAQ_STATES = frozenset({"CLEAN", "DIRTY"})
_PARITY_REPORT_KEYS = frozenset({"cold_token_ids", "warm_token_ids", "cold_selectors", "warm_selectors", "kv_quant_codec"})
_CROSSOVER_REPORT_KEYS = frozenset({"prompt_tokens", "cold_prefill_ms", "warm_restore_ms"})
_O_NOFOLLOW = getattr(os, "O_NOFOLLOW", 0)
_O_NONBLOCK = getattr(os, "O_NONBLOCK", 0)
_O_CLOEXEC = getattr(os, "O_CLOEXEC", 0)


def _is_nonbool_int(val: Any) -> bool:
    return isinstance(val, int) and not isinstance(val, bool)


def _is_finite_num(val: Any) -> bool:
    if not isinstance(val, (int, float)) or isinstance(val, bool):
        return False
    try:
        return math.isfinite(float(val))
    except OverflowError:
        return False


def _reject_json_constant(token: str) -> Any:
    raise ValueError(f"Non-standard JSON constant rejected: {token}")


def _strict_json_loads(raw_text: str) -> Any:
    return json.loads(raw_text, parse_constant=_reject_json_constant)


def _sha_equal(actual: str, expected: str) -> bool:
    if not isinstance(actual, str) or not isinstance(expected, str):
        return False
    if not actual.isascii() or not expected.isascii():
        return False
    return hmac.compare_digest(actual, expected)


def compute_crc32(data: bytes) -> int:
    """Compute unsigned IEEE 802.3 CRC-32 checksum."""
    return zlib.crc32(data) & 0xFFFFFFFF


def compute_token_sha256(token_ids: Sequence[int]) -> str:
    """Canonical SHA-256 fingerprint of an integer token sequence."""
    checked = []
    for tok in token_ids:
        if not _is_nonbool_int(tok):
            raise TypeError(f"token_id must be a non-bool int, got {tok!r}")
        checked.append(tok)
    raw = json.dumps(checked, separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(raw).hexdigest()


def normalize_selector(selector: str) -> str:
    """Normalize unquoted whitespace while preserving spaces inside quoted string literals."""
    return _QUOTED_WS_RE.sub(lambda m: m.group(1) if m.group(1) else " ", selector.strip())


def build_3fsk_slot_frame(
    *, token_ids: Sequence[int], payload: bytes, descriptor_sha256: str,
    recurrent_sha256: str | None = None, version: int = FORMAT_VERSION,
) -> bytes:
    """Serialize a 4 KiB-aligned 3FSK slot frame with IEEE CRC-32 integrity."""
    if not _is_nonbool_int(version) or version <= 0:
        raise ValueError(f"version must be a positive integer, got {version!r}")
    if not isinstance(payload, (bytes, bytearray)):
        raise TypeError("payload must be bytes")
    if not isinstance(descriptor_sha256, str) or not descriptor_sha256:
        raise ValueError("descriptor_sha256 must be a non-empty string")
    if recurrent_sha256 is not None and (not isinstance(recurrent_sha256, str) or not recurrent_sha256):
        raise ValueError("recurrent_sha256 must be a non-empty string when provided")
    flags = FLAG_RECURRENT_CHECKPOINT if recurrent_sha256 is not None else 0
    header_obj: dict[str, Any] = {
        "descriptor_sha256": descriptor_sha256,
        "token_count": len(token_ids),
        "token_sha256": compute_token_sha256(token_ids),
        "chunk_tokens": CHUNK_TOKENS,
    }
    if recurrent_sha256 is not None:
        header_obj["recurrent_sha256"] = recurrent_sha256
    header_bytes = json.dumps(header_obj, sort_keys=True, separators=(",", ":")).encode("utf-8")
    payload_bytes = bytes(payload)
    crc = compute_crc32(header_bytes + payload_bytes)
    prefix = struct.pack(HEADER_FIXED_FMT, MAGIC_3FSK, version, len(header_bytes), len(payload_bytes), crc, flags)
    body = prefix + header_bytes + payload_bytes
    rem = len(body) % BLOCK_ALIGN_BYTES
    return body + (b"\x00" * (0 if rem == 0 else (BLOCK_ALIGN_BYTES - rem)))


def _validate_slot_header_schema(header: dict[str, Any]) -> str | None:
    desc = header.get("descriptor_sha256")
    tok_count = header.get("token_count")
    tok_sha = header.get("token_sha256")
    if not isinstance(desc, str) or not desc:
        return "INVALID_HEADER_SCHEMA"
    if not _is_nonbool_int(tok_count) or tok_count < 0:
        return "INVALID_HEADER_SCHEMA"
    if not isinstance(tok_sha, str) or not _HEX64_RE.fullmatch(tok_sha):
        return "INVALID_HEADER_SCHEMA"
    if header.get("chunk_tokens") != CHUNK_TOKENS:
        return "INVALID_HEADER_SCHEMA"
    return None


def _check_recurrent_metadata(
    header: dict[str, Any], flags: int, *, expected_recurrent_sha256: str | None, has_hybrid_recurrent_layers: bool,
) -> str | None:
    has_flag = bool(flags & FLAG_RECURRENT_CHECKPOINT)
    rec_sha = header.get("recurrent_sha256")
    if (has_flag or has_hybrid_recurrent_layers) and (not isinstance(rec_sha, str) or not rec_sha):
        return "MISSING_RECURRENT_CHECKPOINT"
    if expected_recurrent_sha256 is not None and not _sha_equal(rec_sha or "", expected_recurrent_sha256):
        return "RECURRENT_CHECKPOINT_MISMATCH"
    return None


def verify_3fsk_slot_frame(
    slot_bytes: bytes, *, expected_descriptor_sha256: str | None = None,
    expected_recurrent_sha256: str | None = None, has_hybrid_recurrent_layers: bool = False,
) -> dict[str, Any]:
    """Validate 3FSK alignment, CRC-32, zero padding, header schema & hybrid recurrent integrity."""
    if not isinstance(slot_bytes, (bytes, bytearray)):
        return {"ok": False, "reason": "INVALID_BUFFER_TYPE"}
    buf = bytes(slot_bytes)
    if len(buf) < BLOCK_ALIGN_BYTES or len(buf) % BLOCK_ALIGN_BYTES != 0:
        return {"ok": False, "reason": "UNALIGNED_SLOT_SIZE", "size_bytes": len(buf)}
    magic, version, header_len, payload_len, stored_crc, flags = struct.unpack_from(HEADER_FIXED_FMT, buf, 0)
    if magic != MAGIC_3FSK:
        return {"ok": False, "reason": "BAD_MAGIC"}
    if version != FORMAT_VERSION:
        return {"ok": False, "reason": "UNSUPPORTED_VERSION", "version": version}
    if flags & ~FLAG_RECURRENT_CHECKPOINT:
        return {"ok": False, "reason": "UNKNOWN_FLAGS", "flags": flags}
    header_end = HEADER_FIXED_SIZE + header_len
    payload_end = header_end + payload_len
    if payload_end > len(buf):
        return {"ok": False, "reason": "TRUNCATED_FRAME"}
    if any(b != 0 for b in buf[payload_end:]):
        return {"ok": False, "reason": "NONZERO_TRAILING_PADDING"}
    header_bytes, payload_bytes = buf[HEADER_FIXED_SIZE:header_end], buf[header_end:payload_end]
    actual_crc = compute_crc32(header_bytes + payload_bytes)
    if actual_crc != stored_crc:
        return {"ok": False, "reason": "CRC32_MISMATCH", "expected_crc": stored_crc, "actual_crc": actual_crc}
    header = _decode_slot_header(header_bytes)
    if header is None:
        return {"ok": False, "reason": "INVALID_HEADER_JSON"}
    schema_err = _validate_slot_header_schema(header)
    if schema_err is not None:
        return {"ok": False, "reason": schema_err}
    if expected_descriptor_sha256 is not None and not _sha_equal(header["descriptor_sha256"], expected_descriptor_sha256):
        return {"ok": False, "reason": "DESCRIPTOR_MISMATCH"}
    rec_err = _check_recurrent_metadata(
        header, flags, expected_recurrent_sha256=expected_recurrent_sha256, has_hybrid_recurrent_layers=has_hybrid_recurrent_layers,
    )
    if rec_err is not None:
        return {"ok": False, "reason": rec_err}
    return {
        "ok": True, "reason": "OK", "size_bytes": len(buf), "crc32": actual_crc,
        "token_count": header["token_count"], "token_sha256": header["token_sha256"],
        "descriptor_sha256": header["descriptor_sha256"], "recurrent_sha256": header.get("recurrent_sha256"),
    }


def _decode_slot_header(header_bytes: bytes) -> dict[str, Any] | None:
    try:
        obj = _strict_json_loads(header_bytes.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError, ValueError):
        return None
    return obj if isinstance(obj, dict) else None


def _is_quant_drift_codec(kv_quant_codec: Any) -> bool:
    if not isinstance(kv_quant_codec, str):
        return False
    tokens = [tok.lstrip("-") for tok in _CODEC_SPLIT_RE.split(kv_quant_codec.strip().lower()) if tok]
    return any(tok in _QUANT_DRIFT_CODECS for tok in tokens)


def verify_selector_healing_parity(
    *, cold_token_ids: Sequence[int], warm_token_ids: Sequence[int],
    cold_selectors: Sequence[str], warm_selectors: Sequence[str],
    kv_quant_codec: str = "f16", min_fidelity: float = MIN_SELECTOR_FIDELITY,
) -> dict[str, Any]:
    """Compare cold-prefill vs warm-NVMe-restore selector healing outputs."""
    if not _is_finite_num(min_fidelity) or not (0.0 <= float(min_fidelity) <= 1.0):
        return {"ok": False, "quarantined": False, "reason": "INVALID_MIN_FIDELITY"}
    cold_sha, warm_sha = compute_token_sha256(cold_token_ids), compute_token_sha256(warm_token_ids)
    norm_cold = [normalize_selector(s) for s in cold_selectors]
    norm_warm = [normalize_selector(s) for s in warm_selectors]
    total = max(len(norm_cold), len(norm_warm))
    fidelity = 1.0 if total == 0 else sum(1 for a, b in zip(norm_cold, norm_warm) if a == b) / total
    is_quant_drift = _is_quant_drift_codec(kv_quant_codec)
    token_exact = _sha_equal(cold_sha, warm_sha)
    selector_exact = norm_cold == norm_warm
    if fidelity < float(min_fidelity):
        reason = "KV_QUANT_DRIFT_QUARANTINED" if is_quant_drift else "SELECTOR_FIDELITY_BELOW_GATE"
        return {
            "ok": False, "quarantined": is_quant_drift, "reason": reason,
            "cold_token_sha256": cold_sha, "warm_token_sha256": warm_sha,
            "token_exact": token_exact, "selector_exact": selector_exact, "selector_fidelity": round(fidelity, 6),
        }
    if not token_exact:
        return {
            "ok": False, "quarantined": is_quant_drift, "reason": "TOKEN_SHA256_MISMATCH",
            "cold_token_sha256": cold_sha, "warm_token_sha256": warm_sha,
            "token_exact": False, "selector_exact": selector_exact, "selector_fidelity": round(fidelity, 6),
        }
    return {
        "ok": True, "quarantined": False, "reason": "OK",
        "cold_token_sha256": cold_sha, "warm_token_sha256": warm_sha,
        "token_exact": True, "selector_exact": selector_exact, "selector_fidelity": round(fidelity, 6),
    }


def _check_craq_read(idx: int, slot_id: str, version: int, state: Any, thread_id: Any, latest_clean: dict[str, int]) -> dict[str, Any] | None:
    if state != "CLEAN":
        return {"index": idx, "slot_id": slot_id, "thread_id": thread_id, "reason": "DIRTY_READ_OBSERVED"}
    committed = latest_clean.get(slot_id)
    if committed is None:
        return {"index": idx, "slot_id": slot_id, "thread_id": thread_id, "reason": "READ_BEFORE_COMMIT"}
    if version < committed:
        return {"index": idx, "slot_id": slot_id, "thread_id": thread_id, "reason": "STALE_VERSION_READ", "read_version": version, "committed_version": committed}
    if version > committed:
        return {"index": idx, "slot_id": slot_id, "thread_id": thread_id, "reason": "UNCOMMITTED_FUTURE_READ", "read_version": version, "committed_version": committed}
    return None


def _check_craq_commit(idx: int, slot_id: str, version: int, state: str, latest_clean: dict[str, int]) -> dict[str, Any] | None:
    prev = latest_clean.get(slot_id, -1)
    if state == "CLEAN":
        if version <= prev:
            return {"index": idx, "slot_id": slot_id, "reason": "NON_MONOTONIC_COMMIT"}
        latest_clean[slot_id] = version
        return None
    if version <= prev:
        return {"index": idx, "slot_id": slot_id, "reason": "STALE_DIRTY_COMMIT"}
    return None


def check_craq_versioned_reads(events: Sequence[dict[str, Any]]) -> dict[str, Any]:
    """Validate CRAQ clean/dirty versioned read consistency across parallel healing threads."""
    if not isinstance(events, Sequence) or isinstance(events, (str, bytes, bytearray)):
        return {"ok": False, "reason": "INVALID_EVENTS_TYPE", "violations": [{"reason": "INVALID_EVENTS_TYPE"}], "committed_slots": 0}
    latest_clean: dict[str, int] = {}
    violations: list[dict[str, Any]] = []
    for idx, ev in enumerate(events):
        if not isinstance(ev, dict):
            violations.append({"index": idx, "reason": "INVALID_EVENT_SCHEMA"})
            continue
        slot_id, op, version, state = ev.get("slot_id"), ev.get("op"), ev.get("version"), ev.get("state")
        if not isinstance(slot_id, str) or not slot_id or not _is_nonbool_int(version) or version < 0 or state not in _VALID_CRAQ_STATES:
            violations.append({"index": idx, "reason": "INVALID_EVENT_SCHEMA"})
            continue
        err = (
            _check_craq_commit(idx, slot_id, version, state, latest_clean)
            if op == "commit"
            else _check_craq_read(idx, slot_id, version, state, ev.get("thread_id", "unknown"), latest_clean)
            if op == "read"
            else {"index": idx, "slot_id": slot_id, "reason": "UNKNOWN_OP"}
        )
        if err is not None:
            violations.append(err)
    return {"ok": not violations, "reason": "OK" if not violations else violations[0]["reason"], "violations": violations, "committed_slots": len(latest_clean)}


def evaluate_nvme_crossover(
    *, prompt_tokens: int, cold_prefill_ms: float, warm_restore_ms: float,
    min_tokens: int = CROSSOVER_MIN_TOKENS, min_speedup: float = CROSSOVER_MIN_SPEEDUP,
) -> dict[str, Any]:
    """Verify warm NVMe restore clears the >= 5.0x speedup gate on >= 16,384-token prompts."""
    if not _is_nonbool_int(min_tokens) or min_tokens < 1 or not _is_finite_num(min_speedup) or float(min_speedup) <= 0.0:
        return {"ok": False, "reason": "INVALID_THRESHOLD", "speedup": 0.0}
    if not _is_nonbool_int(prompt_tokens) or prompt_tokens < 0:
        return {"ok": False, "reason": "INVALID_PROMPT_TOKENS", "speedup": 0.0}
    if not _is_finite_num(cold_prefill_ms) or not _is_finite_num(warm_restore_ms):
        return {"ok": False, "reason": "INVALID_TIMING", "speedup": 0.0}
    cold, warm = float(cold_prefill_ms), float(warm_restore_ms)
    if cold <= 0.0 or warm <= 0.0:
        return {"ok": False, "reason": "INVALID_TIMING", "speedup": 0.0}
    speedup = cold / warm
    if not math.isfinite(speedup):
        return {"ok": False, "reason": "INVALID_TIMING", "speedup": 0.0}
    if prompt_tokens < min_tokens:
        return {"ok": False, "reason": "SUB_CROSSOVER_SHORT_PROMPT", "prompt_tokens": prompt_tokens, "speedup": round(speedup, 4)}
    if speedup < float(min_speedup):
        return {"ok": False, "reason": "BELOW_SPEEDUP_GATE", "prompt_tokens": prompt_tokens, "speedup": round(speedup, 4), "required_speedup": float(min_speedup)}
    return {"ok": True, "reason": "OK", "prompt_tokens": prompt_tokens, "speedup": round(speedup, 4), "required_speedup": float(min_speedup)}


def evaluate_report(report: dict[str, Any]) -> dict[str, Any]:
    """Run all 3FSK oracle checks over a JSON report dictionary without allowing threshold overrides."""
    if not isinstance(report, dict) or not {"parity", "craq_events", "crossover"}.issubset(report):
        raise ValueError("Report must be an object with keys: parity, craq_events, crossover")
    raw_parity, raw_crossover = report["parity"], report["crossover"]
    if not isinstance(raw_parity, dict) or not set(raw_parity).issubset(_PARITY_REPORT_KEYS):
        raise ValueError("Report parity object contains unsupported keys or invalid type")
    if not isinstance(raw_crossover, dict) or not set(raw_crossover).issubset(_CROSSOVER_REPORT_KEYS):
        raise ValueError("Report crossover object contains unsupported keys or invalid type")
    parity = verify_selector_healing_parity(**raw_parity)
    craq = check_craq_versioned_reads(report["craq_events"])
    crossover = evaluate_nvme_crossover(**raw_crossover)
    return {"ok": bool(parity["ok"] and craq["ok"] and crossover["ok"]), "parity": parity, "craq": craq, "crossover": crossover}


def _read_regular_json(path: Path) -> dict[str, Any]:
    fd = os.open(str(path), os.O_RDONLY | _O_NOFOLLOW | _O_NONBLOCK | _O_CLOEXEC)
    close_fd = True
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode):
            raise OSError(errno.EINVAL, f"Refusing non-regular report file: {path}")
        if st.st_size > MAX_REPORT_BYTES:
            raise ValueError(f"Report exceeds {MAX_REPORT_BYTES} byte cap: {path}")
        close_fd = False
        with os.fdopen(fd, "rb") as handle:
            raw = handle.read(MAX_REPORT_BYTES + 1)
    finally:
        if close_fd:
            os.close(fd)
    if len(raw) > MAX_REPORT_BYTES:
        raise ValueError(f"Report exceeds {MAX_REPORT_BYTES} byte cap: {path}")
    data = _strict_json_loads(raw.decode("utf-8"))
    if not isinstance(data, dict):
        raise ValueError("Report JSON must be an object")
    return data


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--report", type=Path, required=True, help="Path to JSON oracle report")
    args = ap.parse_args(argv)
    try:
        result = evaluate_report(_read_regular_json(args.report))
    except (OSError, ValueError, KeyError, TypeError, json.JSONDecodeError) as exc:
        print(json.dumps({"ok": False, "reason": "INVALID_REPORT", "error": str(exc)}, sort_keys=True))
        return 2
    print(json.dumps(result, indent=2, sort_keys=True))
    return 0 if result["ok"] else 2


if __name__ == "__main__":
    raise SystemExit(main())
