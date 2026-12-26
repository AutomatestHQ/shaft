#!/usr/bin/env python3
"""Pure-stdlib animation-map.json Timeline Linter, FFmpeg Static Prover & Failure-Document Oracle (+0 Maven deps).

Clean-room verification oracle inspired by:
  - HyperFrames v0.10.70..v0.10.72 animation-map.json flags (dead-zone >1.0s, paced-fast <0.2s, paced-slow >2.0s,
    offscreen, collision, data-track-kind="captions" exemption, lazy-img & nondeterminism blocks)
  - kajisho5/ffmpeg-skill v5.0.0..v5.1.0 `prove` pre-execution contract & IEEE-754 9007199254740s millisecond cap
    + structured failure document (`kind: input | internal | output`)
"""
from __future__ import annotations

from html.parser import HTMLParser
import math
import re
from typing import Any, Mapping, Sequence

IEEE754_MS_SAFE_MAX_SECONDS: float = 9_007_199_254_740.0
MIN_SAFE_FPS: float = 0.5
MAX_SAFE_FPS: float = 240.0

_GSAP_TIMELINE_RE = re.compile(r"\bgsap\.timeline\s*\(")
_PAUSED_PROP_RE = re.compile(r"\bpaused\s*:\s*(true|false)\b")


class _LazyImgParser(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.has_lazy_img = False
        self._in_script = False
        self.has_script_tag = False
        self.scripts: list[str] = []

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        t = tag.lower()
        if t == "img":
            for k, v in attrs:
                if k.lower() == "loading" and (v or "").strip().lower() == "lazy":
                    self.has_lazy_img = True
                    return
        elif t == "script":
            self._in_script = True
            self.has_script_tag = True

    def handle_startendtag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        self.handle_starttag(tag, attrs)
        if tag.lower() == "script":
            self._in_script = False

    def handle_endtag(self, tag: str) -> None:
        if tag.lower() == "script":
            self._in_script = False

    def handle_data(self, data: str) -> None:
        if self._in_script:
            self.scripts.append(data)


def _strip_js_comments_and_strings(code: str) -> str:
    """Linear O(N) stripper for JS comments and quoted/template strings (no ReDoS)."""
    out: list[str] = []
    i = 0
    n = len(code)
    while i < n:
        ch = code[i]
        nxt = code[i + 1] if i + 1 < n else ""
        if ch == "/" and nxt == "/":
            nl = code.find("\n", i + 2)
            out.append("\n")
            i = n if nl < 0 else nl + 1
        elif ch == "/" and nxt == "*":
            end = code.find("*/", i + 2)
            out.append(" ")
            i = n if end < 0 else end + 2
        elif ch in ("'", '"', "`"):
            quote = ch
            i += 1
            while i < n:
                cur = code[i]
                if cur == "\\":
                    i += 2
                    continue
                if cur == quote:
                    i += 1
                    break
                i += 1
            out.append(" ")
        else:
            out.append(ch)
            i += 1
    return "".join(out)


def _top_level_options_slice(args: str) -> str | None:
    """Return top-level key:value text from the first options object `{...}` inside args."""
    start = args.find("{")
    if start < 0:
        return None
    depth = 0
    top: list[str] = []
    for ch in args[start:]:
        if ch == "{":
            depth += 1
            if depth == 1:
                continue
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return "".join(top)
            continue
        if depth == 1:
            top.append(ch)
    return None


def _all_gsap_timelines_paused(stripped_js: str) -> bool:
    matches = list(_GSAP_TIMELINE_RE.finditer(stripped_js))
    if not matches:
        return False
    for m in matches:
        pos = m.end()
        depth = 1
        while pos < len(stripped_js) and depth > 0:
            ch = stripped_js[pos]
            if ch == "(":
                depth += 1
            elif ch == ")":
                depth -= 1
            pos += 1
        if depth != 0:
            return False
        opts = _top_level_options_slice(stripped_js[m.end() : pos - 1])
        if opts is None:
            return False
        paused_vals = _PAUSED_PROP_RE.findall(opts)
        if not paused_vals or paused_vals[-1] != "true":
            return False
    return True


def _finite_number(val: Any) -> float | None:
    if isinstance(val, bool) or not isinstance(val, (int, float)):
        return None
    try:
        fval = float(val)
    except OverflowError:
        return None
    return fval if math.isfinite(fval) else None


def lint_html_timeline_determinism(html_and_js: str) -> dict[str, Any]:
    """Audit HTML/GSAP/Remotion composition source for deterministic frame-capture invariants."""
    src = html_and_js or ""
    errors: list[str] = []

    parser = _LazyImgParser()
    parser.feed(src)
    parser.close()
    if parser.has_lazy_img:
        errors.append("LAZY_IMG_BLOCKS_VIDEO_CAPTURE")

    js_src = "\n".join(parser.scripts) if parser.has_script_tag else src
    stripped_js = _strip_js_comments_and_strings(js_src)
    if re.search(r"Math\.random\s*\(", stripped_js):
        errors.append("NONDETERMINISTIC_MATH_RANDOM")
    if re.search(r"Date\.now\s*\(", stripped_js):
        errors.append("NONDETERMINISTIC_WALL_CLOCK")
    if re.search(r"repeat\s*:\s*-1\b", stripped_js):
        errors.append("INFINITE_REPEAT_BREAKS_CAPTURE")
    if not _all_gsap_timelines_paused(stripped_js):
        errors.append("TIMELINE_NOT_STARTED_PAUSED")
    return {"ok": len(errors) == 0, "errors": errors}


def _filter_valid_tweens(
    tweens: Sequence[Mapping[str, Any]],
    dur_total: float,
    flags: list[dict[str, Any]],
) -> list[tuple[float, float, Mapping[str, Any]]]:
    valid: list[tuple[float, float, Mapping[str, Any]]] = []
    for tw in tweens:
        tid = str(tw.get("id") or "tween")
        s = _finite_number(tw.get("start_sec"))
        e = _finite_number(tw.get("end_sec"))
        if s is None or e is None or s < 0.0 or e < s or e > dur_total + 1e-6:
            flags.append({"flag": "invalid-range", "id": tid})
            continue
        valid.append((s, e, tw))
    valid.sort(key=lambda item: item[0])
    return valid


def _is_bbox_in_bounds(bbox: Mapping[str, Any], cw: float, ch: float) -> bool:
    x = _finite_number(bbox.get("x"))
    y = _finite_number(bbox.get("y"))
    w = _finite_number(bbox.get("w"))
    h = _finite_number(bbox.get("h"))
    if x is None or y is None or w is None or h is None:
        return False
    return w > 0 and h > 0 and x >= 0 and y >= 0 and (x + w) <= cw and (y + h) <= ch


def _append_pacing_flag(tid: str, dur: float, track_kind: str, flags: list[dict[str, Any]]) -> None:
    if track_kind == "captions":
        return
    if dur < 0.2 - 1e-6:
        flags.append({"flag": "paced-fast", "id": tid, "duration_sec": dur})
    elif dur > 2.0 + 1e-6:
        flags.append({"flag": "paced-slow", "id": tid, "duration_sec": dur})


def _append_collisions(
    visual_tweens: Sequence[tuple[float, float, Mapping[str, Any]]],
    flags: list[dict[str, Any]],
) -> None:
    for i in range(len(visual_tweens)):
        _, a_end, a = visual_tweens[i]
        for j in range(i + 1, len(visual_tweens)):
            b_start, _, b = visual_tweens[j]
            if b_start >= a_end:
                break
            if _boxes_overlap(a["bbox"], b["bbox"]):
                flags.append({"flag": "collision", "ids": [str(a.get("id")), str(b.get("id"))]})


def audit_animation_map(
    *,
    composition_width: int,
    composition_height: int,
    duration_sec: float,
    tweens: Sequence[Mapping[str, Any]],
) -> dict[str, Any]:
    """Detect dead zones (>1.0s), micro/slow pacing (<0.2s / >2.0s), offscreen boxes, and non-caption collisions."""
    flags: list[dict[str, Any]] = []
    cw = _finite_number(composition_width)
    ch = _finite_number(composition_height)
    if cw is None or ch is None or cw <= 0.0 or ch <= 0.0:
        flags.append({"flag": "invalid-canvas", "width": composition_width, "height": composition_height})
        return {"ok": False, "flag_count": len(flags), "flags": flags}

    dur_total = _finite_number(duration_sec)
    if dur_total is None or dur_total < 0.0:
        flags.append({"flag": "invalid-duration", "duration_sec": duration_sec})
        return {"ok": False, "flag_count": len(flags), "flags": flags}

    cursor = 0.0
    valid_visual_tweens: list[tuple[float, float, Mapping[str, Any]]] = []
    for s, e, tw in _filter_valid_tweens(tweens, dur_total, flags):
        tid = str(tw.get("id") or "tween")
        track_kind = str(tw.get("track_kind") or "visual").strip().lower()
        if s - cursor > 1.0 + 1e-6:
            flags.append({"flag": "dead-zone", "start_sec": round(cursor, 3), "end_sec": round(s, 3)})
        cursor = max(cursor, e)
        _append_pacing_flag(tid, round(e - s, 4), track_kind, flags)
        bbox = tw.get("bbox")
        if isinstance(bbox, Mapping):
            if not _is_bbox_in_bounds(bbox, cw, ch):
                flags.append({"flag": "offscreen", "id": tid})
            elif track_kind != "captions":
                valid_visual_tweens.append((s, e, tw))

    if dur_total - cursor > 1.0 + 1e-6:
        flags.append({"flag": "dead-zone", "start_sec": round(cursor, 3), "end_sec": round(dur_total, 3)})
    _append_collisions(valid_visual_tweens, flags)
    return {"ok": len(flags) == 0, "flag_count": len(flags), "flags": flags}


def _boxes_overlap(a: Mapping[str, Any], b: Mapping[str, Any]) -> bool:
    ax1, ay1 = float(a["x"]), float(a["y"])
    ax2, ay2 = ax1 + float(a["w"]), ay1 + float(a["h"])
    bx1, by1 = float(b["x"]), float(b["y"])
    bx2, by2 = bx1 + float(b["w"]), by1 + float(b["h"])
    return (ax1 < bx2) and (ax2 > bx1) and (ay1 < by2) and (ay2 > by1)


def _parse_ffmpeg_times(plan: Mapping[str, Any]) -> tuple[dict[str, float], dict[str, Any] | None]:
    times: dict[str, float] = {}
    for key in ("start_sec", "end_sec", "duration_sec"):
        if key not in plan:
            continue
        raw = plan[key]
        if raw == "" or isinstance(raw, bool) or not isinstance(raw, (int, float)):
            return {}, _failure_doc("input", "EMPTY_OR_NONNUMERIC_TIME", f"{key}={raw!r}")
        fval = _finite_number(raw)
        if fval is None or fval < 0.0 or fval > IEEE754_MS_SAFE_MAX_SECONDS:
            return {}, _failure_doc("input", "TIME_OUT_OF_IEEE754_MS_BOUNDS", f"{key}={raw!r}")
        times[key] = fval
    return times, None


def _validate_time_relationships(times: Mapping[str, float]) -> dict[str, Any] | None:
    has_start, has_end, has_dur = "start_sec" in times, "end_sec" in times, "duration_sec" in times
    if has_start and has_end and times["end_sec"] <= times["start_sec"]:
        return _failure_doc(
            "input",
            "INVALID_TIME_RANGE",
            f"end_sec={times['end_sec']!r} must be > start_sec={times['start_sec']!r}",
        )
    if has_end and not has_start and times["end_sec"] <= 0.0:
        return _failure_doc("input", "INVALID_TIME_RANGE", f"end_sec={times['end_sec']!r} must be > 0")
    if has_start and has_dur and times["start_sec"] > IEEE754_MS_SAFE_MAX_SECONDS - times["duration_sec"]:
        return _failure_doc(
            "input",
            "TIME_OUT_OF_IEEE754_MS_BOUNDS",
            f"start_sec + duration_sec exceeds {IEEE754_MS_SAFE_MAX_SECONDS}",
        )
    if has_end and has_dur and not has_start:
        if times["duration_sec"] > times["end_sec"] + max(0.001, math.ulp(times["end_sec"])):
            return _failure_doc("input", "INVALID_TIME_RANGE", "duration_sec exceeds end_sec")
    if has_start and has_end and has_dur:
        tol = max(0.001, math.ulp(max(times["start_sec"], times["end_sec"])))
        if abs((times["end_sec"] - times["start_sec"]) - times["duration_sec"]) > tol:
            return _failure_doc("input", "INVALID_TIME_RANGE", "end_sec - start_sec does not match duration_sec")
    return None


def _validate_effective_duration(times: Mapping[str, float], fps: float) -> dict[str, Any] | None:
    effective = times.get("duration_sec")
    if effective is None and "end_sec" in times:
        effective = times["end_sec"] - times.get("start_sec", 0.0)
    if effective is None:
        return None
    if effective < 0.001:
        return _failure_doc("input", "SUB_MILLISECOND_DURATION", "duration_sec < 0.001 holds zero frames")
    if effective * fps < 1.0 - 1e-9:
        return _failure_doc("input", "SUB_FRAME_DURATION", f"duration_sec={effective} * fps={fps} < 1 frame")
    return None


def _is_even_positive_int(val: Any) -> bool:
    return not isinstance(val, bool) and isinstance(val, int) and val > 0 and (val % 2) == 0


def prove_ffmpeg_edit_contract(plan: Mapping[str, Any]) -> dict[str, Any]:
    """Pre-prove an FFmpeg edit plan before touching disk; emit structured failure docs on invalid bounds."""
    fps = _finite_number(plan.get("fps"))
    if fps is None or fps < MIN_SAFE_FPS or fps > MAX_SAFE_FPS:
        return _failure_doc(
            "input",
            "FPS_BELOW_SAFE_FLOOR",
            f"fps={plan.get('fps')!r} must be finite in [{MIN_SAFE_FPS}, {MAX_SAFE_FPS}]",
        )
    times, err = _parse_ffmpeg_times(plan)
    if err is None:
        err = _validate_time_relationships(times)
    if err is None:
        err = _validate_effective_duration(times, fps)
    if err is not None:
        return err

    raw_width = plan.get("width", 1080)
    raw_height = plan.get("height", 1920)
    if not _is_even_positive_int(raw_width) or not _is_even_positive_int(raw_height):
        return _failure_doc("input", "ODD_OR_ZERO_FRAME_DIMENSIONS", f"{raw_width!r}x{raw_height!r} invalid for yuv420p")

    return {
        "ok": True,
        "proven_output": {
            "width": raw_width,
            "height": raw_height,
            "fps": fps,
            "pix_fmt": "yuv420p",
            "single_pass_fused": True,
        },
    }


def _failure_doc(kind: str, code: str, detail: str, left_on_disk: Sequence[str] = ()) -> dict[str, Any]:
    return {
        "ok": False,
        "kind": kind,
        "code": code,
        "detail": detail,
        "left_on_disk": list(left_on_disk),
    }
