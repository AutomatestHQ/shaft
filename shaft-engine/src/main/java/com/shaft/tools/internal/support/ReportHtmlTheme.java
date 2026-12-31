package com.shaft.tools.internal.support;

import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;
import java.util.Locale;

/**
 * Shared CSS tokens for SHAFT-generated offline HTML reports.
 */
public final class ReportHtmlTheme {
    private static final class FontCssHolder {
        private static final String CSS = loadCaliberDuoFontFaceCss();
    }

    private static final String CALIBER_MARK_SVG = """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024" data-geometry="caliber-v1" data-product="shaft" role="img" aria-label="SHAFT Engine">\
            <rect width="1024" height="1024" rx="220" fill="#FFFFFF"/>\
            <path fill="#00335C" d="M 288 256 L 368 176 H 748 L 840 268 V 356 H 696 V 316 H 392 Z"/>\
            <path fill="#00335C" d="M 736 768 L 656 848 H 276 L 184 756 V 668 H 328 V 708 H 632 Z"/>\
            <path fill="#005596" d="M 184 352 L 256 280 L 840 618 V 672 L 768 744 L 184 406 Z"/>\
            </svg>""";

    private static final String CALIBER_FAVICON_DATA_URI =
            "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 32 32'%3E"
                    + "%3Crect width='32' height='32' rx='7.5' fill='%23FFFFFF' stroke='%23CBD5E1' stroke-width='1'/%3E"
                    + "%3Cg transform='scale(0.03125)'%3E"
                    + "%3Cpath fill='%2300335C' d='M 288 256 L 368 176 H 748 L 840 268 V 356 H 696 V 316 H 392 Z'/%3E"
                    + "%3Cpath fill='%2300335C' d='M 736 768 L 656 848 H 276 L 184 756 V 668 H 328 V 708 H 632 Z'/%3E"
                    + "%3Cpath fill='%23005596' d='M 184 352 L 256 280 L 840 618 V 672 L 768 744 L 184 406 Z'/%3E"
                    + "%3C/g%3E%3C/svg%3E";

    private ReportHtmlTheme() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Returns the inline Caliber v2.0 ({@code caliber-v1}) two-tone SHAFT SVG mark.
     *
     * @return self-contained SVG markup with zero external network references
     */
    public static String caliberMarkSvg() {
        return CALIBER_MARK_SVG;
    }

    /**
     * Returns the offline {@code 32x32} {@code rx="7.5"} Caliber SHAFT favicon data URI.
     *
     * @return SVG data URI for generated HTML report favicons
     */
    public static String caliberFaviconDataUri() {
        return CALIBER_FAVICON_DATA_URI;
    }

    /**
     * Returns offline {@code @font-face} rules with inlined base64 WOFF2 data for the full
     * verified Caliber Duo v1.0.0 suite ({@code CaliberDisplay-Bold}, {@code CaliberDisplay-SemiBold},
     * {@code CaliberText-Medium}, {@code CaliberText-Regular}).
     *
     * @return self-contained {@code @font-face} CSS with zero external network references
     */
    public static String caliberDuoFontFaceCss() {
        return FontCssHolder.CSS;
    }

    private static String loadCaliberDuoFontFaceCss() {
        return woff2FontFace("Caliber Display", 700, "/fonts/CaliberDisplay-Bold.woff2")
                + woff2FontFace("Caliber Display", 600, "/fonts/CaliberDisplay-SemiBold.woff2")
                + woff2FontFace("Caliber Text", 500, "/fonts/CaliberText-Medium.woff2")
                + woff2FontFace("Caliber Text", 400, "/fonts/CaliberText-Regular.woff2");
    }

    static String woff2FontFace(String family, int weight, String resourcePath) {
        return woff2FontFace(family, weight, ReportHtmlTheme.class.getResourceAsStream(resourcePath), resourcePath);
    }

    static String woff2FontFace(String family, int weight, InputStream resource, String resourcePath) {
        if (resource == null) {
            throw new IllegalStateException("Bundled Caliber Duo font resource is missing: " + resourcePath);
        }
        try (InputStream in = resource) {
            String b64 = Base64.getEncoder().encodeToString(in.readAllBytes());
            return "@font-face { font-family: '" + family + "'; "
                    + "src: url('data:font/woff2;base64," + b64 + "') format('woff2'); "
                    + "font-weight: " + weight + "; font-style: normal; font-display: swap; }\n";
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load bundled Caliber Duo font: " + resourcePath, e);
        }
    }

    /**
     * Returns the self-contained SHAFT report stylesheet.
     *
     * @return CSS stylesheet for generated reports
     */
    public static String style() {
        return """
                :root {
                  color-scheme: light dark;
                  --caliber-font-display: 'Caliber Display', 'Roboto Slab', -apple-system, BlinkMacSystemFont, sans-serif;
                  --caliber-font-text: 'Caliber Text', 'IBM Plex Sans', 'Lato', 'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
                  --caliber-font-mono: 'IBM Plex Mono', 'JetBrains Mono', ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
                  --caliber-header-tracking: 0.02em;
                  --caliber-lockup-gap-ratio: 0.35;
                  --shaft-primary: #005596;
                  --shaft-primary-rgb: 0, 85, 150;
                  --shaft-deep: #00335c;
                  --shaft-deep-alt: #0f172a;
                  --shaft-muted: #cbd5e1;
                  --shaft-on-dark: #ffffff;
                  --shaft-on-primary: #ffffff;
                  --shaft-bg: #f8fafc;
                  --shaft-surface: #ffffff;
                  --shaft-surface-alt: #f1f5f9;
                  --shaft-text: #0f172a;
                  --shaft-text-muted: #475569;
                  --shaft-border: #cbd5e1;
                  --shaft-control-border: #64748b;
                  --shaft-link: #005596;
                  --shaft-focus-ring: #005596;
                  --shaft-pass: #14804a;
                  --shaft-warn: #b7791f;
                  --shaft-fail: #c53030;
                  --shaft-shadow: 0 18px 45px rgba(15, 23, 42, .12);
                }
                :root[data-theme="light"] {
                  color-scheme: light;
                }
                @media (prefers-color-scheme: dark) {
                  :root:not([data-theme="light"]) {
                    color-scheme: dark;
                    --shaft-primary: #005596;
                    --shaft-primary-rgb: 0, 85, 150;
                    --shaft-deep: #0f172a;
                    --shaft-deep-alt: #1e293b;
                    --shaft-muted: #cbd5e1;
                    --shaft-on-dark: #ffffff;
                    --shaft-on-primary: #ffffff;
                    --shaft-bg: #0f172a;
                    --shaft-surface: #162033;
                    --shaft-surface-alt: #1e293b;
                    --shaft-text: #ffffff;
                    --shaft-text-muted: #cbd5e1;
                    --shaft-border: #334155;
                    --shaft-control-border: #64748b;
                    --shaft-link: #38bdf8;
                    --shaft-focus-ring: #38bdf8;
                    --shaft-pass: #68d391;
                    --shaft-warn: #f6e05e;
                    --shaft-fail: #feb2b2;
                    --shaft-shadow: 0 18px 45px rgba(0, 0, 0, .34);
                  }
                }
                :root[data-theme="dark"] {
                  color-scheme: dark;
                  --shaft-primary: #005596;
                  --shaft-primary-rgb: 0, 85, 150;
                  --shaft-deep: #0f172a;
                  --shaft-deep-alt: #1e293b;
                  --shaft-muted: #cbd5e1;
                  --shaft-on-dark: #ffffff;
                  --shaft-on-primary: #ffffff;
                  --shaft-bg: #0f172a;
                  --shaft-surface: #162033;
                  --shaft-surface-alt: #1e293b;
                  --shaft-text: #ffffff;
                  --shaft-text-muted: #cbd5e1;
                  --shaft-border: #334155;
                  --shaft-control-border: #64748b;
                  --shaft-link: #38bdf8;
                  --shaft-focus-ring: #38bdf8;
                  --shaft-pass: #68d391;
                  --shaft-warn: #f6e05e;
                  --shaft-fail: #feb2b2;
                  --shaft-shadow: 0 18px 45px rgba(0, 0, 0, .34);
                }
                * { box-sizing: border-box; }
                html {
                  width: 100%;
                  min-width: 0;
                  overflow-x: hidden;
                }
                body {
                  margin: 0;
                  width: 100%;
                  min-width: 0;
                  overflow-x: hidden;
                  background: var(--shaft-bg);
                  color: var(--shaft-text);
                  font-family: var(--caliber-font-text);
                  font-synthesis: none;
                  font-size: 14px;
                  line-height: 1.48;
                }
                a { color: var(--shaft-link); font-weight: 600; text-decoration: none; }
                img, video, svg, canvas { max-width: 100%; height: auto; }
                .report-shell { width: 100%; min-height: 100svh; overflow-x: hidden; }
                .report-header {
                  background: linear-gradient(135deg, var(--shaft-deep), var(--shaft-deep-alt));
                  color: var(--shaft-on-dark);
                  padding: 22px 24px;
                }
                .report-header-inner {
                  width: 100%;
                  max-width: 1180px;
                  margin: 0 auto;
                  display: flex;
                  align-items: center;
                  gap: 14px;
                  min-width: 0;
                }
                .brand-mark {
                  width: 44px;
                  height: 44px;
                  display: inline-grid;
                  place-items: center;
                  flex: 0 0 auto;
                  border: 1px solid #cbd5e1;
                  border-radius: 10px;
                  background: #ffffff;
                  color: #00335c;
                  font-weight: 700;
                  overflow: hidden;
                }
                .brand-mark svg {
                  width: 100%;
                  height: 100%;
                  display: block;
                }
                h1, h2, h3 { margin: 0; line-height: 1.15; font-family: var(--caliber-font-display); }
                h1 { font-size: 24px; font-weight: 700; }
                h2 { font-size: 17px; font-weight: 700; }
                h3 { font-size: 15px; font-weight: 700; }
                .subtitle { margin: 5px 0 0; color: var(--shaft-muted); }
                .report-main {
                  width: 100%;
                  max-width: 1180px;
                  min-width: 0;
                  margin: 0 auto;
                  padding: 20px 24px max(32px, env(safe-area-inset-bottom));
                }
                .panel {
                  margin: 0 0 16px;
                  padding: 16px;
                  border: 1px solid var(--shaft-border);
                  border-radius: 8px;
                  background: var(--shaft-surface);
                  box-shadow: var(--shaft-shadow);
                }
                .metric-grid {
                  display: grid;
                  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
                  gap: 10px;
                  margin: 16px 0;
                }
                .metric-card {
                  padding: 14px;
                  border: 1px solid var(--shaft-border);
                  border-radius: 8px;
                  background: rgba(var(--shaft-primary-rgb), .05);
                }
                .metric-label {
                  color: var(--shaft-text-muted);
                  font-size: 12px;
                  font-weight: 600;
                  text-transform: uppercase;
                }
                .metric-value { margin-top: 4px; font-size: 24px; font-weight: 700; }
                .status-chip {
                  display: inline-flex;
                  align-items: center;
                  max-width: 100%;
                  min-height: 24px;
                  padding: 3px 9px;
                  border: 1px solid var(--shaft-border);
                  border-radius: 999px;
                  background: rgba(var(--shaft-primary-rgb), .08);
                  color: var(--shaft-text);
                  font-size: 12px;
                  font-weight: 700;
                  overflow-wrap: anywhere;
                }
                .status-chip.pass, .status-chip.passed { color: #14532d; background: rgba(20, 128, 74, .1); }
                .status-chip.warn, .status-chip.warning, .status-chip.skipped { color: #7c4a03; background: rgba(183, 121, 31, .12); }
                .status-chip.fail, .status-chip.failed, .status-chip.error { color: var(--shaft-fail); background: rgba(197, 48, 48, .1); }
                @media (prefers-color-scheme: dark) {
                  :root:not([data-theme="light"]) .status-chip.pass,
                  :root:not([data-theme="light"]) .status-chip.passed { color: var(--shaft-pass); }
                  :root:not([data-theme="light"]) .status-chip.warn,
                  :root:not([data-theme="light"]) .status-chip.warning,
                  :root:not([data-theme="light"]) .status-chip.skipped,
                  :root:not([data-theme="light"]) .status-chip.healed { color: var(--shaft-warn); }
                }
                :root[data-theme="dark"] .status-chip.pass,
                :root[data-theme="dark"] .status-chip.passed { color: var(--shaft-pass); }
                :root[data-theme="dark"] .status-chip.warn,
                :root[data-theme="dark"] .status-chip.warning,
                :root[data-theme="dark"] .status-chip.skipped,
                :root[data-theme="dark"] .status-chip.healed { color: var(--shaft-warn); }
                @media (prefers-color-scheme: dark) {
                  :root:not([data-theme="light"]) code,
                  :root:not([data-theme="light"]) button.secondary,
                  :root:not([data-theme="light"]) .forensics-drawer summary { color: #ffffff; }
                  :root:not([data-theme="light"]) a,
                  :root:not([data-theme="light"]) .checkpoint-test-link { color: var(--shaft-link); text-decoration: underline; text-decoration-color: var(--shaft-link); text-underline-offset: 2px; }
                }
                :root[data-theme="dark"] code,
                :root[data-theme="dark"] button.secondary,
                :root[data-theme="dark"] .forensics-drawer summary { color: #ffffff; }
                :root[data-theme="dark"] a,
                :root[data-theme="dark"] .checkpoint-test-link { color: var(--shaft-link); text-decoration: underline; text-decoration-color: var(--shaft-link); text-underline-offset: 2px; }
                .toolbar {
                  display: flex;
                  flex-wrap: wrap;
                  align-items: center;
                  gap: 10px;
                  margin: 12px 0;
                }
                input, select, button, textarea {
                  border: 1px solid var(--shaft-border);
                  border-radius: 8px;
                  color: var(--shaft-text);
                  font: inherit;
                }
                input, select, textarea { min-width: 0; background: var(--shaft-surface); border-color: var(--shaft-control-border); }
                input, select { min-height: 38px; padding: 8px 10px; }
                button {
                  min-height: 38px;
                  padding: 8px 12px;
                  background: var(--shaft-primary);
                  color: var(--shaft-on-primary);
                  border-color: var(--shaft-control-border);
                  font-weight: 700;
                  cursor: pointer;
                  transition: transform 100ms cubic-bezier(0.22, 1, 0.36, 1), opacity 100ms cubic-bezier(0.22, 1, 0.36, 1);
                }
                button:active { transform: scale(0.97); }
                button[data-caliber-state="pending"] {
                  opacity: 0.85;
                  cursor: progress;
                  pointer-events: none;
                  animation: caliberOpticalIconSwap 180ms cubic-bezier(0.22, 1, 0.36, 1) both;
                }
                button[data-caliber-state="confirmed"] {
                  animation: caliberConfirmPulse 220ms cubic-bezier(0.22, 1, 0.36, 1) both;
                }
                button[data-caliber-state="error"] { border-color: var(--shaft-fail); }
                button.secondary {
                  background: var(--shaft-surface);
                  color: var(--shaft-primary);
                  border-color: var(--shaft-control-border);
                }
                :where(a, button, input, select, textarea, summary):focus-visible {
                  outline: 2px solid var(--shaft-focus-ring);
                  outline-offset: 2px;
                }
                .table-wrap {
                  width: 100%;
                  max-width: 100%;
                  overflow-x: auto;
                  -webkit-overflow-scrolling: touch;
                  overflow-y: visible;
                  border: 1px solid var(--shaft-border);
                  border-radius: 8px;
                }
                table {
                  width: 100%;
                  max-width: 100%;
                  table-layout: fixed;
                  border-collapse: collapse;
                  background: var(--shaft-surface);
                }
                th, td {
                  padding: 10px 12px;
                  border-bottom: 1px solid var(--shaft-border);
                  text-align: start;
                  vertical-align: top;
                  overflow-wrap: anywhere;
                  word-break: break-word;
                }
                th {
                  background: rgba(var(--shaft-primary-rgb), .08);
                  color: var(--shaft-text);
                  font-size: 12px;
                  font-weight: 700;
                  text-transform: uppercase;
                }
                .metric-value, .donut-center, td, code { font-variant-numeric: tabular-nums slashed-zero; }
                pre, code {
                  font-family: var(--caliber-font-mono);
                }
                pre {
                  max-height: 62vh;
                  overflow: auto;
                  overflow-x: hidden;
                  padding: 12px;
                  border-radius: 8px;
                  background: var(--shaft-deep);
                  color: var(--shaft-on-dark);
                  white-space: pre-wrap;
                  overflow-wrap: anywhere;
                }
                code {
                  color: var(--shaft-primary);
                  overflow-wrap: anywhere;
                }
                details { border: 1px solid var(--shaft-border); border-radius: 8px; background: var(--shaft-surface); }
                summary { cursor: pointer; padding: 12px 14px; font-weight: 700; }
                details > div { padding: 0 14px 14px; }
                pre code { color: inherit; }
                .muted { color: var(--shaft-text-muted); }
                .warn { color: #7c4a03; font-weight: 700; }
                @media (prefers-color-scheme: dark) {
                  :root:not([data-theme="light"]) .warn { color: var(--shaft-warn); }
                }
                :root[data-theme="dark"] .warn { color: var(--shaft-warn); }
                .donut-wrap { position: relative; display: inline-grid; place-items: center; margin-top: 8px; }
                .donut-center {
                  position: absolute;
                  padding: 2px 9px;
                  border-radius: 999px;
                  background: var(--shaft-surface);
                  font-size: 18px;
                  font-weight: 700;
                  color: var(--shaft-text);
                }
                .chart-legend {
                  display: flex;
                  flex-wrap: wrap;
                  gap: 4px 14px;
                  margin-top: 10px;
                  font-size: 12px;
                  font-weight: 600;
                  color: var(--shaft-text-muted);
                }
                .legend-item { display: inline-flex; align-items: center; gap: 6px; }
                .legend-swatch {
                  display: inline-block;
                  width: 10px;
                  height: 10px;
                  border-radius: 2px;
                  flex: 0 0 auto;
                }
                .legend-swatch.pass { background: var(--shaft-pass); }
                .legend-swatch.fail { background: var(--shaft-fail); }
                .legend-swatch.warn { background: var(--shaft-warn); }
                .filter-pill {
                  display: inline-flex;
                  align-items: center;
                  gap: 6px;
                  min-height: 32px;
                  padding: 4px 12px;
                  border-radius: 999px;
                  border: 1px solid var(--shaft-control-border);
                  background: var(--shaft-surface);
                  color: var(--shaft-text);
                  font-size: 12px;
                  font-weight: 700;
                }
                .filter-pill.active {
                  background: var(--shaft-primary);
                  border-color: var(--shaft-control-border);
                  color: var(--shaft-on-primary);
                }
                .status-chip.healed { color: #7c4a03; background: rgba(183, 121, 31, .16); border-color: rgba(183, 121, 31, .42); }
                .copy-btn { min-height: 28px; padding: 4px 10px; font-size: 12px; }
                @keyframes caliberConfirmPulse {
                  0% { transform: scale(0.97); opacity: 0.85; }
                  60% { transform: scale(1.02); opacity: 1; }
                  100% { transform: scale(1); opacity: 1; }
                }
                @keyframes caliberOpticalIconSwap {
                  0% { opacity: 0; transform: scale(0.9); }
                  100% { opacity: 1; transform: scale(1); }
                }
                .caliber-confirm-pulse { animation: caliberConfirmPulse 220ms cubic-bezier(0.22, 1, 0.36, 1) both; }
                .caliber-optical-icon-swap { animation: caliberOpticalIconSwap 180ms cubic-bezier(0.22, 1, 0.36, 1) both; }
                @media (hover: hover) and (pointer: fine) {
                  a:hover { text-decoration: underline; }
                  button:hover { filter: brightness(.96); }
                  tr:hover td { background: rgba(var(--shaft-primary-rgb), .04); }
                }
                @media (max-width: 760px) {
                  .report-header-inner { align-items: flex-start; }
                  .report-main, .report-header { padding-inline: 14px; }
                  .metric-grid { grid-template-columns: 1fr; }
                }
                @media (max-width: 480px) {
                  .toolbar { width: 100%; }
                  .toolbar > * { max-width: 100%; }
                  button, input, select { min-height: 40px; }
                }
                @media (prefers-reduced-motion: reduce) {
                  *, *::before, *::after {
                    animation-duration: 0ms !important;
                    animation-iteration-count: 1 !important;
                    transition-duration: 0ms !important;
                  }
                }
                """;
    }

    /**
     * Escapes user-supplied text for safe embedding in generated report HTML.
     *
     * @param value raw text, or {@code null}
     * @return HTML-escaped text, never {@code null}
     */
    public static String escapeHtml(String value) {
        return value == null ? "" : value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    /**
     * Maps a report status to a CSS class suffix.
     *
     * @param status report status text
     * @return normalized status class
     */
    public static String statusClass(String status) {
        String value = status == null ? "" : status.toLowerCase(Locale.ROOT);
        if (value.contains("pass")) {
            return "passed";
        }
        if (value.contains("warn") || value.contains("skip") || value.contains("not_configured")) {
            return "warn";
        }
        if (value.contains("fail") || value.contains("error")) {
            return "failed";
        }
        return "neutral";
    }
}
