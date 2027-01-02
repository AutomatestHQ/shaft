package com.shaft.tools.io.internal;

import com.shaft.tools.internal.support.ReportHtmlTheme;

import java.io.IOException;
import java.io.InputStream;
import java.util.Base64;

/**
 * Package-private holder for Caliber Design System v2.1 ({@code caliber-v1}) Allure 3.34.1
 * dual-theme CSS tokens, cached inline SVG lockups/symbols, and bidirectional theme sync script.
 */
final class AllureCaliberThemeAssets {
    private AllureCaliberThemeAssets() {
    }

    private static final String DARK_THEME_COLOR_TOKENS = """
              color-scheme: dark;
              --caliber-surface-l0: #0f172a;
              --caliber-surface-l1: #162033;
              --caliber-surface-l2: #1e293b;
              --color-text-primary: #ffffff;
              --color-text-secondary: #cbd5e1;
              --color-text-muted: #94a3b8;
              --color-text-inverse: #ffffff;
              --color-text-inverse-secondary: #cbd5e1;
              --color-text-on-accent: #ffffff;
              --color-icon-primary: #ffffff;
              --color-icon-secondary: #cbd5e1;
              --color-icon-muted: #94a3b8;
              --color-border-subtle: rgba(203, 213, 225, 0.12);
              --color-border-default: #334155;
              --color-border-medium: #64748b;
              --color-border-control: #64748b;
              --color-border-strong: #cbd5e1;
              --color-focus-ring: #38bdf8;
              --color-control-bg: rgba(203, 213, 225, 0.08);
              --color-control-bg-hover: rgba(203, 213, 225, 0.14);
              --color-control-bg-active: #1e293b;
              --color-control-bg-ghost-hover: rgba(56, 189, 248, 0.14);
              --color-control-bg-ghost-active: rgba(56, 189, 248, 0.24);
              --color-nav-item-bg-hover: rgba(0, 85, 150, 0.22);
              --color-nav-item-bg-active: rgba(0, 85, 150, 0.34);
              --color-nav-item-bg-active-hover: rgba(0, 85, 150, 0.44);
              --color-nav-item-text-active: #ffffff;
              --color-nav-item-icon-active: #38bdf8;
              --color-row-bg-hover: rgba(203, 213, 225, 0.06);
              --color-row-bg-selected: rgba(0, 85, 150, 0.26);
              --color-row-bg-selected-hover: rgba(0, 85, 150, 0.34);
              --color-sorter-fg-active: #38bdf8;
              --color-link-text: #38bdf8;
              --color-link-text-hover: #cbd5e1;
              --color-link-text-active: #94a3b8;
              --color-intent-primary-bg: #005596;
              --color-intent-primary-bg-hover: #1e293b;
              --color-intent-primary-bg-active: #162033;
              --color-intent-primary-bg-subtle: rgba(56, 189, 248, 0.16);
              --color-intent-primary-border: #38bdf8;
              --color-intent-primary-text: #38bdf8;
              --color-intent-primary-on-bg: #ffffff;
              --color-intent-success-bg: #14804a;
              --color-intent-success-bg-hover: #116b3e;
              --color-intent-success-bg-active: #0d5430;
              --color-intent-success-bg-subtle: rgba(104, 211, 145, 0.16);
              --color-intent-success-border: #68d391;
              --color-intent-success-text: #68d391;
              --color-intent-success-on-bg: #ffffff;
              --color-intent-danger-bg: #c53030;
              --color-intent-danger-bg-hover: #9b2c2c;
              --color-intent-danger-bg-active: #822727;
              --color-intent-danger-bg-subtle: rgba(254, 178, 178, 0.16);
              --color-intent-danger-border: #feb2b2;
              --color-intent-danger-text: #feb2b2;
              --color-intent-danger-on-bg: #ffffff;
              --color-intent-warning-bg: #8a5a0a;
              --color-intent-warning-bg-hover: #744210;
              --color-intent-warning-bg-active: #5c340c;
              --color-intent-warning-bg-subtle: rgba(246, 224, 94, 0.16);
              --color-intent-warning-border: #f6e05e;
              --color-intent-warning-text: #f6e05e;
              --color-intent-warning-on-bg: #ffffff;
              --color-intent-info-bg: #005596;
              --color-intent-info-bg-hover: #1e293b;
              --color-intent-info-bg-active: #162033;
              --color-intent-info-bg-subtle: rgba(56, 189, 248, 0.16);
              --color-intent-info-border: #38bdf8;
              --color-intent-info-text: #38bdf8;
              --color-intent-info-on-bg: #ffffff;
              --color-status-passed-bg: #14804a;
              --color-status-passed-bg-subtle: rgba(104, 211, 145, 0.16);
              --color-status-passed-border: #68d391;
              --color-status-passed-chart: #22c55e;
              --color-status-passed-chart-fill: rgba(34, 197, 94, 0.24);
              --color-status-passed-on-bg: #ffffff;
              --color-status-passed-text: #68d391;
              --color-status-failed-bg: #c53030;
              --color-status-failed-bg-subtle: rgba(254, 178, 178, 0.16);
              --color-status-failed-border: #feb2b2;
              --color-status-failed-chart: #f87171;
              --color-status-failed-chart-fill: rgba(248, 113, 113, 0.24);
              --color-status-failed-on-bg: #ffffff;
              --color-status-failed-text: #feb2b2;
              --color-status-broken-bg: #8a5a0a;
              --color-status-broken-bg-subtle: rgba(246, 224, 94, 0.16);
              --color-status-broken-border: #f6e05e;
              --color-status-broken-chart: #f6e05e;
              --color-status-broken-chart-fill: rgba(246, 224, 94, 0.22);
              --color-status-broken-on-bg: #ffffff;
              --color-status-broken-text: #f6e05e;
              --color-status-skipped-bg: #334155;
              --color-status-skipped-bg-subtle: rgba(203, 213, 225, 0.14);
              --color-status-skipped-border: #64748b;
              --color-status-skipped-chart: #94a3b8;
              --color-status-skipped-chart-fill: rgba(148, 163, 184, 0.22);
              --color-status-skipped-on-bg: #f8fafc;
              --color-status-skipped-text: #cbd5e1;
              --color-status-unknown-bg: #005596;
              --color-status-unknown-bg-subtle: rgba(56, 189, 248, 0.16);
              --color-status-unknown-border: #38bdf8;
              --color-status-unknown-chart: #38bdf8;
              --color-status-unknown-chart-fill: rgba(56, 189, 248, 0.22);
              --color-status-unknown-on-bg: #ffffff;
              --color-status-unknown-text: #38bdf8;
              --color-chart-categorical-1: #38bdf8;
              --color-chart-categorical-2: #005596;
              --color-chart-categorical-3: #22c55e;
              --color-chart-categorical-4: #f6e05e;
              --color-chart-categorical-5: #f87171;
              --color-chart-categorical-6: #cbd5e1;
              --color-chart-categorical-7: #94a3b8;
              --color-chart-categorical-8: #68d391;
              --color-chart-categorical-9: #feb2b2;
              --color-chart-categorical-10: #64748b;
              --color-chart-categorical-11: #f8fafc;
              --color-chart-categorical-12: #334155;
              --color-chart-categorical-13: #14804a;
              --color-chart-categorical-14: #b7791f;
              --color-chart-heatmap-low: #162033;
              --color-chart-heatmap-mid: #1e293b;
              --color-chart-heatmap-mid-strong: #005596;
              --color-chart-heatmap-high: #38bdf8;
              --color-chart-trend-cumulative: #f8fafc;
              --color-chart-trend-per-run: #38bdf8;
              --color-tag-default-bg: #1e293b;
              --color-tag-default-text: #ffffff;
            """;

    static final String ALLURE_THEME_COLORS_STYLE = """
            <style id="shaft-allure-theme-colors">
            :root {
              color-scheme: light dark;
              --caliber-font-display: 'Caliber Display', 'Roboto Slab', -apple-system, BlinkMacSystemFont, sans-serif;
              --caliber-font-text: 'Caliber Text', 'IBM Plex Sans', 'Lato', 'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
              --caliber-font-mono: 'IBM Plex Mono', 'JetBrains Mono', ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
              --font-sans: var(--caliber-font-text);
              --font-mono: var(--caliber-font-mono);
            }
            :root[data-theme="light"] {
              color-scheme: light;
            }
            :root:not([data-theme="dark"]) {
              --caliber-surface-l0: #ffffff;
              --caliber-surface-l1: #f8fafc;
              --caliber-surface-l2: #f1f5f9;
              --color-text-primary: #00335c;
              --color-text-secondary: #0f172a;
              --color-text-muted: #475569;
              --color-text-inverse: #ffffff;
              --color-text-inverse-secondary: #cbd5e1;
              --color-text-on-accent: #ffffff;
              --color-icon-primary: #00335c;
              --color-icon-secondary: #475569;
              --color-icon-muted: #64748b;
              --color-border-subtle: rgba(0, 51, 92, 0.10);
              --color-border-default: #cbd5e1;
              --color-border-medium: #64748b;
              --color-border-control: #64748b;
              --color-border-strong: #00335c;
              --color-focus-ring: #005596;
              --color-control-bg: rgba(203, 213, 225, 0.55);
              --color-control-bg-hover: rgba(203, 213, 225, 0.75);
              --color-control-bg-active: rgba(203, 213, 225, 0.92);
              --color-control-bg-ghost-hover: rgba(0, 85, 150, 0.08);
              --color-control-bg-ghost-active: rgba(0, 85, 150, 0.14);
              --color-nav-item-bg-hover: rgba(0, 85, 150, 0.08);
              --color-nav-item-bg-active: rgba(0, 85, 150, 0.14);
              --color-nav-item-bg-active-hover: rgba(0, 85, 150, 0.20);
              --color-nav-item-text-active: #005596;
              --color-nav-item-icon-active: #005596;
              --color-row-bg-hover: rgba(0, 85, 150, 0.06);
              --color-row-bg-selected: rgba(0, 85, 150, 0.10);
              --color-row-bg-selected-hover: rgba(0, 85, 150, 0.14);
              --color-sorter-fg-active: #005596;
              --color-link-text: #005596;
              --color-link-text-hover: #00335c;
              --color-link-text-active: #0f172a;
              --color-intent-primary-bg: #005596;
              --color-intent-primary-bg-hover: #00335c;
              --color-intent-primary-bg-active: #0f172a;
              --color-intent-primary-bg-subtle: rgba(0, 85, 150, 0.10);
              --color-intent-primary-border: #005596;
              --color-intent-primary-text: #005596;
              --color-intent-primary-on-bg: #ffffff;
              --color-intent-success-bg: #14804a;
              --color-intent-success-bg-hover: #116b3e;
              --color-intent-success-bg-active: #0d5430;
              --color-intent-success-bg-subtle: rgba(20, 128, 74, 0.12);
              --color-intent-success-border: #14804a;
              --color-intent-success-text: #14804a;
              --color-intent-success-on-bg: #ffffff;
              --color-intent-danger-bg: #c53030;
              --color-intent-danger-bg-hover: #9b2c2c;
              --color-intent-danger-bg-active: #822727;
              --color-intent-danger-bg-subtle: rgba(197, 48, 48, 0.12);
              --color-intent-danger-border: #c53030;
              --color-intent-danger-text: #c53030;
              --color-intent-danger-on-bg: #ffffff;
              --color-intent-warning-bg: #8a5a0a;
              --color-intent-warning-bg-hover: #744210;
              --color-intent-warning-bg-active: #5c340c;
              --color-intent-warning-bg-subtle: rgba(183, 121, 31, 0.14);
              --color-intent-warning-border: #b7791f;
              --color-intent-warning-text: #8a5a0a;
              --color-intent-warning-on-bg: #ffffff;
              --color-intent-info-bg: #005596;
              --color-intent-info-bg-hover: #00335c;
              --color-intent-info-bg-active: #0f172a;
              --color-intent-info-bg-subtle: rgba(0, 85, 150, 0.10);
              --color-intent-info-border: #005596;
              --color-intent-info-text: #005596;
              --color-intent-info-on-bg: #ffffff;
              --color-status-passed-bg: #14804a;
              --color-status-passed-bg-subtle: rgba(20, 128, 74, 0.12);
              --color-status-passed-border: #14804a;
              --color-status-passed-chart: #14804a;
              --color-status-passed-chart-fill: rgba(20, 128, 74, 0.22);
              --color-status-passed-on-bg: #ffffff;
              --color-status-passed-text: #14804a;
              --color-status-failed-bg: #c53030;
              --color-status-failed-bg-subtle: rgba(197, 48, 48, 0.12);
              --color-status-failed-border: #c53030;
              --color-status-failed-chart: #c53030;
              --color-status-failed-chart-fill: rgba(197, 48, 48, 0.22);
              --color-status-failed-on-bg: #ffffff;
              --color-status-failed-text: #c53030;
              --color-status-broken-bg: #8a5a0a;
              --color-status-broken-bg-subtle: rgba(183, 121, 31, 0.14);
              --color-status-broken-border: #b7791f;
              --color-status-broken-chart: #b7791f;
              --color-status-broken-chart-fill: rgba(183, 121, 31, 0.22);
              --color-status-broken-on-bg: #ffffff;
              --color-status-broken-text: #8a5a0a;
              --color-status-skipped-bg: #475569;
              --color-status-skipped-bg-subtle: rgba(71, 85, 105, 0.12);
              --color-status-skipped-border: #64748b;
              --color-status-skipped-chart: #64748b;
              --color-status-skipped-chart-fill: rgba(100, 116, 139, 0.22);
              --color-status-skipped-on-bg: #ffffff;
              --color-status-skipped-text: #475569;
              --color-status-unknown-bg: #00335c;
              --color-status-unknown-bg-subtle: rgba(0, 51, 92, 0.10);
              --color-status-unknown-border: #005596;
              --color-status-unknown-chart: #005596;
              --color-status-unknown-chart-fill: rgba(0, 85, 150, 0.20);
              --color-status-unknown-on-bg: #ffffff;
              --color-status-unknown-text: #00335c;
              --color-chart-categorical-1: #005596;
              --color-chart-categorical-2: #00335c;
              --color-chart-categorical-3: #14804a;
              --color-chart-categorical-4: #b7791f;
              --color-chart-categorical-5: #c53030;
              --color-chart-categorical-6: #475569;
              --color-chart-categorical-7: #64748b;
              --color-chart-categorical-8: #0f172a;
              --color-chart-categorical-9: #334155;
              --color-chart-categorical-10: #94a3b8;
              --color-chart-categorical-11: #116b3e;
              --color-chart-categorical-12: #8a5a0a;
              --color-chart-categorical-13: #9b2c2c;
              --color-chart-categorical-14: #cbd5e1;
              --color-chart-heatmap-low: #f1f5f9;
              --color-chart-heatmap-mid: #94a3b8;
              --color-chart-heatmap-mid-strong: #005596;
              --color-chart-heatmap-high: #00335c;
              --color-chart-trend-cumulative: #00335c;
              --color-chart-trend-per-run: #005596;
              --color-tag-default-bg: rgba(203, 213, 225, 0.65);
              --color-tag-default-text: #00335c;
            }
            @media (prefers-color-scheme: dark) {
              :root:not([data-theme="light"]) {
            """ + DARK_THEME_COLOR_TOKENS + """
              }
            }
            :root[data-theme="dark"] {
            """ + DARK_THEME_COLOR_TOKENS + """
            }
            @keyframes caliberConfirmPulse {
              0% { transform: scale(0.97); opacity: 0.85; }
              60% { transform: scale(1.02); opacity: 1; }
              100% { transform: scale(1); opacity: 1; }
            }
            @keyframes caliberOpticalIconSwap {
              0% { opacity: 0; transform: scale(0.9); }
              100% { opacity: 1; transform: scale(1); }
            }
            .caliber-confirm-pulse {
              animation: caliberConfirmPulse 220ms cubic-bezier(0.22, 1, 0.36, 1) both;
            }
            .caliber-optical-icon-swap {
              animation: caliberOpticalIconSwap 180ms cubic-bezier(0.22, 1, 0.36, 1) both;
            }
            </style>
            """;

    private static final class CaliberAssetHolder {
        private static final String LOCKUP_LIGHT_URI = loadResourceSvgDataUri("/images/shaft-lockup-light.svg");
        private static final String LOCKUP_DARK_URI = loadResourceSvgDataUri("/images/shaft-lockup-dark.svg");
        private static final String SYMBOL_LIGHT_URI = loadResourceSvgDataUri("/images/shaft-symbol-light.svg");
        private static final String SYMBOL_DARK_URI = loadResourceSvgDataUri("/images/shaft-symbol-dark.svg");
        private static final String HEADER_PATCH = buildHeaderButtonsPatch();
    }

    private static final String ALLURE_HEADER_BUTTONS_CSS_BODY = """
            :root:not([data-theme="dark"]) {
              --color-bg-canvas: #f8fafc;
              --color-bg-primary: #ffffff;
              --color-bg-secondary: #f8fafc;
              --color-bg-raised: #ffffff;
              --color-bg-neutral: #f1f5f9;
              --color-bg-overlay: rgba(15, 23, 42, 0.48);
              --color-bg-inverse-primary: #0f172a;
              --color-bg-inverse-raised: #162033;
            }

            @media (prefers-color-scheme: dark) {
              :root:not([data-theme="light"]) {
                --color-bg-canvas: #0f172a;
                --color-bg-primary: #162033;
                --color-bg-secondary: #0f172a;
                --color-bg-raised: #1e293b;
                --color-bg-neutral: #1e293b;
                --color-bg-overlay: rgba(15, 23, 42, 0.76);
                --color-bg-inverse-primary: #f8fafc;
                --color-bg-inverse-raised: #ffffff;
              }
            }

            :root[data-theme="dark"] {
              --color-bg-canvas: #0f172a;
              --color-bg-primary: #162033;
              --color-bg-secondary: #0f172a;
              --color-bg-raised: #1e293b;
              --color-bg-neutral: #1e293b;
              --color-bg-overlay: rgba(15, 23, 42, 0.76);
              --color-bg-inverse-primary: #f8fafc;
              --color-bg-inverse-raised: #ffffff;
            }

            html, body {
              margin: 0;
              padding: 0;
              max-width: 100%;
              overflow-x: clip;
              min-height: 100svh;
              background-color: var(--color-bg-canvas, #f8fafc);
              color: var(--color-text-primary, #00335c);
              font-family: var(--caliber-font-text, 'Caliber Text', 'IBM Plex Sans', sans-serif);
              font-synthesis: none;
            }

            #app {
              min-height: 100svh;
              background-color: var(--color-bg-canvas, #f8fafc);
              color: var(--color-text-primary, #00335c);
              font-family: var(--caliber-font-text, 'Caliber Text', 'IBM Plex Sans', sans-serif);
            }

            h1, h2, h3,
            [class*="reportName"],
            [class*="heading"],
            [data-testid*="report-title"] {
              font-family: var(--caliber-font-display, 'Caliber Display', sans-serif);
              letter-spacing: 0.02em;
              line-height: 1.15;
            }

            #allure-app-loader,
            .allure-app-loader {
              background: var(--color-bg-canvas, #f8fafc) !important;
              color: var(--color-text-primary, #00335c) !important;
            }

            code,
            pre,
            [class*="stacktrace"],
            [class*="stack-trace"],
            [data-testid*="stacktrace"] {
              font-family: var(--caliber-font-mono, 'IBM Plex Mono', 'JetBrains Mono', ui-monospace, monospace);
            }

            .duration,
            .summary-widget__stats,
            .statistic__value,
            .tree__duration,
            [class*="duration"],
            [class*="statistic"],
            [data-testid*="duration"],
            [data-testid*="count"] {
              font-variant-numeric: tabular-nums slashed-zero;
            }

            #shaft-header-buttons {
              display: flex;
              justify-content: flex-end;
              align-items: center;
              flex-wrap: wrap;
              gap: 10px;
              box-sizing: border-box;
              padding-block: 10px;
              padding-inline: 24px;
              text-align: start;
              font-family: var(--caliber-font-text, inherit);
              background: var(--caliber-surface-l0, #ffffff);
              border-bottom: 1px solid var(--color-border-default, #cbd5e1);
            }

            :root[data-theme="light"] #shaft-header-buttons {
              background: var(--caliber-surface-l0, #ffffff);
              border-bottom-color: #cbd5e1;
            }

            .shaft-header-brand {
              display: inline-flex;
              align-items: center;
              line-height: 0;
              width: 144px;
              height: 32px;
              aspect-ratio: 1077.8 / 240;
              margin-inline-end: auto;
              flex: 0 0 auto;
            }

            .shaft-header-lockup {
              display: block;
              width: 144px;
              height: 32px;
              aspect-ratio: 1077.8 / 240;
              object-fit: contain;
            }

            .shaft-header-lockup--dark {
              display: none;
            }

            @media (prefers-color-scheme: dark) {
              :root:not([data-theme="light"]) #shaft-header-buttons {
                background: var(--caliber-surface-l0, #0f172a);
                border-bottom-color: #334155;
              }

              :root:not([data-theme="light"]) .shaft-header-brand {
                border-color: transparent;
              }

              :root:not([data-theme="light"]) .shaft-header-lockup--light {
                display: none;
              }

              :root:not([data-theme="light"]) .shaft-header-lockup--dark {
                display: block;
              }
            }

            :root[data-theme="dark"] #shaft-header-buttons {
              background: var(--caliber-surface-l0, #0f172a);
              border-bottom-color: #334155;
            }

            :root[data-theme="dark"] .shaft-header-brand {
              border-color: transparent;
            }

            :root[data-theme="dark"] .shaft-header-lockup--light {
              display: none;
            }

            :root[data-theme="dark"] .shaft-header-lockup--dark {
              display: block;
            }

            .shaft-theme-select {
              padding-block: 5px;
              padding-inline: 12px;
              border-radius: 999px;
              box-sizing: border-box;
              font-family: var(--caliber-font-text, inherit);
              font-size: 13px;
              font-weight: 600;
              line-height: 1.2;
              background: var(--color-control-bg, rgba(203, 213, 225, 0.55));
              color: var(--color-text-primary, #00335c);
              border: 1px solid var(--color-border-control, #64748b);
              cursor: pointer;
            }

            .shaft-theme-select:focus-visible {
              outline: 2px solid var(--color-focus-ring, #005596);
              outline-offset: 2px;
            }

            .shaft-theme-select option {
              background: var(--caliber-surface-l0, #ffffff);
              color: #0f172a;
            }

            @media (prefers-color-scheme: dark) {
              :root:not([data-theme="light"]) .shaft-theme-select option {
                background: var(--caliber-surface-l1, #162033);
                color: #ffffff;
              }
            }

            :root[data-theme="dark"] .shaft-theme-select option {
              background: var(--caliber-surface-l1, #162033);
              color: #ffffff;
            }

            .shaft-header-btn {
              display: inline-flex;
              align-items: center;
              gap: 6px;
              box-sizing: border-box;
              padding-block: 6px;
              padding-inline: 14px;
              border-radius: 999px;
              font-family: var(--caliber-font-text, inherit);
              font-size: 13px;
              font-weight: 600;
              line-height: 1.2;
              white-space: nowrap;
              text-decoration: none;
              cursor: pointer;
              transition: background-color 150ms cubic-bezier(0.22, 1, 0.36, 1), border-color 150ms cubic-bezier(0.22, 1, 0.36, 1), transform 100ms cubic-bezier(0.22, 1, 0.36, 1);
            }

            .shaft-theme-select[data-caliber-state="pending"],
            .shaft-header-btn[data-caliber-state="pending"],
            #shaft-overview-toggle[data-caliber-state="pending"],
            [data-caliber-async][data-caliber-state="pending"] {
              opacity: 0.72;
              cursor: progress;
              pointer-events: none;
            }

            .shaft-theme-select[data-caliber-state="confirmed"],
            .shaft-header-btn[data-caliber-state="confirmed"],
            #shaft-overview-toggle[data-caliber-state="confirmed"],
            [data-caliber-async][data-caliber-state="confirmed"] {
              animation: caliberConfirmPulse 220ms cubic-bezier(0.22, 1, 0.36, 1) both;
            }

            .shaft-theme-select[data-caliber-state="error"],
            .shaft-header-btn[data-caliber-state="error"],
            #shaft-overview-toggle[data-caliber-state="error"],
            [data-caliber-async][data-caliber-state="error"] {
              border-color: var(--color-intent-danger-border, #c53030);
            }

            .shaft-header-btn:active {
              transform: scale(0.97);
            }

            .shaft-header-btn:focus-visible {
              outline: 2px solid var(--color-focus-ring, #005596);
              outline-offset: 2px;
            }

            .shaft-header-btn--primary {
              background: var(--color-intent-primary-bg, #005596);
              color: var(--color-intent-primary-on-bg, #ffffff);
              border: 1px solid var(--color-border-control, #64748b);
            }

            .shaft-header-btn--primary:active {
              background: var(--color-intent-primary-bg-active, #0f172a);
            }

            .shaft-header-btn--secondary {
              background: var(--color-control-bg, rgba(203, 213, 225, 0.55));
              color: var(--color-text-primary, #00335c);
              border: 1px solid var(--color-border-control, #64748b);
            }

            .shaft-header-btn--secondary:active {
              background: var(--color-control-bg-active, rgba(203, 213, 225, 0.92));
            }

            @media (hover: hover) and (pointer: fine) {
              .shaft-header-btn--primary:hover {
                background: var(--color-intent-primary-bg-hover, #00335c);
              }

              .shaft-header-btn--secondary:hover {
                background: var(--color-control-bg-hover, rgba(203, 213, 225, 0.75));
              }
            }

            .shaft-header-btn-star {
              font-size: 13px;
              line-height: 1;
            }

            @media (max-width: 480px) {
              #shaft-header-buttons {
                padding-block: 8px;
                padding-inline: 12px;
                gap: 6px;
                max-width: 100%;
              }

              .shaft-header-brand,
              .shaft-header-lockup {
                width: 126px;
                height: 28px;
              }

              .shaft-theme-select,
              .shaft-header-btn {
                min-height: 40px;
                max-width: 100%;
                padding-block: 5px;
                padding-inline: 10px;
                font-size: 12px;
              }
            }

            @media (prefers-reduced-motion: reduce) {
              *, *::before, *::after {
                animation-duration: 0ms !important;
                animation-iteration-count: 1 !important;
                transition-duration: 0ms !important;
              }
            }
            """;

    private static String escapeJsSingleQuoted(String value) {
        return value.replace("\\", "\\\\")
                .replace("'", "\\'")
                .replace("\r", "")
                .replace("\n", "");
    }

    private static String buildThemeScript() {
        String lightFavicon = escapeJsSingleQuoted(ReportHtmlTheme.caliberFaviconDataUri());
        String darkFavicon = escapeJsSingleQuoted(CaliberAssetHolder.SYMBOL_DARK_URI);
        String lightSymbol = escapeJsSingleQuoted(CaliberAssetHolder.SYMBOL_LIGHT_URI);
        String darkSymbol = escapeJsSingleQuoted(CaliberAssetHolder.SYMBOL_DARK_URI);
        return """
                <script id="shaft-theme-script">
                (function () {
                  var root = document.documentElement;
                  var select = document.getElementById('shaft-theme-select');
                  var shaftKey = 'shaft-report-theme';
                  var allureKey = 'theme';
                  var syncing = false;
                  var themeObserver = null;
                  var lightFavicon = '__SHAFT_LIGHT_FAVICON__';
                  var darkFavicon = '__SHAFT_DARK_FAVICON__';
                  var lightSymbol = '__SHAFT_LIGHT_SYMBOL__';
                  var darkSymbol = '__SHAFT_DARK_SYMBOL__';
                  var frameSelector = '#shaft-overview-frame, iframe.attachment__iframe, iframe.shaft-allure-html-preview';"""
                .replace("__SHAFT_LIGHT_FAVICON__", lightFavicon)
                .replace("__SHAFT_DARK_FAVICON__", darkFavicon)
                .replace("__SHAFT_LIGHT_SYMBOL__", lightSymbol)
                .replace("__SHAFT_DARK_SYMBOL__", darkSymbol)
                + "\n"
                + """
                  function effectiveTheme(mode) {
                    if (mode === 'dark' || mode === 'light') { return mode; }
                    return (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches) ? 'dark' : 'light';
                  }
                  function currentMode() {
                    var attr = root.getAttribute('data-theme');
                    return (attr === 'dark' || attr === 'light') ? attr : 'system';
                  }
                  function syncBrandChrome(mode) {
                    var eff = effectiveTheme(mode);
                    var fav = eff === 'dark' ? darkFavicon : lightFavicon;
                    var sym = eff === 'dark' ? darkSymbol : lightSymbol;
                    var iconLink = document.querySelector('link[rel*="icon"]');
                    if (!iconLink && document.head) {
                      iconLink = document.createElement('link');
                      iconLink.rel = 'icon';
                      document.head.appendChild(iconLink);
                    }
                    if (iconLink && iconLink.getAttribute('href') !== fav) {
                      iconLink.setAttribute('type', 'image/svg+xml');
                      iconLink.setAttribute('href', fav);
                    }
                    var loaderSvg = document.querySelector('#allure-app-loader svg, .allure-app-loader svg');
                    if (loaderSvg && loaderSvg.parentElement && !loaderSvg.getAttribute('data-shaft-caliber')) {
                      var img = document.createElement('img');
                      img.src = sym;
                      img.width = 48;
                      img.height = 48;
                      img.alt = 'SHAFT Engine';
                      img.setAttribute('data-shaft-caliber', 'true');
                      loaderSvg.replaceWith(img);
                    }
                    if (window.allureReportOptions && typeof window.allureReportOptions === 'object') {
                      var optLogo = String(window.allureReportOptions.logo || '');
                      if (!optLogo || optLogo === 'caliber' || optLogo.indexOf('shaft_report_logo.png') >= 0
                          || optLogo === lightSymbol || optLogo === darkSymbol) {
                        window.allureReportOptions.logo = sym;
                      }
                    }
                    document.querySelectorAll('#app img').forEach(function (el) {
                      var s = el.getAttribute('src') || '';
                      if (s.indexOf('shaft_report_logo.png') >= 0 || s === lightSymbol || s === darkSymbol) {
                        if (s !== sym) {
                          el.setAttribute('src', sym);
                          el.classList.remove('caliber-optical-icon-swap');
                          void el.offsetWidth;
                          el.classList.add('caliber-optical-icon-swap');
                          if (el._caliberSwapTimer) { window.clearTimeout(el._caliberSwapTimer); }
                          el._caliberSwapTimer = window.setTimeout(function () {
                            el.classList.remove('caliber-optical-icon-swap');
                          }, 220);
                        }
                      }
                    });
                  }
                  function syncOverviewFrame(mode) {
                    var frame = document.getElementById('shaft-overview-frame');
                    try {
                      if (frame && frame.contentDocument && frame.contentDocument.documentElement) {
                        var docRoot = frame.contentDocument.documentElement;
                        if (mode === 'system') { docRoot.removeAttribute('data-theme'); }
                        else { docRoot.setAttribute('data-theme', mode); }
                      }
                    } catch (e) {}
                  }
                  function postThemeToFrame(frame, mode) {
                    var eff = effectiveTheme(mode);
                    try {
                      if (frame && frame.contentWindow) {
                        frame.contentWindow.postMessage({ shaftTraceTheme: eff }, '*');
                      }
                    } catch (e) {}
                  }
                  function bindFrameSync(frame) {
                    if (!frame || frame.getAttribute('data-shaft-theme-bound') === 'true') { return; }
                    frame.setAttribute('data-shaft-theme-bound', 'true');
                    var syncOne = function () {
                      var m = currentMode();
                      if (frame.id === 'shaft-overview-frame') { syncOverviewFrame(m); }
                      else { postThemeToFrame(frame, m); }
                    };
                    frame.addEventListener('load', syncOne);
                    syncOne();
                  }
                  function syncAllFrames(mode) {
                    var activeMode = mode || currentMode();
                    syncBrandChrome(activeMode);
                    syncOverviewFrame(activeMode);
                    document.querySelectorAll(frameSelector).forEach(function (frame) {
                      bindFrameSync(frame);
                      if (frame.id !== 'shaft-overview-frame') { postThemeToFrame(frame, activeMode); }
                    });
                  }
                  function persistTheme(valid) {
                    try {
                      localStorage.setItem(shaftKey, valid);
                      localStorage.setItem(allureKey, valid === 'system' ? 'auto' : valid);
                    } catch (e) {}
                  }
                  function applyMode(mode, persist) {
                    var normalized = mode === 'auto' ? 'system' : mode;
                    var valid = (normalized === 'dark' || normalized === 'light') ? normalized : 'system';
                    syncing = true;
                    try {
                      if (valid === 'system') { root.removeAttribute('data-theme'); }
                      else { root.setAttribute('data-theme', valid); }
                      if (select) { select.value = valid; }
                      if (persist) { persistTheme(valid); }
                      syncAllFrames(valid);
                    } finally {
                      if (themeObserver) { themeObserver.takeRecords(); }
                      syncing = false;
                    }
                    return valid;
                  }
                  function triggerCaliberAction(el) {
                    if (!el || el.getAttribute('data-caliber-state') === 'pending') { return; }
                    if (el._caliberTimer) { window.clearTimeout(el._caliberTimer); }
                    el.setAttribute('data-caliber-async', 'true');
                    el.setAttribute('data-caliber-state', 'pending');
                    window.requestAnimationFrame(function () {
                      el.setAttribute('data-caliber-state', 'confirmed');
                      el._caliberTimer = window.setTimeout(function () {
                        if (el.getAttribute('data-caliber-state') === 'confirmed') {
                          el.setAttribute('data-caliber-state', 'idle');
                        }
                      }, 1200);
                    });
                  }
                  window.shaftSyncThemeFrames = syncAllFrames;
                  var initial = 'system';
                  var hasSaved = false;
                  try {
                    var savedShaft = localStorage.getItem(shaftKey);
                    var savedAllure = localStorage.getItem(allureKey);
                    hasSaved = Boolean(savedShaft || savedAllure);
                    var configured = (window.allureReportOptions && window.allureReportOptions.theme)
                      || root.getAttribute('data-theme');
                    initial = savedShaft || (savedAllure === 'auto' ? 'system' : savedAllure)
                      || (configured === 'dark' || configured === 'light' ? configured : 'system');
                  } catch (e) {}
                  applyMode(initial, hasSaved);
                  if (select) {
                    select.addEventListener('change', function () {
                      applyMode(select.value, true);
                      triggerCaliberAction(select);
                    });
                  }
                  document.addEventListener('click', function (ev) {
                    var t = ev.target && ev.target.closest ? ev.target.closest('#shaft-overview-toggle, #app button[aria-label*="filter" i], #app button[aria-label*="export" i], #app button[aria-label*="copy" i]') : null;
                    if (t) { triggerCaliberAction(t); }
                  }, true);
                  document.addEventListener('DOMContentLoaded', function () { syncAllFrames(); });
                  if (window.MutationObserver) {
                    themeObserver = new MutationObserver(function (records) {
                      if (!syncing) {
                        for (var i = 0; i < records.length; i++) {
                          if (records[i].type === 'attributes' && records[i].target === root && records[i].attributeName === 'data-theme') {
                            var externalAttr = root.getAttribute('data-theme');
                            var nextMode = (externalAttr === 'dark' || externalAttr === 'light') ? externalAttr : 'system';
                            syncing = true;
                            try {
                              if (select) { select.value = nextMode; }
                              persistTheme(nextMode);
                              syncAllFrames(nextMode);
                            } finally {
                              syncing = false;
                            }
                            break;
                          }
                        }
                      }
                      syncBrandChrome(currentMode());
                      document.querySelectorAll(frameSelector).forEach(bindFrameSync);
                    });
                    themeObserver.observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'data-theme'] });
                  }
                  if (window.matchMedia) {
                    var mq = window.matchMedia('(prefers-color-scheme: dark)');
                    var onChange = function () {
                      if (!root.hasAttribute('data-theme')) { applyMode('system', false); }
                    };
                    if (mq.addEventListener) { mq.addEventListener('change', onChange); }
                    else if (mq.addListener) { mq.addListener(onChange); }
                  }
                })();
                </script>
                """;
    }

    private static String buildHeaderButtonsPatch() {
        return "<style id=\"shaft-header-buttons-style\">\n"
                + ReportHtmlTheme.caliberDuoFontFaceCss()
                + ALLURE_HEADER_BUTTONS_CSS_BODY
                + "</style>\n"
                + "<div id=\"" + AllureManagerThemePatches.ALLURE_HEADER_BUTTONS_ID + "\">"
                + "<span class=\"shaft-header-brand\" data-geometry=\"caliber-v1\" data-product=\"shaft\">"
                + "<img class=\"shaft-header-lockup shaft-header-lockup--light\" src=\"" + CaliberAssetHolder.LOCKUP_LIGHT_URI
                + "\" width=\"144\" height=\"32\" alt=\"SHAFT logo\">"
                + "<img class=\"shaft-header-lockup shaft-header-lockup--dark\" src=\"" + CaliberAssetHolder.LOCKUP_DARK_URI
                + "\" width=\"144\" height=\"32\" alt=\"\" aria-hidden=\"true\">"
                + "</span>"
                + "<select id=\"shaft-theme-select\" class=\"shaft-theme-select\" aria-label=\"Color theme mode\">"
                + "<option value=\"system\">Theme: System</option>"
                + "<option value=\"light\">Theme: Light</option>"
                + "<option value=\"dark\">Theme: Dark</option>"
                + "</select>"
                + "<a class=\"shaft-header-btn shaft-header-btn--primary\" href=\"https://docs.automatest.org\""
                + " target=\"_blank\" rel=\"noopener\">User Guide</a>"
                + "<a class=\"shaft-header-btn shaft-header-btn--secondary\" href=\"https://github.com/AutomatestHQ/shaft\""
                + " target=\"_blank\" rel=\"noopener\" aria-label=\"Star SHAFT on GitHub\">"
                + "<span class=\"shaft-header-btn-star\" aria-hidden=\"true\">&#9733;</span> Star SHAFT</a>"
                + "</div>"
                + buildThemeScript();
    }

    static String allureHeaderButtonsPatch() {
        return CaliberAssetHolder.HEADER_PATCH;
    }

    static String shaftLockupLightDataUri() {
        return CaliberAssetHolder.LOCKUP_LIGHT_URI;
    }

    static String shaftLockupDarkDataUri() {
        return CaliberAssetHolder.LOCKUP_DARK_URI;
    }

    static String shaftCaliberSymbolLightDataUri() {
        return CaliberAssetHolder.SYMBOL_LIGHT_URI;
    }

    static String shaftCaliberSymbolDarkDataUri() {
        return CaliberAssetHolder.SYMBOL_DARK_URI;
    }

    private static String loadResourceSvgDataUri(String resourcePath) {
        try (InputStream svg = AllureCaliberThemeAssets.class.getResourceAsStream(resourcePath)) {
            if (svg == null) {
                throw new IllegalStateException("Bundled SHAFT Caliber SVG resource is missing: " + resourcePath);
            }
            return "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(svg.readAllBytes());
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to embed SHAFT Caliber SVG resource: " + resourcePath, exception);
        }
    }
}
