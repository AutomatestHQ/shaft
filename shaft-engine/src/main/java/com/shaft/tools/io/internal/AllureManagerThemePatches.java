package com.shaft.tools.io.internal;

import com.shaft.tools.internal.support.ReportHtmlTheme;
import com.shaft.tools.io.ReportManager;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Package-private helper holding Allure report HTML/CSS/JS theme patches and streaming
 * {@code index.html} marker scanning/rewriting logic.
 */
final class AllureManagerThemePatches {
    static final int INDEX_PATCH_BUFFER_SIZE = 64 * 1024;
    static final String ALLURE_ATTACHMENT_PREVIEW_FIX_ID = "shaft-allure-attachment-preview-fix";
    static final String ALLURE_ATTACHMENT_PREVIEW_SCRIPT_ID = "shaft-allure-attachment-preview-script";
    static final String ALLURE_THEME_COLORS_ID = "shaft-allure-theme-colors";
    static final String ALLURE_OVERVIEW_PANEL_ID = "shaft-overview-panel-style";
    static final String ALLURE_HEADER_BUTTONS_ID = "shaft-header-buttons";
    static final String ALLURE_APP_ROOT_TAG = "<div id=\"app\"";
    private static final int TELEMETRY_CARRY_SIZE = 4096;
    private static final int TELEMETRY_LOOKBEHIND = 256;
    private static final int TELEMETRY_LOOKAHEAD = 2560;
    private static final int TELEMETRY_INLINE_MAX = 2048;
    private static final byte[] GTAG_HOST_MARKER = "googletagmanager.com/gtag/js".getBytes(StandardCharsets.US_ASCII);
    private static final String SCRIPT_OPEN = "<script";
    private static final String SCRIPT_CLOSE = "</script>";
    private static final Pattern GTAG_INLINE_CONFIG = Pattern.compile("(?is)\\bdataLayer\\b[\\s\\S]*\\bgtag\\s*\\(\\s*[\"']config[\"']");
    private static final byte[] EMPTY_BYTES = new byte[0];

    record ByteRange(long start, long end) {
    }

    private AllureManagerThemePatches() {
    }

    static final String ALLURE_ATTACHMENT_PREVIEW_FIX_STYLE = """
            <style id="shaft-allure-attachment-preview-fix">
            .shaft-allure-image-modal {
              overflow-y: auto !important;
              overflow-x: hidden !important;
            }
            .shaft-allure-image-preview-wrapper {
              display: block !important;
              overflow: visible !important;
              width: 100% !important;
              height: auto !important;
              max-height: none !important;
            }
            .shaft-allure-image-preview {
              display: block !important;
              width: 100% !important;
              max-width: 100% !important;
              height: auto !important;
              max-height: none !important;
              object-fit: contain !important;
            }
            .shaft-allure-html-modal {
              overflow-y: auto !important;
              overflow-x: hidden !important;
            }
            .shaft-allure-html-preview-wrapper {
              display: block !important;
              overflow: hidden !important;
              width: 100% !important;
              height: min(78vh, 1000px) !important;
              max-width: 100% !important;
            }
            .shaft-allure-html-preview {
              display: block !important;
              width: 100% !important;
              min-width: 0 !important;
              height: 100% !important;
              border: 0 !important;
              background: #fff !important;
            }
            /* Allure 2's own inline (non-fullscreen) HTML attachment preview renders a bare
               <iframe class="attachment__iframe"> with only "width:100%" and no height in its
               shipped CSS — it collapses to the browser's ~150px default iframe height, showing as
               a compressed strip with a scrollbar until the user manually opens the "fullscreen"
               view (whose "attachment__iframe_fullscreen" modifier does set height:85vh). Verified
               against a real generated report's decoded CSS bundle (issue reported 2026-07-18).
               ":not()" keeps the existing fullscreen modifier's own sizing untouched. */
            .attachment__iframe:not(.attachment__iframe_fullscreen) {
              width: 100% !important;
              height: min(78vh, 1000px) !important;
              min-height: 400px !important;
            }
            </style>
            """;

    static final String ALLURE_ATTACHMENT_PREVIEW_FIX_SCRIPT = """
            <script id="shaft-allure-attachment-preview-script">
            (() => {
              const imageSelector = 'img[src^="blob:"], img[src^="data:image/"], img[src*="/attachments/"]';
              const htmlSelector = 'iframe[src^="blob:"], iframe[src*="/attachments/"]';
              const isModalRoot = (element) => {
                const style = window.getComputedStyle(element);
                const rect = element.getBoundingClientRect();
                const zIndex = Number.parseInt(style.zIndex, 10);
                return element.matches('[role="dialog"], [aria-modal="true"]')
                  || style.position === 'fixed'
                  || (['absolute', 'fixed'].includes(style.position)
                    && Number.isFinite(zIndex)
                    && zIndex > 10
                    && rect.width > window.innerWidth * 0.5
                    && rect.height > window.innerHeight * 0.5);
              };
              const findModalRoot = (element) => {
                for (let node = element.parentElement, depth = 0; node && depth < 16; node = node.parentElement, depth += 1) {
                  if (isModalRoot(node)) {
                    return node;
                  }
                }
                return null;
              };
              const markAncestors = (element, modalRoot, className) => {
                for (let node = element.parentElement, depth = 0; node && depth < 16; node = node.parentElement, depth += 1) {
                  const style = window.getComputedStyle(node);
                  const scrollableOverflow = ['auto', 'scroll'].includes(style.overflow)
                    || ['auto', 'scroll'].includes(style.overflowY);
                  const clippedOverflow = style.overflow === 'hidden' || style.overflowY === 'hidden';
                  if (node === modalRoot || scrollableOverflow || clippedOverflow) {
                    node.classList.add(className);
                  }
                  if (node === modalRoot) {
                    break;
                  }
                }
              };
              const patch = () => {
                document.querySelectorAll(imageSelector).forEach((img) => {
                  const modalRoot = findModalRoot(img);
                  if (!modalRoot) {
                    return;
                  }
                  img.classList.add('shaft-allure-image-preview');
                  if (img.parentElement) {
                    img.parentElement.classList.add('shaft-allure-image-preview-wrapper');
                  }
                  markAncestors(img, modalRoot, 'shaft-allure-image-modal');
                });
                document.querySelectorAll(htmlSelector).forEach((frame) => {
                  const modalRoot = findModalRoot(frame);
                  if (!modalRoot) {
                    return;
                  }
                  frame.classList.add('shaft-allure-html-preview');
                  if (frame.parentElement) {
                    frame.parentElement.classList.add('shaft-allure-html-preview-wrapper');
                  }
                  markAncestors(frame, modalRoot, 'shaft-allure-html-modal');
                });
              };
              new MutationObserver(patch).observe(document.documentElement, { childList: true, subtree: true });
              document.addEventListener('click', () => window.setTimeout(patch, 0), true);
              patch();
            })();
            </script>
            """;

    static final String ALLURE_THEME_COLORS_STYLE = """
            <style id="shaft-allure-theme-colors">
            :root {
              color-scheme: light dark;
              --caliber-font-text: 'Caliber Text', 'IBM Plex Sans', 'Lato', 'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
              --caliber-font-mono: 'IBM Plex Mono', 'JetBrains Mono', ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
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
              --color-border-default: rgba(0, 51, 92, 0.18);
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
              --color-link-text-hover: #005596;
              --color-link-text-active: #00335c;
              --color-intent-primary-bg: #005596;
              --color-intent-primary-bg-hover: #00335c;
              --color-intent-primary-bg-active: #0f172a;
              --color-intent-primary-text: #005596;
              --color-intent-primary-on-bg: #ffffff;
              --color-chart-categorical-1: #005596;
              --color-chart-categorical-2: #00335c;
              --color-chart-categorical-3: #94a3b8;
              --color-chart-categorical-4: #0f172a;
              --color-chart-categorical-5: #cbd5e1;
              --color-tag-default-bg: rgba(203, 213, 225, 0.65);
              --color-tag-default-text: #00335c;
            }
            @media (prefers-color-scheme: dark) {
              :root:not([data-theme="light"]) {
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
                --color-control-bg-ghost-hover: rgba(0, 85, 150, 0.18);
                --color-control-bg-ghost-active: rgba(0, 85, 150, 0.28);
                --color-nav-item-bg-hover: rgba(0, 85, 150, 0.18);
                --color-nav-item-bg-active: rgba(0, 85, 150, 0.28);
                --color-nav-item-bg-active-hover: rgba(0, 85, 150, 0.36);
                --color-nav-item-text-active: #ffffff;
                --color-nav-item-icon-active: #ffffff;
                --color-row-bg-hover: rgba(203, 213, 225, 0.06);
                --color-row-bg-selected: rgba(0, 85, 150, 0.24);
                --color-row-bg-selected-hover: rgba(0, 85, 150, 0.32);
                --color-sorter-fg-active: #ffffff;
                --color-link-text: #38bdf8;
                --color-link-text-hover: #cbd5e1;
                --color-link-text-active: #94a3b8;
                --color-intent-primary-bg: #005596;
                --color-intent-primary-bg-hover: #1e293b;
                --color-intent-primary-bg-active: #162033;
                --color-intent-primary-text: #ffffff;
                --color-intent-primary-on-bg: #ffffff;
                --color-chart-categorical-1: #005596;
                --color-chart-categorical-2: #cbd5e1;
                --color-chart-categorical-3: #1e293b;
                --color-chart-categorical-4: #ffffff;
                --color-chart-categorical-5: #94a3b8;
                --color-tag-default-bg: #1e293b;
                --color-tag-default-text: #ffffff;
              }
            }
            :root[data-theme="dark"] {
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
              --color-control-bg-ghost-hover: rgba(0, 85, 150, 0.18);
              --color-control-bg-ghost-active: rgba(0, 85, 150, 0.28);
              --color-nav-item-bg-hover: rgba(0, 85, 150, 0.18);
              --color-nav-item-bg-active: rgba(0, 85, 150, 0.28);
              --color-nav-item-bg-active-hover: rgba(0, 85, 150, 0.36);
              --color-nav-item-text-active: #ffffff;
              --color-nav-item-icon-active: #ffffff;
              --color-row-bg-hover: rgba(203, 213, 225, 0.06);
              --color-row-bg-selected: rgba(0, 85, 150, 0.24);
              --color-row-bg-selected-hover: rgba(0, 85, 150, 0.32);
              --color-sorter-fg-active: #ffffff;
              --color-link-text: #38bdf8;
              --color-link-text-hover: #cbd5e1;
              --color-link-text-active: #94a3b8;
              --color-intent-primary-bg: #005596;
              --color-intent-primary-bg-hover: #1e293b;
              --color-intent-primary-bg-active: #162033;
              --color-intent-primary-text: #ffffff;
              --color-intent-primary-on-bg: #ffffff;
              --color-chart-categorical-1: #005596;
              --color-chart-categorical-2: #cbd5e1;
              --color-chart-categorical-3: #1e293b;
              --color-chart-categorical-4: #ffffff;
              --color-chart-categorical-5: #94a3b8;
              --color-tag-default-bg: #1e293b;
              --color-tag-default-text: #ffffff;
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

    private static final String ALLURE_OVERVIEW_PANEL_STYLE = """
            <style id="shaft-overview-panel-style">
            #shaft-overview-toggle-wrap {
                position: fixed;
                right: 20px;
                bottom: max(16px, env(safe-area-inset-bottom));
                z-index: 2147483000;
            }

            #shaft-overview-toggle {
                font-family: inherit;
                font-size: 14px;
                font-weight: 600;
                line-height: 1.2;
                padding: 10px 18px;
                border: 1px solid var(--color-border-control, #64748b);
                border-radius: 999px;
                cursor: pointer;
                background: var(--color-intent-primary-bg);
                color: var(--color-intent-primary-on-bg);
                box-shadow: 0 4px 14px rgba(0, 0, 0, 0.3);
                transition: background-color 0.15s ease;
            }

            @media (hover: hover) and (pointer: fine) {
                #shaft-overview-toggle:hover {
                    background: var(--color-intent-primary-bg-hover);
                }

                #shaft-overview-close:hover {
                    background: var(--color-control-bg-hover);
                }
            }

            #shaft-overview-toggle:active {
                background: var(--color-intent-primary-bg-active);
            }

            #shaft-overview-toggle:focus-visible {
                outline: 2px solid var(--color-focus-ring);
                outline-offset: 2px;
            }

            #shaft-overview-backdrop {
                display: none;
                position: fixed;
                inset: 0;
                align-items: center;
                justify-content: center;
                padding: 24px;
                background: rgba(0, 0, 0, 0.5);
                z-index: 2147483001;
            }

            #shaft-overview-panel {
                position: relative;
                display: flex;
                flex-direction: column;
                width: min(1100px, 92vw);
                height: min(88svh, 900px);
                border: 1px solid var(--color-border-default);
                border-radius: 16px;
                background: var(--color-control-bg-active);
                box-shadow: 0 20px 60px rgba(0, 0, 0, 0.4);
                overflow: hidden;
            }

            #shaft-overview-close {
                position: absolute;
                top: 8px;
                right: 8px;
                z-index: 1;
                width: 40px;
                height: 40px;
                min-width: 40px;
                min-height: 40px;
                display: flex;
                align-items: center;
                justify-content: center;
                border: none;
                border-radius: 50%;
                cursor: pointer;
                font-size: 20px;
                line-height: 1;
                background: var(--color-control-bg);
                color: var(--color-icon-primary);
            }

            #shaft-overview-close:focus-visible {
                outline: 2px solid var(--color-focus-ring);
                outline-offset: 2px;
            }

            #shaft-overview-frame {
                flex: 1 1 auto;
                width: 100%;
                height: 100%;
                border: 0;
                border-radius: 15px;
                background: var(--caliber-surface-l1, #f8fafc);
            }

            @media (prefers-color-scheme: dark) {
                :root:not([data-theme="light"]) #shaft-overview-frame {
                    background: var(--caliber-surface-l0, #0f172a);
                }
            }

            :root[data-theme="dark"] #shaft-overview-frame {
                background: var(--caliber-surface-l0, #0f172a);
            }

            @media (max-width: 640px) {
                #shaft-overview-toggle {
                    padding: 8px 14px;
                    font-size: 13px;
                }

                #shaft-overview-close {
                    width: 44px;
                    height: 44px;
                    min-width: 44px;
                    min-height: 44px;
                }

                #shaft-overview-panel {
                    width: 96vw;
                    height: 92svh;
                }
            }

            @media (prefers-reduced-motion: reduce) {
                #shaft-overview-toggle,
                #shaft-overview-close {
                    transition-duration: 0ms !important;
                }
            }
            </style>
            """;

    private static final String ALLURE_OVERVIEW_PANEL_SCRIPT = """
            <script id="shaft-overview-panel-script">
            (function () {
                var toggle = document.getElementById('shaft-overview-toggle');
                var closeBtn = document.getElementById('shaft-overview-close');
                var backdrop = document.getElementById('shaft-overview-backdrop');
                var root = document.documentElement;

                if (!backdrop) return;

                function openPanel() {
                    backdrop.style.display = 'flex';
                    root.classList.add('shaft-overview-open');
                    if (window.shaftSyncThemeFrames) window.shaftSyncThemeFrames();
                }

                function closePanel() {
                    backdrop.style.display = 'none';
                    root.classList.remove('shaft-overview-open');
                }

                if (toggle) toggle.addEventListener('click', openPanel);
                if (closeBtn) closeBtn.addEventListener('click', closePanel);

                backdrop.addEventListener('click', function (event) {
                    if (event.target === backdrop) closePanel();
                });

                document.addEventListener('keydown', function (event) {
                    if (event.key === 'Escape' && backdrop.style.display === 'flex') closePanel();
                });
            })();
            </script>
            """;

    private static final String ALLURE_HEADER_BUTTONS_STYLE = """
            <style id="shaft-header-buttons-style">
            html, body {
              max-width: 100%;
              overflow-x: clip;
              min-height: 100svh;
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
              gap: 8px;
              box-sizing: border-box;
              padding: 10px 24px;
              font-family: inherit;
              background: var(--caliber-surface-l0, #ffffff);
              border-bottom: 1px solid var(--color-border-subtle, rgba(0, 51, 92, 0.10));
            }

            :root[data-theme="light"] #shaft-header-buttons {
              background: var(--caliber-surface-l0, #ffffff);
              border-bottom-color: rgba(0, 51, 92, 0.10);
            }

            .shaft-header-brand {
              display: block;
              width: 32px;
              height: 32px;
              margin-right: auto;
              border-radius: 7.5px;
              border: 1px solid #cbd5e1;
              background: #ffffff;
              object-fit: contain;
            }

            @media (prefers-color-scheme: dark) {
              :root:not([data-theme="light"]) #shaft-header-buttons {
                background: var(--caliber-surface-l0, #0f172a);
                border-bottom-color: #334155;
              }

              :root:not([data-theme="light"]) .shaft-header-brand {
                background: #ffffff;
                border-color: rgba(255, 255, 255, 0.24);
              }
            }

            :root[data-theme="dark"] #shaft-header-buttons {
              background: var(--caliber-surface-l0, #0f172a);
              border-bottom-color: #334155;
            }

            :root[data-theme="dark"] .shaft-header-brand {
              background: #ffffff;
              border-color: rgba(255, 255, 255, 0.24);
            }

            .shaft-theme-select {
              padding: 5px 10px;
              border-radius: 999px;
              font-family: inherit;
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
              padding: 6px 14px;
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
                padding: 8px 12px;
                gap: 6px;
                max-width: 100%;
              }

              .shaft-theme-select,
              .shaft-header-btn {
                min-height: 40px;
                max-width: 100%;
                padding: 5px 10px;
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
            </style>
            """;

    static String allureOverviewPanelPatch() {
        String overviewHtml = CheckpointCounter.overviewReportHtml();
        if (overviewHtml.isEmpty()) {
            return "";
        }
        String escapedOverviewHtml = ReportHtmlTheme.escapeHtml(overviewHtml);
        return ALLURE_OVERVIEW_PANEL_STYLE
                + "<div id=\"shaft-overview-toggle-wrap\">"
                + "<button type=\"button\" id=\"shaft-overview-toggle\" aria-label=\"Open SHAFT Overview\">SHAFT Overview</button>"
                + "</div>"
                + "<div id=\"shaft-overview-backdrop\">"
                + "<div id=\"shaft-overview-panel\" role=\"dialog\" aria-modal=\"true\" aria-label=\"SHAFT Overview\">"
                + "<button type=\"button\" id=\"shaft-overview-close\" aria-label=\"Close SHAFT Overview\">&times;</button>"
                + "<iframe id=\"shaft-overview-frame\" title=\"SHAFT Overview\" srcdoc=\"" + escapedOverviewHtml + "\"></iframe>"
                + "</div>"
                + "</div>"
                + ALLURE_OVERVIEW_PANEL_SCRIPT;
    }

    private static final String ALLURE_THEME_SCRIPT = """
            <script id="shaft-theme-script">
            (function () {
              var root = document.documentElement;
              var select = document.getElementById('shaft-theme-select');
              var key = 'shaft-report-theme';
              var frameSelector = '#shaft-overview-frame, iframe.attachment__iframe, iframe.shaft-allure-html-preview';
              function currentMode() {
                var attr = root.getAttribute('data-theme');
                return (attr === 'dark' || attr === 'light') ? attr : 'system';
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
                var effective = mode === 'system'
                  ? (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light')
                  : mode;
                try {
                  if (frame && frame.contentWindow) {
                    frame.contentWindow.postMessage({ shaftTraceTheme: effective }, '*');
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
                syncOverviewFrame(activeMode);
                document.querySelectorAll(frameSelector).forEach(function (frame) {
                  bindFrameSync(frame);
                  if (frame.id !== 'shaft-overview-frame') { postThemeToFrame(frame, activeMode); }
                });
              }
              function applyMode(mode) {
                var valid = (mode === 'dark' || mode === 'light') ? mode : 'system';
                if (valid === 'system') { root.removeAttribute('data-theme'); }
                else { root.setAttribute('data-theme', valid); }
                if (select) { select.value = valid; }
                syncAllFrames(valid);
                return valid;
              }
              window.shaftSyncThemeFrames = syncAllFrames;
              var initial = 'system';
              try { initial = localStorage.getItem(key) || 'system'; } catch (e) {}
              applyMode(initial);
              if (select) {
                select.addEventListener('change', function () {
                  var next = applyMode(select.value);
                  try { localStorage.setItem(key, next); } catch (e) {}
                });
              }
              document.addEventListener('DOMContentLoaded', function () { syncAllFrames(); });
              if (window.MutationObserver) {
                new MutationObserver(function () {
                  document.querySelectorAll(frameSelector).forEach(bindFrameSync);
                }).observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['class'] });
              }
              if (window.matchMedia) {
                var mq = window.matchMedia('(prefers-color-scheme: dark)');
                var onChange = function () {
                  if (!root.hasAttribute('data-theme')) { applyMode('system'); }
                };
                if (mq.addEventListener) { mq.addEventListener('change', onChange); }
                else if (mq.addListener) { mq.addListener(onChange); }
              }
            })();
            </script>
            """;

    static String allureHeaderButtonsPatch() {
        return ALLURE_HEADER_BUTTONS_STYLE
                + "<div id=\"" + ALLURE_HEADER_BUTTONS_ID + "\">"
                + "<img class=\"shaft-header-brand\" src=\"" + shaftHeaderLogoDataUri()
                + "\" width=\"32\" height=\"32\" alt=\"SHAFT logo\">"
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
                + ALLURE_THEME_SCRIPT;
    }

    static String shaftHeaderLogoDataUri() {
        try (InputStream logo = AllureManagerThemePatches.class.getResourceAsStream("/images/shaft_report_logo.png")) {
            if (logo == null) {
                throw new IllegalStateException("Bundled SHAFT report logo is missing.");
            }
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(logo.readAllBytes());
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to embed the SHAFT report logo.", exception);
        }
    }

    record RawScanResult(boolean previewFixPresent, boolean previewScriptPresent, boolean themeColorsPresent,
                         boolean overviewPanelPresent, boolean headerButtonsPresent,
                         long headEndOffset, long bodyEndOffset, long appRootOffset,
                         List<ByteRange> telemetryRanges) {
    }

    private record IndexEdit(long start, long end, byte[] bytes) {
    }

    private static final class ScanState {
        final byte[] previewFixMarker = markerId(ALLURE_ATTACHMENT_PREVIEW_FIX_ID);
        final byte[] previewScriptMarker = markerId(ALLURE_ATTACHMENT_PREVIEW_SCRIPT_ID);
        final byte[] themeColorsMarker = markerId(ALLURE_THEME_COLORS_ID);
        final byte[] overviewPanelMarker = markerId(ALLURE_OVERVIEW_PANEL_ID);
        final byte[] headerButtonsMarker = markerId(ALLURE_HEADER_BUTTONS_ID);
        final byte[] appRootMarker = ALLURE_APP_ROOT_TAG.getBytes(StandardCharsets.UTF_8);
        final byte[] headEndMarker = "</head>".getBytes(StandardCharsets.UTF_8);
        final byte[] bodyEndMarker = "</body>".getBytes(StandardCharsets.UTF_8);

        boolean previewFixPresent;
        boolean previewScriptPresent;
        boolean themeColorsPresent;
        boolean overviewPanelPresent;
        boolean headerButtonsPresent;
        boolean headFound;
        boolean appRootFound;
        long headEndOffset = -1;
        long bodyEndOffset = -1;
        long appRootOffset = -1;

        int maxMarkerLength() {
            int max = previewFixMarker.length;
            for (byte[] m : new byte[][]{previewScriptMarker, themeColorsMarker, overviewPanelMarker,
                    headerButtonsMarker, appRootMarker, headEndMarker, bodyEndMarker}) {
                max = Math.max(max, m.length);
            }
            return max;
        }

        private static byte[] markerId(String id) {
            return ("id=\"" + id + "\"").getBytes(StandardCharsets.UTF_8);
        }
    }

    static void patchGeneratedAllureReportIndex(Path reportDirectory) {
        Path indexPath = reportDirectory.resolve("index.html");
        if (!Files.isRegularFile(indexPath)) {
            return;
        }
        applyThemePatches(indexPath);
        guardPublishedReport(indexPath);
    }

    private static void applyThemePatches(Path indexPath) {
        try {
            RawScanResult scan;
            try (InputStream in = new BufferedInputStream(Files.newInputStream(indexPath), INDEX_PATCH_BUFFER_SIZE)) {
                scan = scanIndexMarkers(in);
            }
            String headPatch = missingHeadPatch(scan);
            String bodyPatch = missingBodyPatch(scan);
            String appRootPatch = scan.headerButtonsPresent() ? "" : allureHeaderButtonsPatch();
            if (!headPatch.isEmpty() || !bodyPatch.isEmpty() || !appRootPatch.isEmpty() || !scan.telemetryRanges().isEmpty()) {
                writePatchedIndex(indexPath, scan, headPatch, bodyPatch, appRootPatch);
            }
        } catch (IOException e) {
            ReportManager.logDiscrete("Could not patch Allure report styling: " + e.getMessage());
        }
    }

    private static String missingHeadPatch(RawScanResult scan) {
        String fix = scan.previewFixPresent() ? "" : ALLURE_ATTACHMENT_PREVIEW_FIX_STYLE;
        String script = scan.previewScriptPresent() ? "" : ALLURE_ATTACHMENT_PREVIEW_FIX_SCRIPT;
        return fix + script;
    }

    private static String missingBodyPatch(RawScanResult scan) {
        String theme = scan.themeColorsPresent() ? "" : ALLURE_THEME_COLORS_STYLE;
        String panel = scan.overviewPanelPresent() ? "" : allureOverviewPanelPatch();
        return theme + panel;
    }

    private static void guardPublishedReport(Path indexPath) {
        try {
            ReportPublishGuard.prepare(indexPath);
        } catch (IOException e) {
            ReportManager.logDiscrete("Could not scan the Allure report before publish: " + e.getMessage());
        }
    }

    static RawScanResult scanIndexMarkers(InputStream in) throws IOException {
        ScanState state = new ScanState();
        List<ByteRange> telemetryRanges = new ArrayList<>();
        int carryLength = Math.max(state.maxMarkerLength() - 1, TELEMETRY_CARRY_SIZE);
        byte[] window = new byte[carryLength + INDEX_PATCH_BUFFER_SIZE];
        int carried = 0;
        long windowStartOffset = 0;

        while (true) {
            int read = in.read(window, carried, window.length - carried);
            if (read < 0) {
                break;
            }
            if (read == 0) {
                continue;
            }
            int windowLength = carried + read;
            scanChunkMarkers(state, window, windowLength, carried, windowStartOffset);
            collectTelemetryRanges(telemetryRanges, window, windowLength, windowStartOffset);
            int newCarry = Math.min(carryLength, windowLength);
            System.arraycopy(window, windowLength - newCarry, window, 0, newCarry);
            windowStartOffset += windowLength - newCarry;
            carried = newCarry;
        }
        return new RawScanResult(state.previewFixPresent, state.previewScriptPresent, state.themeColorsPresent,
                state.overviewPanelPresent, state.headerButtonsPresent,
                state.headEndOffset, state.bodyEndOffset, state.appRootOffset,
                mergeRanges(telemetryRanges));
    }

    private static void collectTelemetryRanges(List<ByteRange> ranges, byte[] window, int len, long startOffset) {
        int hit = indexOfAsciiIgnoreCase(window, len, 0, GTAG_HOST_MARKER);
        while (hit >= 0) {
            int sliceStart = Math.max(0, hit - TELEMETRY_LOOKBEHIND);
            int sliceEnd = Math.min(len, hit + TELEMETRY_LOOKAHEAD);
            String slice = new String(window, sliceStart, sliceEnd - sliceStart, StandardCharsets.ISO_8859_1);
            int[] span = findGtagScriptSpan(slice, hit - sliceStart);
            int nextFrom = hit + GTAG_HOST_MARKER.length;
            if (span != null) {
                long start = startOffset + sliceStart + span[0];
                long end = startOffset + sliceStart + span[1];
                if (end > start) {
                    ranges.add(new ByteRange(start, end));
                    nextFrom = Math.max(nextFrom, sliceStart + span[1]);
                }
            }
            hit = indexOfAsciiIgnoreCase(window, len, nextFrom, GTAG_HOST_MARKER);
        }
    }

    private static int[] findGtagScriptSpan(String slice, int markerOffset) {
        String low = slice.toLowerCase(java.util.Locale.ROOT);
        int open = low.lastIndexOf(SCRIPT_OPEN, markerOffset);
        if (open < 0 || !hasScriptBoundary(low, open + SCRIPT_OPEN.length())) {
            return null;
        }
        int openEnd = findTagEnd(low, open + SCRIPT_OPEN.length());
        if (openEnd < 0 || openEnd < markerOffset || !isGtagLoaderTag(low.substring(open, openEnd))) {
            return null;
        }
        int close = low.indexOf(SCRIPT_CLOSE, openEnd + 1);
        if (close < 0 || !low.substring(openEnd + 1, close).isBlank()) {
            return null;
        }
        int loaderEnd = close + SCRIPT_CLOSE.length();
        int inlineEnd = findFollowingInlineConfigEnd(slice, low, loaderEnd);
        return new int[]{open, inlineEnd > loaderEnd ? inlineEnd : loaderEnd};
    }

    private static int findTagEnd(String text, int start) {
        char quote = 0;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i;
            }
        }
        return -1;
    }

    private static boolean hasScriptBoundary(String low, int idx) {
        if (idx >= low.length()) {
            return false;
        }
        char ch = low.charAt(idx);
        return Character.isWhitespace(ch) || ch == '>';
    }

    private static boolean isGtagLoaderTag(String openTagLower) {
        String url = extractQuotedSrcUrl(openTagLower);
        return url != null
                && (url.startsWith("https://www.googletagmanager.com/gtag/js?id=")
                || url.startsWith("http://www.googletagmanager.com/gtag/js?id=")
                || url.startsWith("//www.googletagmanager.com/gtag/js?id="));
    }

    private static String extractQuotedSrcUrl(String openTagLower) {
        int i = SCRIPT_OPEN.length();
        int n = openTagLower.length();
        while (i < n) {
            int nameStart = skipWhitespace(openTagLower, i);
            int nameEnd = readAttrNameEnd(openTagLower, nameStart);
            if (nameEnd == nameStart) {
                i = nameStart + 1;
                continue;
            }
            String name = openTagLower.substring(nameStart, nameEnd);
            int afterName = skipWhitespace(openTagLower, nameEnd);
            if (afterName >= n || openTagLower.charAt(afterName) != '=') {
                i = afterName;
                continue;
            }
            int[] valueSpan = readAttrValueSpan(openTagLower, skipWhitespace(openTagLower, afterName + 1));
            if ("src".equals(name)) {
                return openTagLower.substring(valueSpan[0], valueSpan[1]);
            }
            i = valueSpan[2];
        }
        return null;
    }

    private static int readAttrNameEnd(String text, int start) {
        int i = start;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == '=' || c == '/' || c == '>') {
                break;
            }
            i++;
        }
        return i;
    }

    private static int[] readAttrValueSpan(String text, int start) {
        int n = text.length();
        if (start < n && (text.charAt(start) == '"' || text.charAt(start) == '\'')) {
            char quote = text.charAt(start);
            int end = text.indexOf(quote, start + 1);
            int valEnd = end < 0 ? n : end;
            return new int[]{start + 1, valEnd, end < 0 ? n : end + 1};
        }
        int end = start;
        while (end < n && !Character.isWhitespace(text.charAt(end))) {
            end++;
        }
        return new int[]{start, end, end};
    }

    private static int findFollowingInlineConfigEnd(String slice, String low, int loaderEnd) {
        int next = skipWhitespace(low, loaderEnd);
        if (!low.startsWith(SCRIPT_OPEN, next) || !hasScriptBoundary(low, next + SCRIPT_OPEN.length())) {
            return loaderEnd;
        }
        int openEnd = findTagEnd(low, next + SCRIPT_OPEN.length());
        if (openEnd < 0) {
            return loaderEnd;
        }
        int close = low.indexOf(SCRIPT_CLOSE, openEnd + 1);
        return isInlineGtagConfigBody(slice, openEnd + 1, close) ? close + SCRIPT_CLOSE.length() : loaderEnd;
    }

    private static int skipWhitespace(String text, int start) {
        int idx = start;
        while (idx < text.length() && Character.isWhitespace(text.charAt(idx))) {
            idx++;
        }
        return idx;
    }

    private static boolean isInlineGtagConfigBody(String slice, int bodyStart, int close) {
        if (close < 0 || close - bodyStart > TELEMETRY_INLINE_MAX) {
            return false;
        }
        return GTAG_INLINE_CONFIG.matcher(slice.substring(bodyStart, close)).find();
    }

    private static int indexOfAsciiIgnoreCase(byte[] window, int len, int fromIndex, byte[] needle) {
        int maxStart = len - needle.length;
        for (int i = fromIndex; i <= maxStart; i++) {
            if (matchesAsciiIgnoreCase(window, i, needle)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean matchesAsciiIgnoreCase(byte[] window, int offset, byte[] needle) {
        for (int j = 0; j < needle.length; j++) {
            int a = window[offset + j] & 0xFF;
            int b = needle[j] & 0xFF;
            if (a != b && toAsciiLower(a) != toAsciiLower(b)) {
                return false;
            }
        }
        return true;
    }

    private static int toAsciiLower(int ch) {
        return (ch >= 'A' && ch <= 'Z') ? ch + ('a' - 'A') : ch;
    }

    private static List<ByteRange> mergeRanges(List<ByteRange> raw) {
        if (raw.size() <= 1) {
            return List.copyOf(raw);
        }
        raw.sort(Comparator.comparingLong(ByteRange::start).thenComparingLong(ByteRange::end));
        List<ByteRange> merged = new ArrayList<>(raw.size());
        ByteRange current = raw.getFirst();
        for (int i = 1; i < raw.size(); i++) {
            ByteRange next = raw.get(i);
            if (next.start() <= current.end()) {
                if (next.end() > current.end()) {
                    current = new ByteRange(current.start(), next.end());
                }
            } else {
                merged.add(current);
                current = next;
            }
        }
        merged.add(current);
        return List.copyOf(merged);
    }

    private static void scanChunkMarkers(ScanState s, byte[] window, int len, int carried, long startOffset) {
        s.previewFixPresent = s.previewFixPresent || hasMarker(window, len, carried, s.previewFixMarker);
        s.previewScriptPresent = s.previewScriptPresent || hasMarker(window, len, carried, s.previewScriptMarker);
        s.themeColorsPresent = s.themeColorsPresent || hasMarker(window, len, carried, s.themeColorsMarker);
        s.overviewPanelPresent = s.overviewPanelPresent || hasMarker(window, len, carried, s.overviewPanelMarker);
        s.headerButtonsPresent = s.headerButtonsPresent || hasMarker(window, len, carried, s.headerButtonsMarker);
        if (!s.headFound) {
            int idx = indexOfMarker(window, len, Math.max(0, carried - s.headEndMarker.length + 1), s.headEndMarker, false);
            if (idx >= 0) {
                s.headEndOffset = startOffset + idx;
                s.headFound = true;
            }
        }
        if (!s.appRootFound) {
            int idx = indexOfMarker(window, len, Math.max(0, carried - s.appRootMarker.length + 1), s.appRootMarker, false);
            if (idx >= 0) {
                s.appRootOffset = startOffset + idx;
                s.appRootFound = true;
            }
        }
        int bodyIdx = indexOfMarker(window, len, Math.max(0, carried - s.bodyEndMarker.length + 1), s.bodyEndMarker, true);
        if (bodyIdx >= 0) {
            s.bodyEndOffset = startOffset + bodyIdx;
        }
    }

    private static boolean hasMarker(byte[] window, int len, int carried, byte[] marker) {
        return indexOfMarker(window, len, Math.max(0, carried - marker.length + 1), marker, false) >= 0;
    }

    static int indexOfMarker(byte[] window, int windowLength, int minStart, byte[] marker, boolean findLast) {
        int maxStart = windowLength - marker.length;
        int result = -1;
        for (int i = minStart; i <= maxStart; i++) {
            if (!matchesAt(window, i, marker)) {
                continue;
            }
            result = i;
            if (!findLast) {
                return result;
            }
        }
        return result;
    }

    private static boolean matchesAt(byte[] window, int offset, byte[] marker) {
        for (int j = 0; j < marker.length; j++) {
            if (window[offset + j] != marker[j]) {
                return false;
            }
        }
        return true;
    }

    private static void writePatchedIndex(Path indexPath, RawScanResult scan, String headPatch, String bodyPatch,
                                          String appRootPatch) throws IOException {
        List<IndexEdit> edits = buildIndexEdits(scan, headPatch, bodyPatch, appRootPatch);
        Path tempPath = indexPath.resolveSibling(indexPath.getFileName() + ".shaft-patch.tmp");
        try {
            try (InputStream in = new BufferedInputStream(Files.newInputStream(indexPath), INDEX_PATCH_BUFFER_SIZE);
                 OutputStream out = new BufferedOutputStream(Files.newOutputStream(tempPath), INDEX_PATCH_BUFFER_SIZE)) {
                long position = 0;
                for (IndexEdit edit : edits) {
                    if (edit.start() < position) {
                        continue;
                    }
                    position = copyIndexBytes(in, out, position, edit.start());
                    if (edit.end() > position) {
                        position = skipIndexBytes(in, position, edit.end());
                    }
                    if (edit.bytes().length > 0) {
                        out.write(edit.bytes());
                    }
                }
                copyIndexBytes(in, out, position, Long.MAX_VALUE);
            }
        } catch (IOException e) {
            Files.deleteIfExists(tempPath);
            throw e;
        }
        replaceIndexAtomically(tempPath, indexPath);
    }

    private static long skipIndexBytes(InputStream in, long position, long targetOffset) throws IOException {
        byte[] discard = new byte[Math.min(INDEX_PATCH_BUFFER_SIZE, 8192)];
        long currentPosition = position;
        while (currentPosition < targetOffset) {
            int toRead = (int) Math.min(discard.length, targetOffset - currentPosition);
            int read = in.read(discard, 0, toRead);
            if (read < 0) {
                break;
            }
            currentPosition += read;
        }
        return currentPosition;
    }

    private static void replaceIndexAtomically(Path tempPath, Path indexPath) throws IOException {
        try {
            Files.move(tempPath, indexPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tempPath, indexPath, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static List<IndexEdit> buildIndexEdits(RawScanResult scan, String headPatch, String bodyPatch,
                                                   String appRootPatch) {
        long bodyInsertionOffset = scan.bodyEndOffset() >= 0 ? scan.bodyEndOffset() : Long.MAX_VALUE;
        List<IndexEdit> edits = new ArrayList<>(3 + scan.telemetryRanges().size());
        for (ByteRange range : scan.telemetryRanges()) {
            edits.add(new IndexEdit(range.start(), range.end(), EMPTY_BYTES));
        }
        if (!headPatch.isEmpty()) {
            long offset = scan.headEndOffset() >= 0 ? scan.headEndOffset() : 0L;
            edits.add(new IndexEdit(offset, offset, headPatch.getBytes(StandardCharsets.UTF_8)));
        }
        if (!appRootPatch.isEmpty()) {
            long offset = scan.appRootOffset() >= 0 ? scan.appRootOffset() : bodyInsertionOffset;
            edits.add(new IndexEdit(offset, offset, appRootPatch.getBytes(StandardCharsets.UTF_8)));
        }
        if (!bodyPatch.isEmpty()) {
            edits.add(new IndexEdit(bodyInsertionOffset, bodyInsertionOffset, bodyPatch.getBytes(StandardCharsets.UTF_8)));
        }
        edits.sort(Comparator.comparingLong(IndexEdit::start).thenComparingLong(IndexEdit::end));
        return edits;
    }

    private static long copyIndexBytes(InputStream in, OutputStream out, long position, long targetOffset) throws IOException {
        byte[] buffer = new byte[INDEX_PATCH_BUFFER_SIZE];
        long currentPosition = position;
        while (targetOffset == Long.MAX_VALUE || currentPosition < targetOffset) {
            long remaining = targetOffset == Long.MAX_VALUE ? buffer.length : targetOffset - currentPosition;
            int toRead = (int) Math.min(buffer.length, remaining);
            int read = in.read(buffer, 0, toRead);
            if (read < 0) {
                break;
            }
            out.write(buffer, 0, read);
            currentPosition += read;
        }
        return currentPosition;
    }

    static String defaultAllureCategoriesJson() {
        return """
                [
                  {
                    "name": "Assertion / validation failure",
                    "matchedStatuses": ["failed"],
                    "messageRegex": ".*(Assertion|Assert|Verification|expected .* actual|expected .* but found).*"
                  },
                  {
                    "name": "Locator / element interaction",
                    "matchedStatuses": ["failed", "broken"],
                    "traceRegex": ".*(NoSuchElementException|StaleElementReferenceException|TimeoutException|ElementClickInterceptedException|ElementNotInteractableException|locator|element).*"
                  },
                  {
                    "name": "API contract or response mismatch",
                    "matchedStatuses": ["failed", "broken"],
                    "messageRegex": ".*(OpenAPI|Swagger|JSON|XML|schema|status code|response).*"
                  },
                  {
                    "name": "Accessibility violation",
                    "matchedStatuses": ["failed", "broken"],
                    "messageRegex": ".*(Accessibility|axe|WCAG|violation).*"
                  },
                  {
                    "name": "Performance budget violation",
                    "matchedStatuses": ["failed", "broken"],
                    "messageRegex": ".*(performance budget|p95|latency|duration).*"
                  },
                  {
                    "name": "Provider / grid / device issue",
                    "matchedStatuses": ["broken"],
                    "traceRegex": ".*(SessionNotCreatedException|UnreachableBrowserException|WebDriverException|BrowserStack|LambdaTest|Appium|Selenium Grid|connection refused).*"
                  },
                  {
                    "name": "Environment / configuration issue",
                    "matchedStatuses": ["broken"],
                    "messageRegex": ".*(configuration|property|missing|not found|permission denied|invalid).*"
                  },
                  {
                    "name": "SHAFT: flaky (passed on retry)",
                    "matchedStatuses": ["passed"],
                    "messageRegex": ".*(retry|retried|flaky|passed on attempt).*"
                  },
                  {
                    "name": "SHAFT: self-healed locator",
                    "matchedStatuses": ["passed", "failed", "broken"],
                    "messageRegex": ".*(self-healed|self healing|healed locator|locator healing|Healenium).*"
                  },
                  {
                    "name": "SHAFT: soft verification failure",
                    "matchedStatuses": ["failed"],
                    "messageRegex": ".*(Verification failed|verifyThat|soft assert).*"
                  }
                ]
                """;
    }
}
