"""Shared accessibility and reduced-motion quality gates for SHAFT surfaces (#5453)."""

from __future__ import annotations

import argparse
import json
import math
import re
import sys
from pathlib import Path


WCAG_AA_NORMAL_TEXT = 4.5
WCAG_AA_LARGE_TEXT = 3.0
WCAG_NON_TEXT_UI_CONTRAST = 3.0
MIN_TARGET_PX = 24.0
MAX_LAYOUT_SHIFT = 0.1
MAX_MOTION_DURATION_MS = 500.0
FORBIDDEN_CALIBER_HEXES = frozenset({
    "#c4162a", "#526378", "#06080d", "#10141c", "#161c28", "#f2f7ff", "#ff3b4d",
    "#2f7dff", "#61d4ff", "#1b5fd6", "#0a6fbf", "#0060a8", "#006ec0", "#0162ab",
    "#00e5ff", "#474747", "#484848", "#083344", "#06b6d4", "#0b1220", "#07111f",
    "#102a31", "#00263f", "#af0505", "#ffb547", "#ffc46b", "#7fd8c4", "#4cc2ff",
    "#8cc8ff", "#7cc4fa", "#f5fdff", "#dff5f4", "#0ea5e9", "#14b8a6", "#e11d48",
    "#00447a", "#b3dcff", "#d9eeff",
})
REQUIRED_STATES = (
    "loading",
    "empty",
    "partial",
    "error",
    "recovery",
    "success",
)
REQUIRED_BOOLS = (
    "keyboardAccessible",
    "visibleFocus",
    "labeledControls",
    "statusMessages",
    "narrowLayoutOk",
    "reducedMotionEquivalent",
    "avoidsLayoutShiftAnimation",
    "actionLabelsConsistent",
    "hasPerformanceEvidence",
    "hasVisualRegressionEvidence",
)


def linearize(channel: float) -> float:
    channel = channel / 255.0
    return channel / 12.92 if channel <= 0.03928 else ((channel + 0.055) / 1.055) ** 2.4


def relative_luminance(rgb: tuple[int, int, int]) -> float:
    red, green, blue = (linearize(float(value)) for value in rgb)
    return 0.2126 * red + 0.7152 * green + 0.0722 * blue


def contrast_ratio(first: tuple[int, int, int], second: tuple[int, int, int]) -> float:
    lighter = max(relative_luminance(first), relative_luminance(second))
    darker = min(relative_luminance(first), relative_luminance(second))
    return (lighter + 0.05) / (darker + 0.05)


HEX_COLOR_PATTERN = re.compile(r"^#[0-9a-fA-F]{6}$")


def parse_hex_color(value: str) -> tuple[int, int, int]:
    text = value.strip()
    if not HEX_COLOR_PATTERN.fullmatch(text):
        raise ValueError(f"expected #RRGGBB color, got {value!r}")
    return int(text[1:3], 16), int(text[3:5], 16), int(text[5:7], 16)


def _is_finite_number(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(float(value))


def _evaluate_caliber_v21_surface(name: str, surface: dict[str, object]) -> list[str]:
    errors: list[str] = []
    for key in ("foreground", "background", "focusBorderColor", "focusBorderBackground"):
        raw = surface.get(key)
        if isinstance(raw, str) and raw.strip().lower() in FORBIDDEN_CALIBER_HEXES:
            errors.append(f"{name}: {key} uses forbidden legacy/partition hex {raw}")
    border_fg = surface.get("focusBorderColor")
    raw_border_bg = surface.get("focusBorderBackground")
    border_bg = raw_border_bg if raw_border_bg is not None else surface.get("background")
    if border_fg is not None or raw_border_bg is not None:
        if not isinstance(border_fg, str) or not isinstance(border_bg, str):
            errors.append(f"{name}: focusBorderColor and focusBorderBackground must be #RRGGBB strings")
        else:
            try:
                border_ratio = contrast_ratio(parse_hex_color(border_fg), parse_hex_color(border_bg))
            except ValueError as exc:
                errors.append(f"{name}: invalid focus border color ({exc})")
            else:
                if border_ratio < WCAG_NON_TEXT_UI_CONTRAST:
                    errors.append(
                        f"{name}: focusBorderColor contrast {border_ratio:.2f}:1 below WCAG 2.2 SC 1.4.11 {WCAG_NON_TEXT_UI_CONTRAST}:1"
                    )
    if bool(surface.get("caliberV21", False)):
        if not isinstance(border_fg, str) or not border_fg.strip():
            errors.append(f"{name}: caliberV21 requires focusBorderColor")
        raw_cls = surface.get("maxLayoutShift")
        if (
            raw_cls is None
            or isinstance(raw_cls, bool)
            or not isinstance(raw_cls, (int, float))
            or not math.isfinite(float(raw_cls))
            or float(raw_cls) != 0.0
        ):
            errors.append(f"{name}: caliberV21 requires maxLayoutShift == 0.0")
        primary_ctas = surface.get("primaryCtaCount")
        if (
            primary_ctas is None
            or isinstance(primary_ctas, bool)
            or not isinstance(primary_ctas, int)
            or primary_ctas < 0
        ):
            errors.append(f"{name}: caliberV21 requires non-negative integer primaryCtaCount")
        elif primary_ctas > 1:
            errors.append(f"{name}: caliberV21 K03 allows at most 1 primary CTA per screen")
    return errors


def evaluate_surface(surface: dict[str, object]) -> list[str]:
    errors: list[str] = []
    name = str(surface.get("name", "<unnamed>"))
    foreground = parse_hex_color(str(surface["foreground"]))
    background = parse_hex_color(str(surface["background"]))
    large = bool(surface.get("largeText", False))
    minimum = WCAG_AA_LARGE_TEXT if large else WCAG_AA_NORMAL_TEXT
    ratio = contrast_ratio(foreground, background)
    if ratio < minimum:
        errors.append(f"{name}: contrast {ratio:.2f}:1 below WCAG AA {minimum}:1")

    states = surface.get("states", [])
    if not isinstance(states, list):
        errors.append(f"{name}: states must be a list")
        states = []
    for state in REQUIRED_STATES:
        if state not in states:
            errors.append(f"{name}: missing required state '{state}'")

    target = surface.get("minTargetPx")
    if not _is_finite_number(target) or float(target) < MIN_TARGET_PX:
        errors.append(f"{name}: target size below {MIN_TARGET_PX}px")

    for field in REQUIRED_BOOLS:
        if not bool(surface.get(field, False)):
            errors.append(f"{name}: {field} must be true")

    if bool(surface.get("motionGatesContent", False)):
        errors.append(f"{name}: motion must not gate content")

    purpose = str(surface.get("motionPurpose", "none"))
    motion_ms = surface.get("maxMotionDurationMs")
    if purpose not in {"none", "state", "causality"}:
        errors.append(f"{name}: motionPurpose must be none|state|causality")
    elif purpose == "none" and _is_finite_number(motion_ms) and float(motion_ms) > 0:
        errors.append(f"{name}: motionPurpose none forbids timed motion")

    layout_shift = surface.get("maxLayoutShift")
    if not _is_finite_number(layout_shift) or float(layout_shift) < 0.0 or float(layout_shift) > MAX_LAYOUT_SHIFT:
        errors.append(f"{name}: maxLayoutShift must be <= {MAX_LAYOUT_SHIFT}")

    if not _is_finite_number(motion_ms) or float(motion_ms) < 0.0 or float(motion_ms) > MAX_MOTION_DURATION_MS:
        errors.append(f"{name}: maxMotionDurationMs must be <= {MAX_MOTION_DURATION_MS}")

    errors.extend(_evaluate_caliber_v21_surface(name, surface))
    return errors


def load_manifest(path: Path) -> list[dict[str, object]]:
    payload = json.loads(path.read_text(encoding="utf-8"))
    surfaces = payload.get("surfaces")
    if not isinstance(surfaces, list) or not surfaces:
        raise ValueError("manifest must contain a non-empty surfaces array")
    return surfaces


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path, help="JSON manifest of representative surfaces")
    args = parser.parse_args(argv)
    errors: list[str] = []
    for surface in load_manifest(args.manifest):
        errors.extend(evaluate_surface(surface))
    if errors:
        print("accessibility quality gates failed:", file=sys.stderr)
        for error in errors:
            print(f"- {error}", file=sys.stderr)
        return 1
    print(f"accessibility quality gates passed for {args.manifest}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
