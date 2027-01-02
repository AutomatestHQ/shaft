#!/usr/bin/env python3
"""Deterministic side-by-side Before/After Allure Caliber v2.1 screenshot generator & PR merge gate."""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess  # nosec B404 - fixed argv to resolved chromium/allure binaries
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ALLURE_MANAGER_PATH = "shaft-engine/src/main/java/com/shaft/tools/io/internal/AllureManager.java"
WATCHED_PREFIXES = (
    "shaft-engine/src/main/java/com/shaft/tools/io/internal/AllureCaliberThemeAssets.java",
    "shaft-engine/src/main/java/com/shaft/tools/io/internal/AllureManagerThemePatches.java",
    ALLURE_MANAGER_PATH,
    "shaft-engine/src/main/java/com/shaft/tools/io/internal/CaliberTerminalTheme.java",
    "shaft-engine/src/main/java/com/shaft/tools/internal/support/ReportHtmlTheme.java",
    "shaft-engine/src/main/java/com/shaft/tools/internal/support/HTMLHelper.java",
    "shaft-engine/src/main/resources/report-templates/caliber-v21-report-components.css",
    "shaft-engine/src/main/resources/fonts/",
    "shaft-engine/src/main/resources/images/shaft-lockup-",
    "shaft-engine/src/main/resources/images/shaft-symbol",
)
VISUAL_DIFF_CUE_RE = re.compile(
    r"(theme|logo|caliber|html|style|css|svg|favicon|brand|"
    r"patch(?:generated|allure|report|html|theme)|allurerc|font|color|"
    r"customlogo|customtitle|header|footer|banner|indexmarker|"
    r"overviewpanel|previewfix|previewscript|reportlogo|datauri|mime|awesome)",
    re.I,
)
MARKDOWN_IMAGE_RE = re.compile(r"!\[[^\]]*\]\(([^)\s]+)(?:\s+\x22[^\x22]*\x22)?\)|<img\b[^>]*\bsrc=[\x22\x27]([^\x22\x27]+)[\x22\x27]", re.I)
BEFORE_AFTER_CUE_RE = re.compile(r"\bbefore\b[\s\S]{0,400}\bafter\b|\bside[- ]by[- ]side\b", re.I)
LIGHT_DARK_CUE_RE = re.compile(r"\blight\b[\s\S]{0,600}\bdark\b|\bdark\b[\s\S]{0,600}\blight\b", re.I)


def allure_manager_diff_touches_visual_surface(diff_text: str | None) -> bool:
    """Return True when AllureManager.java diff touches branding/theme/HTML lines (fails closed on None)."""
    if diff_text is None:
        return True
    for line in diff_text.splitlines():
        if line.startswith(("+++", "---")):
            continue
        if line.startswith(("+", "-", "@@")) and VISUAL_DIFF_CUE_RE.search(line):
            return True
    return False


def touches_watched_theme_surface(
    changed_paths: list[str],
    allure_manager_diff: str | None = None,
) -> bool:
    """Return True when any changed path modifies Allure or Caliber terminal branding surfaces."""
    for raw in changed_paths:
        norm = raw.strip().replace("\\", "/")
        if norm == ALLURE_MANAGER_PATH:
            if allure_manager_diff_touches_visual_surface(allure_manager_diff):
                return True
            continue
        if any(norm == p or norm.startswith(p) for p in WATCHED_PREFIXES):
            return True
    return False


def validate_pr_body_visual_evidence(
    pr_body: str,
    changed_paths: list[str],
    allure_manager_diff: str | None = None,
) -> list[str]:
    """Fail closed when watched theme files change without side-by-side Light/Dark Before/After screenshots."""
    if not touches_watched_theme_surface(changed_paths, allure_manager_diff=allure_manager_diff):
        return []
    body = pr_body or ""
    errors: list[str] = []
    images = [m.group(1) or m.group(2) for m in MARKDOWN_IMAGE_RE.finditer(body)]
    if len(images) < 2:
        errors.append(
            "PR touches Allure/Caliber branding surfaces but embeds fewer than 2 screenshot images "
            f"(found {len(images)}); attach clear Light and Dark side-by-side Before/After screenshots."
        )
    if not BEFORE_AFTER_CUE_RE.search(body):
        errors.append("PR body is missing an explicit Before/After or Side-by-Side visual comparison section.")
    if not LIGHT_DARK_CUE_RE.search(body):
        errors.append("PR body must document both Light and Dark theme screenshot comparisons.")
    return errors


def _normalize_base_ref(raw_ref: str) -> str:
    ref = (raw_ref or "").strip()
    if not ref:
        return "origin/main"
    if ref.startswith("-"):
        raise RuntimeError(f"Invalid --base-ref starting with '-': {ref!r}")
    if "/" not in ref and not re.fullmatch(r"[0-9a-fA-F]{7,40}", ref) and not ref.startswith("HEAD"):
        return f"origin/{ref}"
    return ref


def _git_changed_paths(base_ref: str) -> list[str]:
    resolved = _normalize_base_ref(base_ref)
    proc = subprocess.run(
        ["git", "diff", "--name-only", f"{resolved}...HEAD"],
        cwd=ROOT,
        check=False,
        capture_output=True,
        text=True,
    )
    if proc.returncode != 0:
        detail = (proc.stderr or proc.stdout or "").strip()
        raise RuntimeError(f"git diff --name-only {resolved}...HEAD failed (rc={proc.returncode}): {detail}")
    return [line.strip() for line in proc.stdout.splitlines() if line.strip()]


def _git_file_diff(base_ref: str, rel_path: str) -> str:
    resolved = _normalize_base_ref(base_ref)
    proc = subprocess.run(
        ["git", "diff", "-U0", f"{resolved}...HEAD", "--", rel_path],
        cwd=ROOT,
        check=False,
        capture_output=True,
        text=True,
    )
    if proc.returncode != 0:
        detail = (proc.stderr or proc.stdout or "").strip()
        raise RuntimeError(f"git diff {resolved}...HEAD -- {rel_path} failed (rc={proc.returncode}): {detail}")
    return proc.stdout


def resolve_chromium_binary() -> str | None:
    """Locate a working headless Chromium/Chrome binary, preferring managed Playwright Chromium first."""
    env_chrome = os.environ.get("CHROME_PATH", "").strip()
    if env_chrome and Path(env_chrome).is_file():
        return env_chrome
    for pw_root in (
        Path(os.environ["PLAYWRIGHT_BROWSERS_PATH"]) if os.environ.get("PLAYWRIGHT_BROWSERS_PATH") else None,
        Path.home() / ".cache/ms-playwright",
    ):
        if pw_root and pw_root.is_dir():
            for exe in sorted(pw_root.glob("chromium*/chrome-linux*/chrome"), reverse=True):
                if exe.is_file():
                    return str(exe)
    for candidate in ("google-chrome", "google-chrome-stable", "chromium", "chromium-browser"):
        found = shutil.which(candidate)
        if found:
            return found
    return None


def stitch_side_by_side_png(before_png: Path, after_png: Path, output_png: Path, title: str, dark: bool) -> dict[str, object]:
    """Composite [BEFORE | AFTER] PNG frames horizontally with a Caliber header bar using Pillow."""
    from PIL import Image, ImageDraw  # Imported lazily so --verify-pr-body remains 100% stdlib

    with Image.open(before_png) as b_raw, Image.open(after_png) as a_raw:
        before_img = b_raw.convert("RGB")
        after_img = a_raw.convert("RGB")
    if before_img.size != after_img.size:
        after_img = after_img.resize(before_img.size)
    w, h = before_img.size
    gutter = 12
    banner_h = 48
    bg_rgb = (15, 23, 42) if dark else (248, 250, 252)
    bar_rgb = (22, 32, 51) if dark else (0, 51, 92)
    div_rgb = (100, 116, 139) if dark else (203, 213, 225)
    canvas = Image.new("RGB", (w * 2 + gutter, h + banner_h), bg_rgb)
    draw = ImageDraw.Draw(canvas)
    draw.rectangle([0, 0, w * 2 + gutter, banner_h - 1], fill=bar_rgb)
    draw.rectangle([w, banner_h, w + gutter - 1, h + banner_h], fill=div_rgb)
    draw.text((18, 16), f"BEFORE (Stock Allure 3.34.1)  |  {title}", fill=(248, 250, 252))
    draw.text((w + gutter + 18, 16), f"AFTER (SHAFT Caliber v2.1)  |  {title}", fill=(56, 189, 248) if dark else (255, 255, 255))
    canvas.paste(before_img, (0, banner_h))
    canvas.paste(after_img, (w + gutter, banner_h))
    output_png.parent.mkdir(parents=True, exist_ok=True)
    canvas.save(output_png, format="PNG", optimize=True)
    diff_pixels = sum(
        1 for bp, ap in zip(before_img.getdata(), after_img.getdata()) if bp != ap
    )
    return {
        "output": str(output_png),
        "width": canvas.width,
        "height": canvas.height,
        "changedPixelRatio": round(diff_pixels / float(max(1, w * h)), 4),
    }


def capture_html_screenshot(chromium: str, html_file: Path, png_out: Path, width: int, height: int, dark: bool) -> None:
    """Capture a deterministic local file:// HTML screenshot via headless Chrome/Chromium."""
    import tempfile

    png_out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="shaft-allure-chrome-") as prof:
        flags = [
            chromium,
            "--headless=new",
            "--no-sandbox",
            "--no-zygote",
            "--disable-gpu",
            "--disable-dev-shm-usage",
            "--disable-extensions",
            "--no-first-run",
            "--hide-scrollbars",
            f"--user-data-dir={prof}",
            "--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1",
            f"--window-size={width},{height}",
            f"--screenshot={png_out}",
        ]
        if dark:
            flags.extend(["--force-dark-mode", "--blink-settings=preferredColorScheme=0"])
        flags.append(html_file.resolve().as_uri())
        subprocess.run(flags, check=True, capture_output=True, timeout=30)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify or capture side-by-side Allure Caliber Before/After screenshots.")
    parser.add_argument("--verify-pr-body", action="store_true", help="Validate PR_BODY contains Before/After screenshots when theme files change.")
    parser.add_argument("--base-ref", default=_normalize_base_ref(os.environ.get("GITHUB_BASE_REF", "origin/main")), help="Base git ref for changed-file detection.")
    parser.add_argument("--changed-file", action="append", default=[], help="Explicit changed path(s) override.")
    parser.add_argument("--before", type=Path, help="Path to BEFORE screenshot PNG for side-by-side stitching.")
    parser.add_argument("--after", type=Path, help="Path to AFTER screenshot PNG for side-by-side stitching.")
    parser.add_argument("--out", type=Path, help="Output path for stitched [BEFORE | AFTER] PNG.")
    parser.add_argument("--label", default="Light", help="Title label displayed in the stitched header bar (e.g. Light or Dark).")
    parser.add_argument("--dark", action="store_true", help="Render the stitched header bar and gutter in Caliber dark obsidian tokens.")
    args = parser.parse_args(argv)

    if args.verify_pr_body:
        try:
            changed = args.changed_file or _git_changed_paths(args.base_ref)
            allure_diff: str | None = None
            if not args.changed_file and ALLURE_MANAGER_PATH in {p.strip().replace("\\", "/") for p in changed}:
                allure_diff = _git_file_diff(args.base_ref, ALLURE_MANAGER_PATH)
        except RuntimeError as exc:
            print(f"ERROR: {exc}", file=sys.stderr)
            return 1
        pr_body = os.environ.get("PR_BODY", "")
        errors = validate_pr_body_visual_evidence(pr_body, changed, allure_manager_diff=allure_diff)
        if errors:
            for err in errors:
                print(f"ERROR: {err}", file=sys.stderr)
            return 1
        print(json.dumps({"status": "ok", "watchedChanged": touches_watched_theme_surface(changed, allure_manager_diff=allure_diff)}))
        return 0

    if args.before or args.after or args.out:
        if not (args.before and args.after and args.out):
            parser.error("--before, --after, and --out must all be provided together")
        dark_mode = args.dark or ("dark" in args.label.lower())
        result = stitch_side_by_side_png(args.before, args.after, args.out, args.label, dark=dark_mode)
        print(json.dumps(result))
        return 0

    parser.print_help()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
