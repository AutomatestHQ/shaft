#!/usr/bin/env python3
"""Real E2E acceptance gate for shaft-dashboard UI, Caliber v2.1 tokens, WCAG 2.2 AA, and slim core (#8872, #8874)."""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import socket
import subprocess  # nosec B404 - invokes resolved java/chromium executables with fixed argv
import sys
import tempfile
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))
WEB_DIR = ROOT / "shaft-dashboard/src/main/resources/com/shaft/dashboard/web"
BANNED_HEXES = ("#C4162A", "#526378")
REQUIRED_CSS_TOKENS = ("#0F172A", "#005596", "#38BDF8", "#64748B", "prefers-reduced-motion")


def audit_web_assets(web_dir: Path = WEB_DIR) -> list[str]:
    """Static Caliber v2.1 token and banned-hex audit on dashboard web assets."""
    errors: list[str] = []
    if not web_dir.is_dir():
        return [f"Missing dashboard web directory: {web_dir}"]
    styles_path = web_dir / "styles.css"
    if not styles_path.is_file():
        return [f"Missing stylesheet: {styles_path}"]
    styles = styles_path.read_text(encoding="utf-8")
    for token in REQUIRED_CSS_TOKENS:
        if token.lower() not in styles.lower():
            errors.append(f"styles.css missing required Caliber v2.1 / WCAG token: {token}")
    for asset in sorted(web_dir.glob("*")):
        if not asset.is_file() or asset.suffix not in {".css", ".html", ".js"}:
            continue
        text = asset.read_text(encoding="utf-8")
        for banned in BANNED_HEXES:
            if re.search(re.escape(banned), text, re.IGNORECASE):
                errors.append(f"{asset.name} contains banned non-Caliber hex {banned}")
    return errors


def _pick_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


def _http_get(url: str, *, headers: dict[str, str] | None = None) -> tuple[int, dict[str, str], bytes]:
    req = urllib.request.Request(url, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:  # nosec B310 - 127.0.0.1 loopback only
            return resp.status, {k.lower(): v for k, v in resp.headers.items()}, resp.read()
    except urllib.error.HTTPError as err:
        return err.code, {k.lower(): v for k, v in err.headers.items()}, err.read()


def _wait_for_server(base_url: str, proc: subprocess.Popen[str], timeout_sec: float = 20.0) -> tuple[str, str]:
    deadline = time.monotonic() + timeout_sec
    last_err = ""
    while time.monotonic() < deadline:
        if proc.poll() is not None:
            out = (proc.stdout.read() if proc.stdout else "") or ""
            raise RuntimeError(f"Dashboard server exited prematurely (rc={proc.returncode}): {out}")
        try:
            status, _hdrs, body = _http_get(base_url + "/")
            if status == 200:
                html = body.decode("utf-8", errors="replace")
                m = re.search(r'<meta\s+name="shaft-token"\s+content="([^"]+)"', html)
                return html, (m.group(1) if m else "")
        except OSError as exc:
            last_err = str(exc)
        time.sleep(0.25)
    raise RuntimeError(f"Timed out waiting for dashboard server at {base_url}: {last_err}")


def _run_cli(java: str, jar: Path, args: list[str]) -> subprocess.CompletedProcess[str]:
    return subprocess.run(  # nosec B603 - resolved java executable with explicit argv
        [java, "-jar", str(jar), *args],
        stdin=subprocess.DEVNULL,
        capture_output=True,
        text=True,
        timeout=30,
        check=False,
    )


def verify_theme_cli_roundtrip(java: str, jar: Path, repo: Path) -> list[str]:
    """Verify init-theme passes --validate-theme and failing contrast exits 1."""
    errors: list[str] = []
    good_theme = repo / "caliber-theme.json"
    init_res = _run_cli(java, jar, ["init-theme", "--output", str(good_theme), "--json"])
    if init_res.returncode != 0 or not good_theme.is_file():
        return [f"init-theme failed (rc={init_res.returncode}): {init_res.stderr or init_res.stdout}"]

    val_good = _run_cli(java, jar, ["--repo", str(repo), "--validate-theme", str(good_theme), "--json"])
    if val_good.returncode != 0:
        errors.append(f"init-theme output failed --validate-theme: {val_good.stdout}{val_good.stderr}")

    bad_theme = repo / "bad-theme.json"
    bad_theme.write_text(
        json.dumps({"accentColor": "#EEEEEE", "accentDarkColor": "#111827", "direction": "rtl"}),
        encoding="utf-8",
    )
    val_bad = _run_cli(java, jar, ["--repo", str(repo), "--validate-theme", str(bad_theme), "--json"])
    if val_bad.returncode == 0:
        errors.append("failing contrast theme unexpectedly passed --validate-theme")
    else:
        try:
            payload = json.loads(val_bad.stdout)
            if payload.get("valid") is not False or not payload.get("findings"):
                errors.append(f"expected structured contrast findings JSON, got: {val_bad.stdout}")
        except json.JSONDecodeError:
            errors.append(f"invalid JSON from --validate-theme on failing theme: {val_bad.stdout}")
    return errors


def _seed_temp_repo(repo: Path) -> Path:
    (repo / "pom.xml").write_text("<project><modelVersion>4.0.0</modelVersion></project>\n", encoding="utf-8")
    report_dir = repo / "target/allure-report"
    report_dir.mkdir(parents=True, exist_ok=True)
    (report_dir / "index.html").write_text(
        "<!doctype html><html><head><title>Allure</title></head><body><h1>Allure</h1></body></html>\n",
        encoding="utf-8",
    )
    rtl_theme = repo / "rtl-theme.json"
    rtl_theme.write_text(
        json.dumps({
            "title": "RTL Acceptance Dashboard",
            "accentColor": "#005596",
            "accentDarkColor": "#38BDF8",
            "direction": "rtl",
            "defaultTheme": "dark",
        }),
        encoding="utf-8",
    )
    return rtl_theme


def _verify_live_http_endpoints(base_url: str, token: str, html: str) -> list[str]:
    errors: list[str] = []
    if 'data-product="shaft"' not in html:
        errors.append("GET / HTML missing SHAFT Caliber brand mark")
    hdrs = {"X-SHAFT-Token": token} if token else {}

    st_cfg, _h, cfg_raw = _http_get(base_url + "/api/config", headers=hdrs)
    if st_cfg != 200:
        errors.append(f"GET /api/config returned {st_cfg}")
    else:
        cfg = json.loads(cfg_raw.decode("utf-8"))
        brand = cfg.get("brand") or {}
        if brand.get("direction") != "rtl":
            errors.append(f"Expected RTL brand.direction='rtl', got {brand.get('direction')!r}")
        if brand.get("accentColor") != "#005596":
            errors.append(f"Expected brand.accentColor='#005596', got {brand.get('accentColor')!r}")

    st_an, _h, an_raw = _http_get(base_url + "/api/results/analytics", headers=hdrs)
    if st_an != 200:
        errors.append(f"GET /api/results/analytics returned {st_an}")
    else:
        analytics = json.loads(an_raw.decode("utf-8"))
        if analytics.get("doctorAvailable") is not False:
            errors.append(
                f"Expected slim standalone JAR to report doctorAvailable=false, got {analytics.get('doctorAvailable')!r}"
            )
        if not analytics.get("doctorUnavailableHint"):
            errors.append("Slim standalone analytics missing doctorUnavailableHint")

    st_zip, zip_hdrs, zip_raw = _http_get(base_url + "/api/results/allure-export", headers=hdrs)
    if st_zip != 200 or "zip" not in zip_hdrs.get("content-type", ""):
        errors.append(f"GET /api/results/allure-export failed: status={st_zip}, ct={zip_hdrs.get('content-type')!r}")
    else:
        with tempfile.NamedTemporaryFile(suffix=".zip", delete=False) as tf:
            tf.write(zip_raw)
            zip_path = Path(tf.name)
        try:
            with zipfile.ZipFile(zip_path) as zf:
                if "index.html" not in zf.namelist():
                    errors.append(f"Allure export ZIP missing index.html: {zf.namelist()}")
        finally:
            zip_path.unlink(missing_ok=True)
    return errors


def _run_headless_chromium_checks(base_url: str, *, require_browser: bool) -> list[str]:
    node = shutil.which("node")
    chrome = (
        shutil.which("google-chrome")
        or shutil.which("google-chrome-stable")
        or shutil.which("chromium")
        or shutil.which("chromium-browser")
    )
    if not chrome:
        if require_browser:
            return ["Headless Chromium executable not found for --require-browser"]
        print("dashboard-ui-acceptance: Chromium binary not found; skipped browser DOM probe.")
        return []
    if not node:
        if require_browser:
            return ["Node.js executable not found for --require-browser"]
        return []

    cdp_port = _pick_free_port()
    with tempfile.TemporaryDirectory(prefix="shaft-dash-chrome-", ignore_cleanup_errors=True) as prof:
        chrome_proc = subprocess.Popen(  # nosec B603 - resolved browser executable with fixed flags
            [
                chrome,
                "--headless=new",
                "--no-sandbox",
                "--disable-gpu",
                "--disable-dev-shm-usage",
                f"--remote-debugging-port={cdp_port}",
                "--remote-allow-origins=*",
                f"--user-data-dir={prof}",
                "about:blank",
            ],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        try:
            ws_url = _wait_for_cdp_ws(cdp_port)
            return _evaluate_dom_via_node_cdp(node, ws_url, base_url)
        finally:
            chrome_proc.terminate()
            try:
                chrome_proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                chrome_proc.kill()
                chrome_proc.wait(timeout=5)


def _wait_for_cdp_ws(cdp_port: int, timeout_sec: float = 15.0) -> str:
    deadline = time.monotonic() + timeout_sec
    while time.monotonic() < deadline:
        try:
            st, _h, body = _http_get(f"http://127.0.0.1:{cdp_port}/json/list")
            if st == 200:
                targets = json.loads(body.decode("utf-8"))
                for t in targets:
                    if t.get("type") == "page" and t.get("webSocketDebuggerUrl"):
                        return str(t["webSocketDebuggerUrl"])
        except OSError:
            # CDP port not listening yet; retry until deadline.
            time.sleep(0.2)
            continue
        time.sleep(0.2)
    raise RuntimeError(f"Timed out waiting for headless Chromium CDP on port {cdp_port}")


_CDP_EVAL_SCRIPT = r"""
const wsUrl = process.argv[1];
const targetUrl = process.argv[2];
const ws = new WebSocket(wsUrl);
let seq = 0;
const pending = new Map();
function send(method, params = {}) {
  return new Promise((resolve, reject) => {
    const id = ++seq;
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });
}
ws.onmessage = (ev) => {
  const msg = JSON.parse(String(ev.data));
  if (msg.id && pending.has(msg.id)) {
    const { resolve, reject } = pending.get(msg.id);
    pending.delete(msg.id);
    if (msg.error) reject(new Error(msg.error.message || JSON.stringify(msg.error)));
    else resolve(msg.result);
  }
};
ws.onerror = (err) => { console.error(err); process.exit(1); };
ws.onopen = async () => {
  try {
    await send('Page.enable');
    await send('Runtime.enable');
    await send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
    await send('Page.navigate', { url: targetUrl });
    await new Promise(r => setTimeout(r, 1500));
    const evalRes = await send('Runtime.evaluate', {
      returnByValue: true,
      awaitPromise: true,
      expression: `(async () => {
        const parseRgb = (s) => {
          const m = String(s || '').match(/rgba?\\((\\d+),\\s*(\\d+),\\s*(\\d+)(?:,\\s*([\\d.]+))?\\)/);
          if (!m) return null;
          if (m[4] !== undefined && parseFloat(m[4]) === 0) return null;
          return [+m[1], +m[2], +m[3]];
        };
        const lum = ([r, g, b]) => {
          const f = (v) => { const c = v / 255; return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4); };
          return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b);
        };
        const ratio = (a, b) => {
          const l1 = lum(a), l2 = lum(b);
          return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
        };
        const dir = document.documentElement.dir;
        const bodyStyle = getComputedStyle(document.body);
        const bodyFg = parseRgb(bodyStyle.color);
        const bodyBg = parseRgb(bodyStyle.backgroundColor);
        const bodyContrast = (bodyFg && bodyBg) ? ratio(bodyFg, bodyBg) : 0;
        const navTabs = Array.from(document.querySelectorAll('.nav-tab'));
        const centers = navTabs.map(el => { const r = el.getBoundingClientRect(); return r.top + r.height / 2; });
        const maxHeaderDelta = centers.length > 1 ? Math.max(...centers) - Math.min(...centers) : 0;
        let cls = 0;
        const entries = performance.getEntriesByType('layout-shift') || [];
        for (const e of entries) { if (!e.hadRecentInput) cls += e.value || 0; }
        return { dir, bodyContrast, maxHeaderDelta, cls, title: document.title };
      })()`
    });
    const base = evalRes.result.value;
    await send('Emulation.setEmulatedMedia', {
      features: [{ name: 'prefers-reduced-motion', value: 'reduce' }]
    });
    const rmRes = await send('Runtime.evaluate', {
      returnByValue: true,
      expression: `getComputedStyle(document.querySelector('.nav-tab')).transitionDuration`
    });
    base.reducedMotionTransition = rmRes.result.value;
    console.log(JSON.stringify(base));
    ws.close();
    process.exit(0);
  } catch (e) {
    console.error(String(e));
    ws.close();
    process.exit(1);
  }
};
"""


def _evaluate_dom_via_node_cdp(node: str, ws_url: str, base_url: str) -> list[str]:
    proc = subprocess.run(  # nosec B603 - resolved node executable with inline CDP probe
        [node, "-e", _CDP_EVAL_SCRIPT, ws_url, base_url + "/"],
        stdin=subprocess.DEVNULL,
        capture_output=True,
        text=True,
        timeout=30,
        check=False,
    )
    if proc.returncode != 0:
        return [f"Headless Chromium CDP probe failed: {proc.stderr or proc.stdout}"]
    metrics = json.loads(proc.stdout.strip().splitlines()[-1])
    errors: list[str] = []
    if metrics.get("dir") != "rtl":
        errors.append(f"DOM documentElement.dir expected 'rtl', got {metrics.get('dir')!r}")
    if float(metrics.get("bodyContrast", 0.0)) < 4.5:
        errors.append(f"Computed body text contrast {metrics.get('bodyContrast'):.2f}:1 < 4.5:1")
    if float(metrics.get("maxHeaderDelta", 99.0)) > 1.5:
        errors.append(f"Optical header nav alignment delta {metrics.get('maxHeaderDelta'):.2f}px > 1.5px")
    if float(metrics.get("cls", 1.0)) > 0.0:
        errors.append(f"Cumulative Layout Shift {metrics.get('cls')} > 0")
    rm_dur = str(metrics.get("reducedMotionTransition", "")).strip().lower()
    if not _is_zero_css_duration(rm_dur):
        errors.append(f"prefers-reduced-motion transitionDuration expected <=0.01s, got {rm_dur!r}")
    print(f"dashboard-ui-acceptance DOM metrics: {json.dumps(metrics)}")
    return errors


def _is_zero_css_duration(raw: str) -> bool:
    m = re.fullmatch(r"([0-9]+(?:\.[0-9]+)?)(m?s)", raw)
    if not m:
        return False
    val = float(m.group(1))
    seconds = val / 1000.0 if m.group(2) == "ms" else val
    return seconds <= 0.01


def run_live_acceptance(jar: Path, *, require_browser: bool = False) -> list[str]:
    """Boot the slim standalone dashboard JAR and run full HTTP + optional Chromium acceptance."""
    java = shutil.which("java")
    if not java:
        return ["java executable not found on PATH"]
    if not jar.is_file():
        return [f"Standalone JAR not found: {jar}"]

    errors: list[str] = []
    with tempfile.TemporaryDirectory(prefix="shaft-dash-accept-") as tmp:
        repo = Path(tmp)
        rtl_theme = _seed_temp_repo(repo)
        errors.extend(verify_theme_cli_roundtrip(java, jar, repo))

        port = _pick_free_port()
        base_url = f"http://127.0.0.1:{port}"
        proc = subprocess.Popen(  # nosec B603 - resolved java executable with explicit argv
            [
                java,
                "-DheadlessExecution=true",
                "-jar",
                str(jar),
                "--repo",
                str(repo),
                "--port",
                str(port),
                "--no-open",
                "--theme-config",
                str(rtl_theme),
            ],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            env={**os.environ, "JAVA_TOOL_OPTIONS": ""},
        )
        try:
            html, token = _wait_for_server(base_url, proc)
            errors.extend(_verify_live_http_endpoints(base_url, token, html))
            errors.extend(_run_headless_chromium_checks(base_url, require_browser=require_browser))
        finally:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=5)
    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, default=None, help="Path to shaft-dashboard-*-standalone.jar")
    parser.add_argument("--static-only", action="store_true", help="Run only static Caliber v2.1 asset checks")
    parser.add_argument("--require-browser", action="store_true", help="Fail if headless Chromium is unavailable")
    args = parser.parse_args(argv)

    errors = audit_web_assets()
    if not args.static_only:
        jar = args.jar
        if jar is None:
            from scripts.ci.check_dashboard_jar_size import find_standalone_jar
            jar = find_standalone_jar(ROOT / "shaft-dashboard/target")
        errors.extend(run_live_acceptance(jar, require_browser=args.require_browser))

    if errors:
        for err in errors:
            print(f"::error::{err}", file=sys.stderr)
        return 1
    print("dashboard-ui-acceptance OK")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
