#!/usr/bin/env python3
"""Pure-stdlib broadcast loudness, 4x true-peak, speech-BWE hiss-invariance, and CMX3600 EDL oracle (+0 Maven deps)."""
from __future__ import annotations

import math
import re
from typing import Any, Sequence

_EDL_EVENT_RE = re.compile(
    r"^(?P<num>\d{3})\s+\S+\s+\S+\s+C\s+"
    r"(?P<src_in>\d{2}:\d{2}:\d{2}:\d{2})\s+(?P<src_out>\d{2}:\d{2}:\d{2}:\d{2})\s+"
    r"(?P<rec_in>\d{2}:\d{2}:\d{2}:\d{2})\s+(?P<rec_out>\d{2}:\d{2}:\d{2}:\d{2})$"
)


def estimate_4x_true_peak_dbtp(samples: Sequence[float]) -> float:
    """Estimate inter-sample true peak using 4x cubic Hermite midpoint interpolation."""
    if not samples:
        return -96.0
    floats = [float(x) for x in samples]
    if any(not math.isfinite(x) for x in floats):
        raise ValueError("samples must contain only finite values")
    n = len(floats)
    max_abs = max(abs(x) for x in floats)
    for i in range(n - 1):
        xm1 = floats[i - 1] if i > 0 else floats[i]
        x0 = floats[i]
        x1 = floats[i + 1]
        x2 = floats[i + 2] if (i + 2) < n else x1
        c0 = x0
        c1 = 0.5 * (x1 - xm1)
        c2 = xm1 - 2.5 * x0 + 2.0 * x1 - 0.5 * x2
        c3 = 0.5 * (x2 - xm1) + 1.5 * (x0 - x1)
        for step in (0.25, 0.50, 0.75):
            val = abs(((c3 * step + c2) * step + c1) * step + c0)
            if val > max_abs:
                max_abs = val
    return 20.0 * math.log10(max(max_abs, 1e-9))


def assert_bwe_unvoiced_hiss_invariance(
    raw_unvoiced_highband_rms_db: float,
    processed_unvoiced_highband_rms_db: float,
    *,
    max_boost_db: float = 0.5,
) -> dict[str, Any]:
    """Verify Bandwidth Extension never synthesizes artificial >8 kHz hiss into silence/noise windows."""
    raw_db = float(raw_unvoiced_highband_rms_db)
    proc_db = float(processed_unvoiced_highband_rms_db)
    limit_db = float(max_boost_db)
    if not (math.isfinite(raw_db) and math.isfinite(proc_db) and math.isfinite(limit_db)):
        raise ValueError("dB inputs must be finite")
    if limit_db < 0.0:
        raise ValueError("max_boost_db must be non-negative")
    delta_db = proc_db - raw_db
    ok = delta_db <= limit_db
    return {
        "ok": ok,
        "highband_delta_db": round(delta_db, 3),
        "error_code": "" if ok else "BWE_UNVOICED_HISS_AMPLIFIED",
    }


def validate_cmx3600_edl_timeline(edl_text: str, *, fps: int = 30) -> dict[str, Any]:
    """Validate CMX3600 cut-event duration parity and timecode monotonicity."""
    if fps <= 0:
        raise ValueError(f"fps must be positive, got {fps}")

    def _to_frames(tc: str) -> int:
        hh, mm, ss, ff = (int(p) for p in tc.split(":"))
        if mm >= 60 or ss >= 60:
            raise ValueError(f"Invalid timecode component in {tc}")
        if ff >= fps:
            raise ValueError(f"Frame index {ff} >= fps {fps} in {tc}")
        return ((hh * 3600 + mm * 60 + ss) * fps) + ff

    events = 0
    prev_rec_out = 0
    prev_src_out = 0
    for raw_line in (edl_text or "").splitlines():
        line = raw_line.strip()
        m = _EDL_EVENT_RE.match(line)
        if not m:
            continue
        events += 1
        src_in = _to_frames(m.group("src_in"))
        src_out = _to_frames(m.group("src_out"))
        rec_in = _to_frames(m.group("rec_in"))
        rec_out = _to_frames(m.group("rec_out"))
        if src_out <= src_in or (rec_out - rec_in) != (src_out - src_in):
            return {"ok": False, "error_code": "EDL_DURATION_MISMATCH", "events": events}
        if rec_in != prev_rec_out or src_in < prev_src_out:
            return {"ok": False, "error_code": "EDL_NON_MONOTONIC_TIMECODE", "events": events}
        prev_rec_out = rec_out
        prev_src_out = src_out

    if events == 0:
        return {"ok": False, "error_code": "EDL_EMPTY", "events": 0}
    return {"ok": True, "events": events, "total_record_frames": prev_rec_out}
