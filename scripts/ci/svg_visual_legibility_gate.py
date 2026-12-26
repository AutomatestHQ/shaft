#!/usr/bin/env python3
"""Deterministic SVG visual legibility, clipping, occlusion & contrast gate (stdlib-only).

Clean-room CI & Allure/ExecutionSummaryReport asset validator inspired by
antialgorithm's check.py without LGPL-3.0 cairosvg or raster native dependencies.
Also provides ContrastiveSeedLedger for anti-mode-collapse exploratory test data.
"""

from __future__ import annotations

import argparse
import colorsys
import contextlib
import errno
import importlib.util
import json
import math
import os
import re
import secrets
import stat
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterator, Sequence

try:
    import fcntl
except ImportError:  # pragma: no cover - Windows fallback
    fcntl = None  # type: ignore[assignment]


def _load_accessibility_gates():
    spec = importlib.util.spec_from_file_location(
        "accessibility_quality_gates",
        Path(__file__).with_name("accessibility_quality_gates.py"),
    )
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


_AQG = _load_accessibility_gates()

SVG_MAX_BYTES_DEFAULT = 200 * 1024  # 200 KB
MAX_LEDGER_BYTES = 16 * 1024 * 1024  # 16 MiB
DEFAULT_MIN_TEXT_RATIO = 0.6

# Caliber v2.0 SHAFT pure two-tone brand accents (#00335C, #005596) + neutral canvas/ink/keyline tokens
# (stricter allowlist companion to CaliberBrandAssetsContractTest.java). Strictly forbids Garnet (#C4162A) & Titanium (#526378).
SHAFT_2TONE_ALLOWED = frozenset({"#00335C", "#005596", "#FFFFFF", "#0F172A", "#CBD5E1", "#181D27", "#334155", "#F8FAFC"})
VALID_BRAND_PROFILES = frozenset({"shaft-2tone", "chaos-strict"})
GARNET_HEX = "#C4162A"
TITANIUM_HEX = "#526378"

HEX_RE = re.compile(r"#([0-9a-fA-F]{8}|[0-9a-fA-F]{6}|[0-9a-fA-F]{4}|[0-9a-fA-F]{3})(?![0-9a-fA-F])")
RGB_RE = re.compile(r"^rgba?\(([^()]+)\)$", re.IGNORECASE)
HSL_RE = re.compile(r"^hsla?\(([^()]+)\)$", re.IGNORECASE)
DTD_RE = re.compile(r"<!\s*(?:doctype|entity)\b", re.IGNORECASE)
UNSAFE_PI_RE = re.compile(r"<\?(?!xml(?:\s|$))", re.IGNORECASE)
NUM_RE = re.compile(r"[-+]?(?:\d*\.\d+|\d+\.?)(?:[eE][-+]?\d+)?")
CTRL_WS_RE = re.compile(r"[\x00-\x20\x7f]+")
CSS_COMMENT_RE = re.compile(r"/\*[\s\S]*?\*/")
CSS_CONT_RE = re.compile(r"\\(?:\r\n|\n|\r|\f)")
CSS_ESCAPE_RE = re.compile(r"\\([0-9a-fA-F]{1,6})(?:\r\n|[ \t\r\n\f])?|\\(.)", re.DOTALL)
CSS_URL_RE = re.compile(r"url\s*\(\s*(?:'([^']*)'|\"([^\"]*)\"|([^)]*))\s*\)", re.IGNORECASE)
CSS_IMPORTANT_RE = re.compile(r"\s*!important\s*$", re.IGNORECASE)
CSS_AT_BANNED_RE = re.compile(r"@(?:import|charset)\b|expression\s*\(", re.IGNORECASE)
EMBED_COLOR_FUNC_RE = re.compile(r"(?:rgba?|hsla?)\([^()]+\)", re.IGNORECASE)
UNSAFE_TAG_RE = re.compile(r"^(script|foreignObject|iframe|embed|object|handler)$", re.IGNORECASE)
ANIM_TAG_RE = re.compile(r"^(set|animate|animateTransform|animateMotion)$", re.IGNORECASE)
UNSAFE_ATTR_RE = re.compile(r"^on[a-z]+$", re.IGNORECASE)
SAFE_RASTER_DATA_URI_RE = re.compile(r"^data:image/(?:png|jpeg|webp);base64,", re.IGNORECASE)

_O_NOFOLLOW = getattr(os, "O_NOFOLLOW", 0)
_O_NONBLOCK = getattr(os, "O_NONBLOCK", 0)
_O_CLOEXEC = getattr(os, "O_CLOEXEC", 0)
_O_DIRECTORY = getattr(os, "O_DIRECTORY", 0)
_URI_ATTRS = frozenset({"href", "src", "action", "formaction", "data", "poster", "background"})
_PAINT_PROPS = frozenset(
    {"fill", "stroke", "stop-color", "flood-color", "lighting-color", "color", "solid-color", "background", "background-color", "border-color", "bgcolor"}
)
_PAINT_KEYWORDS = frozenset({"none", "transparent", "currentcolor", "inherit", "initial", "unset"})
_SHAPE_TAGS = frozenset({"rect", "circle", "ellipse", "line", "polyline", "polygon"})
_OPAQUE_SHAPE_TAGS = frozenset({"rect", "circle", "ellipse"})

DEFAULT_CLICHES = frozenset(
    {
        "jane doe", "john doe", "test@example.com", "user@example.com",
        "acme corp", "acme inc", "foo bar", "lorem ipsum",
    }
)


@dataclass(frozen=True)
class GateFinding:
    code: str
    severity: str
    message: str


@dataclass
class GateReport:
    path: str
    byte_size: int
    findings: list[GateFinding] = field(default_factory=list)

    @property
    def ok(self) -> bool:
        return not any(f.severity == "ERROR" for f in self.findings)


def _local_tag(el: ET.Element) -> str:
    return el.tag.split("}", 1)[-1]


def _decode_css(raw: str) -> str:
    no_comments = CSS_COMMENT_RE.sub("", raw)
    no_cont = CSS_CONT_RE.sub("", no_comments)

    def _replace_escape(m: re.Match[str]) -> str:
        hex_code = m.group(1)
        if hex_code is not None:
            cp = int(hex_code, 16)
            return chr(cp) if 0 < cp <= 0x10FFFF else ""
        ch = m.group(2) or ""
        return "" if ch in ("\n", "\r", "\f", "\x00") else ch

    return CSS_ESCAPE_RE.sub(_replace_escape, no_cont).replace("\x00", "")


def _style_value(el: ET.Element, prop: str) -> str | None:
    val = el.get(prop)
    raw_style = _decode_css(el.get("style") or "")
    for decl in raw_style.split(";"):
        k, sep, v = decl.partition(":")
        if sep and k.strip().lower() == prop.lower():
            val = v.strip()
    return val


def _is_unsafe_uri(raw: str) -> bool:
    compact = CTRL_WS_RE.sub("", raw)
    if not compact or compact.startswith("#"):
        return False
    if SAFE_RASTER_DATA_URI_RE.match(compact):
        return False
    return bool(re.match(r"^[a-zA-Z][a-zA-Z0-9+.\-]*:", compact))


def _split_top_level_commas(text: str) -> list[str]:
    parts, buf, depth = [], [], 0
    for ch in text:
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth = max(0, depth - 1)
        if ch == "," and depth == 0:
            parts.append("".join(buf).strip())
            buf = []
        else:
            buf.append(ch)
    parts.append("".join(buf).strip())
    return parts


def _parse_alpha(raw: str) -> float | None:
    s = raw.strip()
    val = _parse_float(s)
    if val is None:
        return None
    if s.endswith("%"):
        val /= 100.0
    return max(0.0, min(1.0, val))


def _parse_rgb_func(raw: str) -> tuple[str, float] | None:
    m = RGB_RE.match(raw)
    if not m:
        return None
    body = m.group(1).replace("/", " ")
    tokens = [t for t in re.split(r"[\s,]+", body.strip()) if t]
    if len(tokens) not in (3, 4):
        return None
    channels: list[int] = []
    for tok in tokens[:3]:
        v = _parse_float(tok)
        if v is None:
            return None
        c = v * 2.55 if tok.endswith("%") else v
        channels.append(max(0, min(255, int(round(c)))))
    alpha = _parse_alpha(tokens[3]) if len(tokens) == 4 else 1.0
    if alpha is None:
        return None
    return (f"#{channels[0]:02X}{channels[1]:02X}{channels[2]:02X}", alpha)


def _parse_hsl_func(raw: str) -> tuple[str, float] | None:
    m = HSL_RE.match(raw)
    if not m:
        return None
    body = m.group(1).replace("/", " ")
    tokens = [t for t in re.split(r"[\s,]+", body.strip()) if t]
    if len(tokens) not in (3, 4):
        return None
    h, s, l = _parse_float(tokens[0]), _parse_float(tokens[1]), _parse_float(tokens[2])
    if h is None or s is None or l is None:
        return None
    r, g, b = colorsys.hls_to_rgb((h % 360.0) / 360.0, max(0.0, min(1.0, l / 100.0)), max(0.0, min(1.0, s / 100.0)))
    alpha = _parse_alpha(tokens[3]) if len(tokens) == 4 else 1.0
    if alpha is None:
        return None
    return (f"#{int(round(r * 255)):02X}{int(round(g * 255)):02X}{int(round(b * 255)):02X}", alpha)


def _parse_single_color(raw: str) -> tuple[str, float] | None:
    s = raw.strip()
    hm = HEX_RE.fullmatch(s)
    if hm:
        body = hm.group(1).upper()
        if len(body) in (3, 4):
            alpha = (int(body[3] * 2, 16) / 255.0) if len(body) == 4 else 1.0
            return (f"#{''.join(ch * 2 for ch in body[:3])}", alpha)
        alpha = (int(body[6:8], 16) / 255.0) if len(body) == 8 else 1.0
        return (f"#{body[:6]}", alpha)
    return _parse_rgb_func(s) or _parse_hsl_func(s)


def _parse_paint_colors_decoded(decoded: str) -> list[tuple[str, float]]:
    s = decoded.strip()
    if s.lower().startswith("light-dark(") and s.endswith(")"):
        branches = _split_top_level_commas(s[len("light-dark(") : -1])
        out: list[tuple[str, float]] = []
        for branch in branches:
            out.extend(_parse_paint_colors_decoded(branch))
        return out
    parsed = _parse_single_color(s)
    return [parsed] if parsed else []


def _parse_paint_colors(raw: str | None) -> list[tuple[str, float]]:
    if not raw:
        return []
    return _parse_paint_colors_decoded(_decode_css(raw))


def _normalize_hex(raw: str | None) -> str | None:
    parsed = _parse_paint_colors(raw)
    return parsed[0][0] if parsed else None


def relative_luminance(hex_color: str) -> float:
    """WCAG 2.1 relative luminance for a hex string (reuses accessibility_quality_gates)."""
    normalized = _normalize_hex(hex_color)
    if not normalized:
        raise ValueError(f"Expected hex color, got {hex_color!r}")
    return _AQG.relative_luminance(_AQG.parse_hex_color(normalized))


def wcag_contrast_ratio(fg_hex: str, bg_hex: str) -> float:
    """WCAG 2.1 contrast ratio between two hex colors (reuses accessibility_quality_gates)."""
    fg, bg = _normalize_hex(fg_hex), _normalize_hex(bg_hex)
    if not fg or not bg:
        raise ValueError(f"Expected hex colors, got {fg_hex!r}, {bg_hex!r}")
    return _AQG.contrast_ratio(_AQG.parse_hex_color(fg), _AQG.parse_hex_color(bg))


def clamped_halo_ring_indices(y: int, x: int, height: int, width: int, radius: int = 1) -> list[tuple[int, int]]:
    """Return border-clamped ring neighbor coordinates (zero wrap-around at image edges)."""
    if height <= 0 or width <= 0 or radius < 1:
        return []
    y0, y1 = max(0, y - radius), min(height - 1, y + radius)
    x0, x1 = max(0, x - radius), min(width - 1, x + radius)
    return [(ny, nx) for ny in range(y0, y1 + 1) for nx in range(x0, x1 + 1) if ny != y or nx != x]


def _parse_float(raw: str | None) -> float | None:
    if not raw:
        return None
    m = NUM_RE.search(raw)
    if not m:
        return None
    val = float(m.group(0))
    return val if math.isfinite(val) else None


def _parse_dim(raw: str | None, axis_len: float) -> float | None:
    if not raw:
        return None
    val = _parse_float(raw)
    if val is None:
        return None
    return (val / 100.0) * axis_len if raw.strip().endswith("%") else val


def _rect_bbox(el: ET.Element, vw: float, vh: float) -> tuple[float, float, float, float] | None:
    x = _parse_dim(el.get("x"), vw) or 0.0
    y = _parse_dim(el.get("y"), vh) or 0.0
    w = _parse_dim(el.get("width"), vw)
    h = _parse_dim(el.get("height"), vh)
    return (x, y, x + w, y + h) if (w is not None and h is not None and w > 0 and h > 0) else None


def _circle_bbox(el: ET.Element, vw: float, vh: float) -> tuple[float, float, float, float] | None:
    cx = _parse_dim(el.get("cx"), vw) or 0.0
    cy = _parse_dim(el.get("cy"), vh) or 0.0
    r = _parse_dim(el.get("r"), min(vw, vh))
    return (cx - r, cy - r, cx + r, cy + r) if (r is not None and r > 0) else None


def _ellipse_bbox(el: ET.Element, vw: float, vh: float) -> tuple[float, float, float, float] | None:
    cx = _parse_dim(el.get("cx"), vw) or 0.0
    cy = _parse_dim(el.get("cy"), vh) or 0.0
    rx = _parse_dim(el.get("rx"), vw)
    ry = _parse_dim(el.get("ry"), vh)
    return (cx - rx, cy - ry, cx + rx, cy + ry) if (rx is not None and ry is not None and rx > 0 and ry > 0) else None


def _line_bbox(el: ET.Element, vw: float, vh: float) -> tuple[float, float, float, float]:
    x1, y1 = _parse_dim(el.get("x1"), vw) or 0.0, _parse_dim(el.get("y1"), vh) or 0.0
    x2, y2 = _parse_dim(el.get("x2"), vw) or 0.0, _parse_dim(el.get("y2"), vh) or 0.0
    return (min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2))


def _poly_bbox(el: ET.Element, _vw: float, _vh: float) -> tuple[float, float, float, float] | None:
    nums = [n for tok in NUM_RE.findall(el.get("points") or "") if (n := float(tok)) is not None and math.isfinite(n)]
    if len(nums) < 4:
        return None
    xs, ys = nums[0::2], nums[1::2]
    return (min(xs), min(ys), max(xs), max(ys))


_BBOX_PARSERS = {
    "rect": _rect_bbox, "circle": _circle_bbox, "ellipse": _ellipse_bbox,
    "line": _line_bbox, "polyline": _poly_bbox, "polygon": _poly_bbox,
}


def _text_bbox(el: ET.Element, vw: float, vh: float, default_font_size: float = 12.0) -> tuple[float, float, float, float] | None:
    text = "".join(el.itertext()).strip()
    if not text:
        return None
    x, y = _parse_dim(el.get("x"), vw), _parse_dim(el.get("y"), vh)
    if x is None or y is None:
        return None
    fs = _parse_float(_style_value(el, "font-size")) or default_font_size
    est_w = max(fs * 0.55 * len(text), fs * 0.5)
    anchor = (_style_value(el, "text-anchor") or "start").strip().lower()
    if anchor == "middle":
        return (x - est_w / 2.0, y - fs * 0.85, x + est_w / 2.0, y + fs * 0.25)
    if anchor == "end":
        return (x - est_w, y - fs * 0.85, x, y + fs * 0.25)
    return (x, y - fs * 0.85, x + est_w, y + fs * 0.25)


def _box_covers_text(shape_box: tuple[float, float, float, float], text_box: tuple[float, float, float, float], min_overlap: float = 0.25) -> bool:
    ix0, iy0 = max(shape_box[0], text_box[0]), max(shape_box[1], text_box[1])
    ix1, iy1 = min(shape_box[2], text_box[2]), min(shape_box[3], text_box[3])
    if ix1 <= ix0 or iy1 <= iy0:
        return False
    inter = (ix1 - ix0) * (iy1 - iy0)
    t_area = max((text_box[2] - text_box[0]) * (text_box[3] - text_box[1]), 1e-6)
    return (inter / t_area) >= min_overlap


def _is_opaque_fill(el: ET.Element) -> bool:
    fill = (_style_value(el, "fill") or "").strip().lower()
    if fill in ("none", "transparent"):
        return False
    op = _parse_alpha(_style_value(el, "opacity") or "")
    fop = _parse_alpha(_style_value(el, "fill-opacity") or "")
    if (op is not None and op < 0.8) or (fop is not None and fop < 0.8):
        return False
    colors = _parse_paint_colors(fill)
    if colors and all(a < 0.8 for _c, a in colors):
        return False
    return bool(fill)


def _check_animation_security(el: ET.Element, report: GateReport) -> None:
    target_attr = (el.get("attributeName") or "").split(":", 1)[-1].strip().lower()
    if target_attr == "href" or UNSAFE_ATTR_RE.match(target_attr):
        report.findings.append(GateFinding("SVG_UNSAFE_ANIMATION", "ERROR", f"Forbidden animation target {target_attr!r}"))
    for attr in ("from", "to", "by", "values"):
        val = el.get(attr)
        if not val:
            continue
        for part in val.split(";"):
            decoded = _decode_css(part)
            if target_attr == "style" or "url(" in decoded.lower():
                _check_css_security_decoded(decoded, f"animation {attr}", report)
            if _is_unsafe_uri(part):
                report.findings.append(GateFinding("SVG_UNSAFE_URI", "ERROR", f"Forbidden URI scheme in animation {attr}"))


def _check_css_security_decoded(decoded: str, source: str, report: GateReport) -> None:
    if CSS_AT_BANNED_RE.search(decoded):
        report.findings.append(GateFinding("SVG_UNSAFE_STYLE", "ERROR", f"Forbidden CSS directive in {source}"))
    for m in CSS_URL_RE.finditer(decoded):
        target = m.group(1) or m.group(2) or m.group(3) or ""
        if _is_unsafe_uri(target):
            report.findings.append(GateFinding("SVG_UNSAFE_URI", "ERROR", f"Forbidden URI scheme in {source}"))


def _check_css_security(raw_css: str, source: str, report: GateReport) -> None:
    _check_css_security_decoded(_decode_css(raw_css), source, report)


def _check_security(root: ET.Element, report: GateReport) -> None:
    for el in root.iter():
        tname = _local_tag(el)
        if UNSAFE_TAG_RE.match(tname):
            report.findings.append(GateFinding("SVG_UNSAFE_TAG", "ERROR", f"Forbidden element <{tname}>"))
        if ANIM_TAG_RE.match(tname):
            _check_animation_security(el, report)
        if tname.lower() == "style":
            _check_css_security("".join(el.itertext()), "<style>", report)
        for attr, val in el.attrib.items():
            attr_local = attr.split("}", 1)[-1]
            if UNSAFE_ATTR_RE.match(attr_local):
                report.findings.append(GateFinding("SVG_UNSAFE_HANDLER", "ERROR", f"Forbidden attribute {attr_local}"))
            elif attr_local.lower() in _URI_ATTRS and _is_unsafe_uri(val):
                report.findings.append(GateFinding("SVG_UNSAFE_URI", "ERROR", f"Forbidden URI scheme in {attr_local}"))
            elif attr_local.lower() == "style":
                _check_css_security(val, "style", report)
            elif "url(" in _decode_css(val).lower():
                _check_css_security(val, attr_local, report)


def _extract_paint_tokens(root: ET.Element) -> tuple[set[str], list[str]]:
    hexes: set[str] = set()
    unknown: list[str] = []
    for el in root.iter():
        tname = _local_tag(el)
        if ANIM_TAG_RE.match(tname):
            _extract_animation_paint_tokens(el, hexes, unknown)
        for attr, val in el.attrib.items():
            key = attr.split("}", 1)[-1].lower()
            if key in _PAINT_PROPS:
                _consume_paint_value_decoded(_decode_css(val), hexes, unknown)
            elif key == "style":
                _consume_css_decls_decoded(_decode_css(val), hexes, unknown)
        if tname.lower() == "style":
            for block in re.findall(r"\{([^{}]*)\}", _decode_css("".join(el.itertext()))):
                _consume_css_decls_decoded(block, hexes, unknown)
    return hexes, unknown


def _extract_animation_paint_tokens(el: ET.Element, hexes: set[str], unknown: list[str]) -> None:
    target_attr = (el.get("attributeName") or "").split(":", 1)[-1].strip().lower()
    if target_attr not in _PAINT_PROPS and target_attr != "style":
        return
    for attr in ("from", "to", "by", "values"):
        raw = el.get(attr)
        if not raw:
            continue
        for part in raw.split(";"):
            decoded = _decode_css(part)
            if target_attr == "style":
                _consume_css_decls_decoded(decoded, hexes, unknown)
            else:
                _consume_paint_value_decoded(decoded, hexes, unknown)


def _consume_css_decls_decoded(decoded_decls: str, hexes: set[str], unknown: list[str]) -> None:
    for decl in decoded_decls.split(";"):
        k, sep, v = decl.partition(":")
        if sep and k.strip().lower() in _PAINT_PROPS:
            _consume_paint_value_decoded(v, hexes, unknown)


def _consume_paint_value_decoded(decoded_val: str, hexes: set[str], unknown: list[str]) -> None:
    val = CSS_IMPORTANT_RE.sub("", decoded_val.strip())
    if not val or val.lower() in _PAINT_KEYWORDS:
        return
    if CSS_URL_RE.fullmatch(val):
        return
    parsed = _parse_paint_colors_decoded(val)
    if parsed:
        for hex_val, _alpha in parsed:
            hexes.add(hex_val)
        return
    unknown.append(val)
    for m in HEX_RE.finditer(val):
        single = _parse_single_color(m.group(0))
        if single:
            hexes.add(single[0])
    for m in EMBED_COLOR_FUNC_RE.finditer(val):
        single = _parse_single_color(m.group(0))
        if single:
            hexes.add(single[0])


def _check_brand_profile(root: ET.Element, brand_profile: str | None, report: GateReport) -> None:
    if brand_profile is None:
        return
    if brand_profile not in VALID_BRAND_PROFILES:
        raise ValueError(f"Unknown brand_profile: {brand_profile!r}")
    normalized_hexes, unknown = _extract_paint_tokens(root)
    if brand_profile == "shaft-2tone":
        if GARNET_HEX in normalized_hexes:
            report.findings.append(GateFinding("BRAND_GARNET_FORBIDDEN", "ERROR", "shaft-2tone forbids Garnet #C4162A"))
        if TITANIUM_HEX in normalized_hexes:
            report.findings.append(GateFinding("BRAND_TITANIUM_FORBIDDEN", "ERROR", "shaft-2tone forbids Titanium #526378"))
        extra = sorted(h for h in normalized_hexes if h not in SHAFT_2TONE_ALLOWED and h not in (GARNET_HEX, TITANIUM_HEX))
        if extra:
            report.findings.append(GateFinding("BRAND_NON_PALETTE", "ERROR", f"Non-shaft-2tone hex tokens: {', '.join(extra)}"))
        if unknown:
            report.findings.append(GateFinding("BRAND_NON_PALETTE", "ERROR", f"Unverified non-hex paint tokens: {', '.join(sorted(set(unknown)))}"))
    elif brand_profile == "chaos-strict" and "#005596" in normalized_hexes:
        report.findings.append(GateFinding("BRAND_SAPPHIRE_FORBIDDEN", "ERROR", "chaos-strict forbids SHAFT Sapphire #005596"))


_IDENTITY_CTM = (1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
_TRANSFORM_TOKEN_RE = re.compile(r"([A-Za-z]+)\s*\(([^()]*)\)")
_WS_COMMA_RE = re.compile(r"^[\s,]*$")


def _mul_ctm(
    m1: tuple[float, float, float, float, float, float],
    m2: tuple[float, float, float, float, float, float],
) -> tuple[float, float, float, float, float, float]:
    a1, b1, c1, d1, e1, f1 = m1
    a2, b2, c2, d2, e2, f2 = m2
    return (
        a1 * a2 + c1 * b2,
        b1 * a2 + d1 * b2,
        a1 * c2 + c1 * d2,
        b1 * c2 + d1 * d2,
        a1 * e2 + c1 * f2 + e1,
        b1 * e2 + d1 * f2 + f1,
    )


def _transform_op_matrix(
    op: str, nums: Sequence[float],
) -> tuple[tuple[float, float, float, float, float, float], str | None]:
    n = len(nums)
    if op == "translate" and n in (1, 2):
        return (1.0, 0.0, 0.0, 1.0, nums[0], nums[1] if n == 2 else 0.0), None
    if op == "scale" and n in (1, 2):
        sx = nums[0]
        return (sx, 0.0, 0.0, nums[1] if n == 2 else sx, 0.0, 0.0), None
    if op == "rotate" and n in (1, 3):
        rad = math.radians(nums[0])
        cos_v, sin_v = math.cos(rad), math.sin(rad)
        rot = (cos_v, sin_v, -sin_v, cos_v, 0.0, 0.0)
        if n == 3:
            cx, cy = nums[1], nums[2]
            return _mul_ctm(_mul_ctm((1.0, 0.0, 0.0, 1.0, cx, cy), rot), (1.0, 0.0, 0.0, 1.0, -cx, -cy)), None
        return rot, None
    if op in ("skewx", "skewy") and n == 1:
        rad = math.radians(nums[0])
        if abs(math.cos(rad)) <= 1e-12:
            return _IDENTITY_CTM, f"Singular {op} angle: {nums[0]}"
        t = math.tan(rad)
        return ((1.0, 0.0, t, 1.0, 0.0, 0.0) if op == "skewx" else (1.0, t, 0.0, 1.0, 0.0, 0.0)), None
    if op == "matrix" and n == 6:
        return (nums[0], nums[1], nums[2], nums[3], nums[4], nums[5]), None
    return _IDENTITY_CTM, f"Unsupported or invalid transform {op}() with {n} arg(s)"


def _parse_transform(
    raw: str | None,
) -> tuple[tuple[float, float, float, float, float, float], str | None]:
    if not raw or _WS_COMMA_RE.match(raw):
        return _IDENTITY_CTM, None
    ctm = _IDENTITY_CTM
    pos = 0
    for match in _TRANSFORM_TOKEN_RE.finditer(raw):
        if not _WS_COMMA_RE.match(raw[pos:match.start()]):
            return _IDENTITY_CTM, f"Malformed transform syntax: {raw!r}"
        pos = match.end()
        op = match.group(1).lower()
        args_raw = match.group(2)
        if not _WS_COMMA_RE.match(NUM_RE.sub("", args_raw)):
            return _IDENTITY_CTM, f"Malformed transform arguments in {op}(): {args_raw!r}"
        nums = [float(n) for n in NUM_RE.findall(args_raw)]
        if not all(math.isfinite(n) for n in nums):
            return _IDENTITY_CTM, f"Non-finite transform argument in {op}(): {args_raw!r}"
        op_ctm, op_err = _transform_op_matrix(op, nums)
        if op_err is not None:
            return _IDENTITY_CTM, op_err
        ctm = _mul_ctm(ctm, op_ctm)
        if not all(math.isfinite(v) for v in ctm):
            return _IDENTITY_CTM, f"Transform overflowed to non-finite matrix: {raw!r}"
    if not _WS_COMMA_RE.match(raw[pos:]):
        return _IDENTITY_CTM, f"Malformed trailing transform syntax: {raw!r}"
    return ctm, None


def _apply_ctm(
    box: tuple[float, float, float, float],
    ctm: tuple[float, float, float, float, float, float],
) -> tuple[float, float, float, float] | None:
    if ctm == _IDENTITY_CTM:
        return box
    a, b, c, d, e, f = ctm
    x0, y0, x1, y1 = box
    pts = [(a * x + c * y + e, b * x + d * y + f) for x, y in ((x0, y0), (x1, y0), (x0, y1), (x1, y1))]
    xs, ys = [p[0] for p in pts], [p[1] for p in pts]
    out = (min(xs), min(ys), max(xs), max(ys))
    return out if all(math.isfinite(v) for v in out) else None


def _check_shape_element(
    el: ET.Element, tname: str, viewbox: tuple[float, float, float, float],
    seen_texts: Sequence[tuple[str, tuple[float, float, float, float]]], report: GateReport,
    ctm: tuple[float, float, float, float, float, float] = _IDENTITY_CTM,
) -> None:
    vx0, vy0, vx1, vy1 = viewbox
    box = _BBOX_PARSERS[tname](el, vx1 - vx0, vy1 - vy0)
    if box is None:
        return
    transformed = _apply_ctm(box, ctm)
    if transformed is None:
        report.findings.append(GateFinding("SVG_INVALID_TRANSFORM", "ERROR", f"<{tname}> bbox overflowed under transform"))
        return
    box = transformed
    bx0, by0, bx1, by1 = box
    if bx0 < vx0 - 1.0 or by0 < vy0 - 1.0 or bx1 > vx1 + 1.0 or by1 > vy1 + 1.0:
        report.findings.append(
            GateFinding("SVG_EDGE_CLIP", "ERROR", f"<{tname}> bbox ({bx0:.1f},{by0:.1f},{bx1:.1f},{by1:.1f}) clips viewBox ({vx0:.1f},{vy0:.1f},{vx1:.1f},{vy1:.1f})")
        )
    if tname in _OPAQUE_SHAPE_TAGS and _is_opaque_fill(el):
        for txt_val, tbox in seen_texts:
            if _box_covers_text(box, tbox):
                report.findings.append(
                    GateFinding("SVG_TEXT_OCCLUDED", "ERROR", f"Opaque <{tname}> drawn after text {txt_val!r} overlaps its bounding box")
                )


def _check_text_contrast(el: ET.Element, txt_val: str, bg_hex: str, report: GateReport) -> None:
    colors = _parse_paint_colors(_style_value(el, "fill"))
    bg = _normalize_hex(bg_hex)
    if not colors or not bg:
        return
    el_op = _parse_alpha(_style_value(el, "opacity") or "")
    el_fop = _parse_alpha(_style_value(el, "fill-opacity") or "")
    if (el_op is not None and el_op < 0.8) or (el_fop is not None and el_fop < 0.8):
        report.findings.append(
            GateFinding("SVG_LOW_ALPHA_TEXT", "ERROR", f"Text {txt_val!r} opacity below 0.80")
        )
        return
    for fg, alpha in colors:
        if alpha < 0.8:
            report.findings.append(
                GateFinding("SVG_LOW_ALPHA_TEXT", "ERROR", f"Text {txt_val!r} fill alpha {alpha:.2f} below 0.80")
            )
            continue
        ratio = wcag_contrast_ratio(fg, bg)
        if ratio < 4.5:
            report.findings.append(
                GateFinding("SVG_LOW_CONTRAST", "WARN", f"Text {txt_val!r} fill {fg} vs {bg_hex} has WCAG ratio {ratio:.2f} (< 4.5)")
            )


def _check_text_element(
    el: ET.Element, viewbox: tuple[float, float, float, float], *,
    min_text_ratio: float, bg_hex: str, icon_scales: Sequence[int], check_contrast: bool,
    seen_texts: list[tuple[str, tuple[float, float, float, float]]], report: GateReport,
    ctm: tuple[float, float, float, float, float, float] = _IDENTITY_CTM,
) -> None:
    vx0, vy0, vx1, vy1 = viewbox
    vw, vh = vx1 - vx0, vy1 - vy0
    tbox = _text_bbox(el, vw, vh)
    if tbox is None:
        return
    transformed = _apply_ctm(tbox, ctm)
    if transformed is None:
        report.findings.append(GateFinding("SVG_INVALID_TRANSFORM", "ERROR", "Text bbox overflowed under transform"))
        return
    tbox = transformed
    txt_val = "".join(el.itertext()).strip()
    tx0, ty0, tx1, ty1 = tbox
    if tx0 < vx0 - 1.0 or ty0 < vy0 - 1.0 or tx1 > vx1 + 1.0 or ty1 > vy1 + 1.0:
        report.findings.append(
            GateFinding("SVG_TEXT_CLIP", "ERROR", f"Text {txt_val!r} bbox ({tx0:.1f},{ty0:.1f},{tx1:.1f},{ty1:.1f}) clips viewBox")
        )
    seen_texts.append((txt_val, tbox))
    scale_y = math.hypot(ctm[2], ctm[3])
    fs = _parse_float(_style_value(el, "font-size")) or 12.0
    if math.isfinite(scale_y) and scale_y > 0.0:
        fs *= scale_y
    for scale_w in icon_scales:
        scaled_px = fs * (scale_w / vw)
        if scaled_px < min_text_ratio:
            report.findings.append(
                GateFinding("SVG_TEXT_TOO_SMALL", "WARN", f"Text {txt_val!r} scales to {scaled_px:.2f}px at {scale_w}px width (< {min_text_ratio})")
            )
    if check_contrast:
        _check_text_contrast(el, txt_val, bg_hex, report)


def validate_svg_text(
    svg_text: str, *, path: str = "<memory>", max_bytes: int = SVG_MAX_BYTES_DEFAULT,
    brand_profile: str | None = None, min_text_ratio: float = DEFAULT_MIN_TEXT_RATIO,
    bg_hex: str = "#FFFFFF", icon_scales: Sequence[int] = (32, 64), check_contrast: bool = True,
) -> GateReport:
    """Validate an SVG document for security, weight, clipping, occlusion, brand & contrast."""
    if brand_profile is not None and brand_profile not in VALID_BRAND_PROFILES:
        raise ValueError(f"Unknown brand_profile: {brand_profile!r}")
    if check_contrast and _normalize_hex(bg_hex) is None:
        raise ValueError(f"Invalid bg_hex: {bg_hex!r}")
    raw_bytes = svg_text.encode("utf-8")
    report = GateReport(path=path, byte_size=len(raw_bytes))
    if len(raw_bytes) > max_bytes:
        report.findings.append(GateFinding("SVG_WEIGHT_EXCEEDED", "ERROR", f"{len(raw_bytes)} bytes exceeds {max_bytes} byte ceiling"))
        return report
    if DTD_RE.search(svg_text):
        report.findings.append(GateFinding("SVG_UNSAFE_DTD", "ERROR", "DOCTYPE/ENTITY declarations are forbidden"))
        return report
    if UNSAFE_PI_RE.search(svg_text):
        report.findings.append(GateFinding("SVG_UNSAFE_PI", "ERROR", "XML processing instructions are forbidden"))
        return report
    try:
        root = ET.fromstring(svg_text)
    except ET.ParseError as exc:
        report.findings.append(GateFinding("SVG_PARSE_ERROR", "ERROR", f"XML parse error: {exc}"))
        return report
    if _local_tag(root) != "svg":
        report.findings.append(GateFinding("SVG_ROOT_INVALID", "ERROR", f"Expected <svg> root, got <{_local_tag(root)}>"))
        return report
    vb_nums = [float(n) for n in NUM_RE.findall(root.get("viewBox") or "")]
    if len(vb_nums) != 4 or not all(math.isfinite(n) for n in vb_nums) or vb_nums[2] <= 0 or vb_nums[3] <= 0:
        report.findings.append(GateFinding("SVG_VIEWBOX_MISSING", "ERROR", "SVG must declare a valid positive viewBox"))
        return report

    viewbox = (vb_nums[0], vb_nums[1], vb_nums[0] + vb_nums[2], vb_nums[1] + vb_nums[3])
    _check_security(root, report)
    _check_brand_profile(root, brand_profile, report)
    seen_texts: list[tuple[str, tuple[float, float, float, float]]] = []
    stack: list[tuple[ET.Element, tuple[float, float, float, float, float, float]]] = [(root, _IDENTITY_CTM)]
    while stack:
        el, parent_ctm = stack.pop()
        local_ctm, err = _parse_transform(el.get("transform"))
        if err is not None:
            report.findings.append(GateFinding("SVG_INVALID_TRANSFORM", "ERROR", err))
            ctm = parent_ctm
        else:
            ctm = _mul_ctm(parent_ctm, local_ctm)
            if not all(math.isfinite(v) for v in ctm):
                report.findings.append(GateFinding("SVG_INVALID_TRANSFORM", "ERROR", "Accumulated transform overflowed to non-finite matrix"))
                ctm = parent_ctm
        tname = _local_tag(el)
        if err is None and tname in _SHAPE_TAGS:
            _check_shape_element(el, tname, viewbox, seen_texts, report, ctm=ctm)
        elif err is None and tname == "text":
            _check_text_element(
                el, viewbox, min_text_ratio=min_text_ratio, bg_hex=bg_hex,
                icon_scales=icon_scales, check_contrast=check_contrast, seen_texts=seen_texts, report=report, ctm=ctm,
            )
        for child in reversed(list(el)):
            stack.append((child, ctm))
    return report


def validate_svg_file(
    path: Path, *, max_bytes: int = SVG_MAX_BYTES_DEFAULT, brand_profile: str | None = None,
    min_text_ratio: float = DEFAULT_MIN_TEXT_RATIO, bg_hex: str = "#FFFFFF",
    icon_scales: Sequence[int] = (32, 64), check_contrast: bool = True,
) -> GateReport:
    """Safely read a regular non-symlink SVG file (bounded to max_bytes + 1) and validate it."""
    fd = os.open(str(path), os.O_RDONLY | _O_NOFOLLOW | _O_NONBLOCK | _O_CLOEXEC)
    close_fd = True
    try:
        st = os.fstat(fd)
        if not stat.S_ISREG(st.st_mode):
            raise OSError(errno.EINVAL, f"Refusing non-regular SVG file: {path}")
        if st.st_size > max_bytes:
            return GateReport(
                path=str(path), byte_size=st.st_size,
                findings=[GateFinding("SVG_WEIGHT_EXCEEDED", "ERROR", f"{st.st_size} bytes exceeds {max_bytes} byte ceiling")],
            )
        close_fd = False
        with os.fdopen(fd, "rb") as handle:
            raw = handle.read(max_bytes + 1)
    finally:
        if close_fd:
            os.close(fd)
    if len(raw) > max_bytes:
        return GateReport(
            path=str(path), byte_size=len(raw),
            findings=[GateFinding("SVG_WEIGHT_EXCEEDED", "ERROR", f"{len(raw)} bytes exceeds {max_bytes} byte ceiling")],
        )
    try:
        text = raw.decode("utf-8")
    except UnicodeDecodeError as exc:
        return GateReport(path=str(path), byte_size=len(raw), findings=[GateFinding("SVG_INVALID_UTF8", "ERROR", str(exc))])
    return validate_svg_text(
        text, path=str(path), max_bytes=max_bytes, brand_profile=brand_profile,
        min_text_ratio=min_text_ratio, bg_hex=bg_hex, icon_scales=icon_scales, check_contrast=check_contrast,
    )


class ContrastiveSeedLedger:
    """Anti-mode-collapse exploratory test-data seeder with 0600 dir_fd-pinned JSONL history."""

    def __init__(self, ledger_path: Path, *, max_entries: int = 300) -> None:
        self.ledger_path = Path(ledger_path)
        self.max_entries = max(1, int(max_entries))
        self._rng = secrets.SystemRandom()

    @contextlib.contextmanager
    def _locked_dir(self) -> Iterator[int | None]:
        self.ledger_path.parent.mkdir(parents=True, exist_ok=True)
        dir_fd: int | None = None
        if os.name == "posix" and _O_DIRECTORY:
            dir_fd = os.open(str(self.ledger_path.parent), os.O_RDONLY | _O_DIRECTORY | _O_CLOEXEC)
        try:
            lock_name = f"{self.ledger_path.name}.lock"
            lock_target = lock_name if dir_fd is not None else str(self.ledger_path.with_name(lock_name))
            flags = os.O_CREAT | os.O_RDWR | _O_NOFOLLOW | _O_NONBLOCK | _O_CLOEXEC
            fd = os.open(lock_target, flags, 0o600, dir_fd=dir_fd) if dir_fd is not None else os.open(lock_target, flags, 0o600)
            try:
                st = os.fstat(fd)
                if not stat.S_ISREG(st.st_mode):
                    raise OSError(errno.EINVAL, f"Refusing non-regular lock file: {lock_name}")
                if os.name == "posix":
                    os.fchmod(fd, 0o600)
                if fcntl is not None:
                    fcntl.flock(fd, fcntl.LOCK_EX)
                yield dir_fd
            finally:
                try:
                    if fcntl is not None:
                        fcntl.flock(fd, fcntl.LOCK_UN)
                finally:
                    os.close(fd)
        finally:
            if dir_fd is not None:
                os.close(dir_fd)

    def _read_entries_unlocked(self, dir_fd: int | None) -> tuple[list[dict[str, object]], int]:
        name = self.ledger_path.name if dir_fd is not None else str(self.ledger_path)
        flags = os.O_RDONLY | _O_NOFOLLOW | _O_NONBLOCK | _O_CLOEXEC
        try:
            fd = os.open(name, flags, dir_fd=dir_fd) if dir_fd is not None else os.open(name, flags)
        except FileNotFoundError:
            return [], 0
        close_fd = True
        try:
            st = os.fstat(fd)
            if not stat.S_ISREG(st.st_mode):
                raise OSError(errno.EINVAL, f"Refusing non-regular ledger file: {self.ledger_path.name}")
            close_fd = False
            with os.fdopen(fd, "rb") as handle:
                raw = handle.read(MAX_LEDGER_BYTES + 1)
        finally:
            if close_fd:
                os.close(fd)
        if len(raw) > MAX_LEDGER_BYTES:
            raise OSError(errno.EFBIG, f"Ledger exceeds {MAX_LEDGER_BYTES} byte cap")
        entries: list[dict[str, object]] = []
        corrupt = 0
        for raw_line in raw.splitlines():
            if not raw_line.strip():
                continue
            try:
                obj = json.loads(raw_line.decode("utf-8", errors="strict"))
            except (UnicodeDecodeError, json.JSONDecodeError):
                corrupt += 1
                continue
            if isinstance(obj, dict):
                entries.append(obj)
            else:
                corrupt += 1
        return entries, corrupt

    def _write_entries_unlocked(self, entries: Sequence[dict[str, object]], dir_fd: int | None) -> None:
        trimmed = list(entries)[-self.max_entries :]
        payload = "".join(json.dumps(e, sort_keys=True, ensure_ascii=True) + "\n" for e in trimmed).encode("utf-8")
        tmp_name = f".{self.ledger_path.name}.{secrets.token_hex(8)}.tmp"
        tmp_target = tmp_name if dir_fd is not None else str(self.ledger_path.with_name(tmp_name))
        dst_target = self.ledger_path.name if dir_fd is not None else str(self.ledger_path)
        flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL | _O_NOFOLLOW | _O_CLOEXEC
        fd = os.open(tmp_target, flags, 0o600, dir_fd=dir_fd) if dir_fd is not None else os.open(tmp_target, flags, 0o600)
        try:
            try:
                if os.name == "posix":
                    os.fchmod(fd, 0o600)
                view = memoryview(payload)
                written = 0
                while written < len(view):
                    n = os.write(fd, view[written:])
                    if n <= 0:
                        raise OSError(errno.EIO, "short write")
                    written += n
                os.fsync(fd)
            finally:
                os.close(fd)
            if dir_fd is not None:
                os.replace(tmp_target, dst_target, src_dir_fd=dir_fd, dst_dir_fd=dir_fd)
            else:
                os.replace(tmp_target, dst_target)
        except BaseException:
            with contextlib.suppress(FileNotFoundError):
                os.unlink(tmp_target, dir_fd=dir_fd) if dir_fd is not None else os.unlink(tmp_target)
            raise

    def draw_axis(
        self, axis: str, candidates: Sequence[str], *, banned: Sequence[str] = (), domain_key: str = "shaft-exploratory",
    ) -> dict[str, object]:
        """Select a non-cliché candidate not recently used for `axis` and record it."""
        banned_norm = {b.strip().lower() for b in DEFAULT_CLICHES} | {b.strip().lower() for b in banned}
        clean = [c for c in candidates if c.strip() and c.strip().lower() not in banned_norm]
        if not clean:
            raise ValueError(f"No non-cliche candidates available for axis {axis!r}")
        with self._locked_dir() as dir_fd:
            entries, corrupt = self._read_entries_unlocked(dir_fd)
            recent_used = {
                str(e.get("value", "")).strip().lower()
                for e in entries
                if e.get("domain") == domain_key and e.get("axis") == axis
            }
            fresh = [c for c in clean if c.strip().lower() not in recent_used]
            chosen = self._rng.choice(fresh if fresh else clean)
            record: dict[str, object] = {
                "domain": domain_key, "axis": axis, "value": chosen,
                "nonce": secrets.token_hex(6), "exhausted_cycle": not bool(fresh), "corrupt_lines_seen": corrupt,
            }
            entries.append(record)
            self._write_entries_unlocked(entries, dir_fd)
            return record


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Deterministic SVG visual legibility & contrast CI gate.")
    parser.add_argument("svg", nargs="+", type=Path, help="SVG file(s) to inspect")
    parser.add_argument("--max-bytes", type=int, default=SVG_MAX_BYTES_DEFAULT)
    parser.add_argument("--min-text", type=float, default=DEFAULT_MIN_TEXT_RATIO)
    parser.add_argument("--brand-profile", choices=tuple(sorted(VALID_BRAND_PROFILES)), default=None)
    parser.add_argument("--bg-hex", default="#FFFFFF")
    parser.add_argument("--json", action="store_true", dest="as_json")
    args = parser.parse_args(argv)
    if args.max_bytes < 1 or not math.isfinite(args.min_text) or args.min_text < 0:
        parser.error("--max-bytes must be >= 1 and --min-text must be finite and >= 0")
    if _normalize_hex(args.bg_hex) is None:
        parser.error("--bg-hex must be a valid color")
    reports: list[GateReport] = []
    for p in args.svg:
        try:
            reports.append(validate_svg_file(p, max_bytes=args.max_bytes, min_text_ratio=args.min_text, brand_profile=args.brand_profile, bg_hex=args.bg_hex))
        except OSError as exc:
            reports.append(GateReport(path=str(p), byte_size=0, findings=[GateFinding("SVG_IO_ERROR", "ERROR", str(exc))]))
    if args.as_json:
        print(json.dumps([{"path": r.path, "byte_size": r.byte_size, "ok": r.ok, "findings": [f.__dict__ for f in r.findings]} for r in reports], indent=2))
    else:
        for r in reports:
            print(f"[{'PASS' if r.ok else 'FAIL'}] {r.path} ({r.byte_size} bytes)")
            for f in r.findings:
                print(f"  - {f.severity} {f.code}: {f.message}")
    return 0 if all(r.ok for r in reports) else 1


if __name__ == "__main__":
    raise SystemExit(main())
