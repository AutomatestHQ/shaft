#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Pure-stdlib CI & test-automation oracle for voice/dubbing media contracts in SHAFT.

Inspired by debpalash/omnivoice-gallery (5908cff, MIT scripts/verify_voice_audio.py)
and VoiceStudio v0.6.3 regressions (#4944 TTFA streaming & quiet-speech RMS floor,
dubbing multi-speaker timestamp monotonicity, and sys.modules world-purge isolation).
Zero Maven runtime dependencies (+0 pom.xml changes).
"""
from __future__ import annotations

import argparse
import ast
import hashlib
import hmac
import json
import math
import struct
import sys
from typing import Any, Mapping, Sequence

MAX_REFERENCE_CLIP_S = 75.0
MIN_QUIET_SPEECH_RMS_DBFS = -52.0
MAX_STREAM_FIRST_AUDIO_CHARS = 240
MAX_STREAM_TTFA_MS = 1500.0
_HAZARD_ROOT_PACKAGES = frozenset({"core", "services"})


def _is_finite_real(val: Any) -> bool:
    if not isinstance(val, (int, float)) or isinstance(val, bool):
        return False
    try:
        return math.isfinite(float(val))
    except OverflowError:
        return False


def _parse_riff_chunks(wav_bytes: bytes) -> tuple[bytes | None, bytes | None, list[str]]:
    errors: list[str] = []
    fmt_chunk: bytes | None = None
    data_chunk: bytes | None = None
    pos, total = 12, len(wav_bytes)
    while pos + 8 <= total:
        chunk_id = wav_bytes[pos : pos + 4]
        (chunk_size,) = struct.unpack_from("<I", wav_bytes, pos + 4)
        payload_start = pos + 8
        payload_end = payload_start + chunk_size
        if payload_end > total:
            errors.append("TRUNCATED_DATA_CHUNK" if chunk_id == b"data" else "TRUNCATED_RIFF_CHUNK")
            if chunk_id == b"data":
                data_chunk = wav_bytes[payload_start:total]
            break
        if chunk_id == b"fmt " and fmt_chunk is None:
            fmt_chunk = wav_bytes[payload_start:payload_end]
        elif chunk_id == b"data" and data_chunk is None:
            data_chunk = wav_bytes[payload_start:payload_end]
        pad = chunk_size & 1
        if pad and payload_end == total:
            errors.append("MISSING_RIFF_PAD_BYTE")
        pos = payload_end + pad
    return fmt_chunk, data_chunk, errors


def _measure_rms_dbfs(pcm: bytes) -> float:
    n_samples = len(pcm) // 2
    if n_samples == 0:
        return -120.0
    samples = struct.unpack(f"<{n_samples}h", pcm[: n_samples * 2])
    mean_sq = sum(s * s for s in samples) / float(n_samples)
    return 20.0 * math.log10(math.sqrt(mean_sq) / 32768.0) if mean_sq > 0 else -120.0


def verify_pcm16_wav_fixture(
    wav_bytes: bytes, *, expected_sha256: str | None = None,
    min_duration_s: float = 0.25, max_duration_s: float = MAX_REFERENCE_CLIP_S,
    require_non_silent_speech: bool = True,
) -> dict[str, Any]:
    """Validate RIFF PCM16 WAV integrity, SHA-256 pin, decoded length & quiet-speech RMS."""
    errors: list[str] = []
    if not _is_finite_real(min_duration_s) or not _is_finite_real(max_duration_s) or not (0.0 <= float(min_duration_s) <= float(max_duration_s)):
        return {"ok": False, "errors": ["INVALID_DURATION_BOUNDS"]}
    actual_sha = hashlib.sha256(wav_bytes).hexdigest()
    if expected_sha256 is not None:
        exp = expected_sha256.strip().lower() if isinstance(expected_sha256, str) else ""
        if not exp.isascii() or not hmac.compare_digest(actual_sha, exp):
            errors.append("SHA256_MISMATCH")
    if len(wav_bytes) < 44 or wav_bytes[:4] != b"RIFF" or wav_bytes[8:12] != b"WAVE":
        return {"ok": False, "errors": [*errors, "INVALID_RIFF_HEADER"]}
    (riff_size,) = struct.unpack_from("<I", wav_bytes, 4)
    if riff_size != len(wav_bytes) - 8:
        errors.append("INVALID_RIFF_SIZE")

    fmt_chunk, pcm, chunk_errors = _parse_riff_chunks(wav_bytes)
    errors.extend(chunk_errors)
    if fmt_chunk is None or len(fmt_chunk) < 16:
        return {"ok": False, "errors": [*errors, "MISSING_FMT_CHUNK"]}

    audio_fmt, channels, sample_rate, byte_rate, block_align, bits = struct.unpack_from("<HHIIHH", fmt_chunk, 0)
    expected_block_align = channels * (bits // 8)
    expected_byte_rate = sample_rate * expected_block_align
    if (
        audio_fmt != 1 or bits != 16 or channels < 1 or sample_rate < 8000
        or block_align != expected_block_align or byte_rate <= 0 or byte_rate != expected_byte_rate
    ):
        return {"ok": False, "errors": [*errors, "UNSUPPORTED_PCM_FORMAT"]}
    if pcm is None:
        return {"ok": False, "errors": [*errors, "MISSING_DATA_CHUNK"]}
    if len(pcm) % block_align != 0:
        errors.append("UNALIGNED_PCM_DATA")

    duration_s = len(pcm) / float(byte_rate)
    if duration_s < float(min_duration_s) or duration_s > float(max_duration_s):
        errors.append("DURATION_OUT_OF_BOUNDS")

    rms_dbfs = _measure_rms_dbfs(pcm)
    if require_non_silent_speech and rms_dbfs < MIN_QUIET_SPEECH_RMS_DBFS:
        errors.append("SILENT_OR_DROPPED_QUIET_SPEECH")

    return {
        "ok": not errors, "channels": channels, "sample_rate_hz": sample_rate,
        "duration_s": round(duration_s, 3), "rms_dbfs": round(rms_dbfs, 2), "errors": errors,
    }


def _validate_segment(
    idx: int, seg: Any, prev_start: float, max_end_by_speaker: dict[str, float], errors: list[str],
) -> float:
    if not isinstance(seg, Mapping) or "start_s" not in seg or "end_s" not in seg:
        errors.append(f"INVALID_SEGMENT_SCHEMA:{idx}")
        return prev_start
    raw_speaker = seg.get("speaker_id")
    if isinstance(raw_speaker, bool):
        errors.append(f"INVALID_SEGMENT_SCHEMA:{idx}")
        return prev_start
    raw_start, raw_end = seg["start_s"], seg["end_s"]
    if not _is_finite_real(raw_start) or not _is_finite_real(raw_end):
        errors.append(f"INVALID_SEGMENT_SPAN:{idx}")
        return prev_start
    start_s, end_s = float(raw_start), float(raw_end)
    if start_s < 0 or end_s <= start_s:
        errors.append(f"INVALID_SEGMENT_SPAN:{idx}")
        return prev_start
    speaker = "default" if raw_speaker is None or raw_speaker == "" else str(raw_speaker)
    if start_s < prev_start:
        errors.append(f"NON_MONOTONIC_TIMELINE:{idx}")
    if speaker in max_end_by_speaker and start_s < max_end_by_speaker[speaker] - 1e-6:
        errors.append(f"SPEAKER_SELF_OVERLAP:{speaker}:{idx}")
    max_end_by_speaker[speaker] = max(max_end_by_speaker.get(speaker, end_s), end_s)
    return start_s


def verify_dub_timeline_and_ttfa(
    segments: Sequence[Mapping[str, Any]], *, stream_first_chunk_chars: int = 120, stream_ttfa_ms: float = 420.0,
) -> dict[str, Any]:
    """Assert dubbing segment monotonicity, per-speaker non-overlap & streaming TTFA (#4944)."""
    errors: list[str] = []
    if not isinstance(stream_first_chunk_chars, int) or isinstance(stream_first_chunk_chars, bool) or stream_first_chunk_chars < 0:
        errors.append("INVALID_STREAM_CHUNK_CHARS")
    elif stream_first_chunk_chars > MAX_STREAM_FIRST_AUDIO_CHARS:
        errors.append("STREAM_FIRST_CHUNK_EXCEEDS_SENTENCE_WINDOW_4944")

    if not _is_finite_real(stream_ttfa_ms) or float(stream_ttfa_ms) <= 0 or float(stream_ttfa_ms) > MAX_STREAM_TTFA_MS:
        errors.append("STREAM_TTFA_SLA_BREACHED")

    max_end_by_speaker: dict[str, float] = {}
    prev_start = -1.0
    for idx, seg in enumerate(segments):
        prev_start = _validate_segment(idx, seg, prev_start, max_end_by_speaker, errors)
    return {"ok": not errors, "segment_count": len(segments), "errors": errors}


def _dynamic_import_target(node: ast.Call) -> str | None:
    is_dynamic = (
        (isinstance(node.func, ast.Name) and node.func.id in {"__import__", "import_module"})
        or (isinstance(node.func, ast.Attribute) and node.func.attr in {"import_module", "__import__"})
    )
    if not is_dynamic:
        return None
    target_node = node.args[0] if node.args else next((kw.value for kw in node.keywords if kw.arg == "name"), None)
    if isinstance(target_node, ast.Constant) and isinstance(target_node.value, str):
        return target_node.value.lstrip(".")
    return None


def _is_hazard_import_node(node: ast.AST) -> bool:
    if isinstance(node, ast.ImportFrom):
        if node.module:
            return node.module.split(".", 1)[0] in _HAZARD_ROOT_PACKAGES
        return any(alias.name.split(".", 1)[0] in _HAZARD_ROOT_PACKAGES for alias in node.names)
    if isinstance(node, ast.Import):
        return any(alias.name.split(".", 1)[0] in _HAZARD_ROOT_PACKAGES for alias in node.names)
    if isinstance(node, ast.Call):
        target = _dynamic_import_target(node)
        return target is not None and target.split(".", 1)[0] in _HAZARD_ROOT_PACKAGES
    return False


def _collect_func_hazard_lines(node: ast.AST, in_func: bool, hazards: set[int]) -> None:
    next_in_func = in_func or isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda))
    if in_func and _is_hazard_import_node(node):
        hazards.add(node.lineno)
    for child in ast.iter_child_nodes(node):
        _collect_func_hazard_lines(child, next_in_func, hazards)


def detect_calltime_sysmodules_binding_hazard(python_source: str) -> dict[str, Any]:
    """Flag call-time `core`/`services` imports inside functions (static, relative, or dynamic)."""
    try:
        tree = ast.parse(python_source)
    except SyntaxError as exc:
        return {"ok": False, "calltime_import_lines": [], "error": f"SYNTAX_ERROR:{exc.lineno}"}
    hazards: set[int] = set()
    _collect_func_hazard_lines(tree, False, hazards)
    ordered = sorted(hazards)
    return {"ok": not ordered, "calltime_import_lines": ordered}


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="SHAFT voice & dubbing contract oracle.")
    ap.add_argument("--timeline-json", help="JSON dict for verify_dub_timeline_and_ttfa")
    args = ap.parse_args(argv)
    if not args.timeline_json:
        ap.error("pass --timeline-json")
        return 2
    try:
        payload = json.loads(args.timeline_json)
        if not isinstance(payload, dict):
            raise ValueError("INVALID_TIMELINE_PAYLOAD")
        res = verify_dub_timeline_and_ttfa(**payload)
    except (json.JSONDecodeError, TypeError, ValueError) as exc:
        print(json.dumps({"ok": False, "errors": [str(exc)]}, sort_keys=True))
        return 1
    print(json.dumps(res, sort_keys=True))
    return 0 if res["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
