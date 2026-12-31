package com.shaft.dashboard.server;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.ColorScheme;
import com.microsoft.playwright.options.ReducedMotion;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real headless Playwright browser E2E acceptance test for {@link DashboardServer}
 * enforcing Caliber Design System v2.1 tokens, WCAG 2.2 SC 1.4.11 focus/control contrast,
 * K03 primary-CTA discipline, zero-CLS {@code CaliberAsyncAction}, RTL logical polarity,
 * and keyboard-only modal/attachment navigation (#8857).
 */
class DashboardCaliberPlaywrightE2ETest {

    private static final Pattern RGB_PATTERN = Pattern.compile("rgba?\\((\\d+),\\s*(\\d+),\\s*(\\d+)");

    private static final List<String> FORBIDDEN_HEXES = List.of(
            "#c4162a", "#526378", "#06080d", "#10141c", "#161c28", "#f2f7ff", "#ff3b4d",
            "#2f7dff", "#61d4ff", "#1b5fd6", "#0a6fbf", "#0060a8", "#006ec0", "#0162ab",
            "#00e5ff", "#474747", "#484848", "#083344", "#06b6d4", "#0b1220", "#07111f",
            "#102a31", "#00263f", "#af0505", "#ffb547", "#ffc46b", "#7fd8c4", "#4cc2ff",
            "#8cc8ff", "#7cc4fa", "#f5fdff", "#dff5f4", "#0ea5e9", "#14b8a6", "#e11d48",
            "#00447a", "#b3dcff", "#d9eeff");

    // Minimal valid 1x1 PNG image for real attachment rendering in the dashboard modal.
    private static final byte[] SAMPLE_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");

    @Test
    void liveDashboardEnforcesCaliberV21AcrossLightDarkReducedMotionRtlAndKeyboardE2E(@TempDir Path repo)
            throws Exception {
        Path chrome = resolveBrowserExecutable();
        if (chrome == null) {
            Assumptions.abort("System Chrome/Chromium binary is unavailable on this host");
            return;
        }

        seedExecutionBundle(repo);
        DashboardServer server = new DashboardServer(repo);
        int port = server.start(0);
        String baseUrl = "http://127.0.0.1:" + port + "/";

        List<String> consoleErrors = new ArrayList<>();
        List<String> pageErrors = new ArrayList<>();

        try (Playwright playwright = Playwright.create();
             Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                     .setExecutablePath(chrome).setHeadless(true));
             BrowserContext context = browser.newContext(new Browser.NewContextOptions()
                     .setViewportSize(1440, 960)
                     .setColorScheme(ColorScheme.DARK)
                     .setReducedMotion(ReducedMotion.NO_PREFERENCE))) {
            Page page = context.newPage();
            page.onConsoleMessage(msg -> {
                if ("error".equalsIgnoreCase(msg.type())) {
                    consoleErrors.add(msg.text());
                }
            });
            page.onPageError(pageErrors::add);

            installClsObserver(page);
            page.navigate(baseUrl);
            page.waitForFunction("() => document.body.dataset.dashboardReady === 'true' && document.body.dataset.systemFullReady === 'true'");

            // 1. Dark mode Caliber v2.1 token, surface, contrast, and typography checks
            String cssText = String.valueOf(page.evaluate(
                    "async () => (await (await fetch('/styles.css')).text()).toLowerCase()"));
            for (String hex : FORBIDDEN_HEXES) {
                assertFalse(cssText.contains(hex), "Dashboard styles.css must not leak forbidden hex " + hex);
            }

            String darkBodyBg = String.valueOf(page.evaluate("() => getComputedStyle(document.body).backgroundColor"));
            String darkCardBg = String.valueOf(page.locator("#tab-overview .card").first()
                    .evaluate("el => getComputedStyle(el).backgroundColor"));
            String darkRaisedBg = String.valueOf(page.locator("#tab-overview .step-item").first()
                    .evaluate("el => getComputedStyle(el).backgroundColor"));
            String darkControlBorder = String.valueOf(page.locator("#overview-suite-search")
                    .evaluate("el => getComputedStyle(el).borderTopColor"));
            String darkPrimaryBg = String.valueOf(page.locator("#cta-open-runner")
                    .evaluate("el => getComputedStyle(el).backgroundColor"));
            String darkPrimaryFg = String.valueOf(page.locator("#cta-open-runner")
                    .evaluate("el => getComputedStyle(el).color"));
            String darkLinkToken = String.valueOf(page.evaluate(
                    "() => getComputedStyle(document.documentElement).getPropertyValue('--shaft-link').trim().toLowerCase()"));

            assertEquals("rgb(15, 23, 42)", darkBodyBg, "Dark canvas must be Stealth Obsidian #0F172A");
            assertEquals("rgb(22, 32, 51)", darkCardBg, "Dark card surface must be #162033");
            assertEquals("rgb(30, 41, 59)", darkRaisedBg, "Dark raised well must be #1E293B");
            assertEquals("rgb(100, 116, 139)", darkControlBorder, "Dark control border must be #64748B");
            assertEquals("rgb(0, 85, 150)", darkPrimaryBg, "Primary CTA must use Krypton Sapphire #005596");
            assertEquals("rgb(255, 255, 255)", darkPrimaryFg, "Primary CTA text must be #FFFFFF");
            assertEquals("#38bdf8", darkLinkToken, "Dark link accent must be #38BDF8");

            double borderVsCanvas = wcagContrastRatio(parseRgb(darkControlBorder), parseRgb(darkBodyBg));
            double borderVsCard = wcagContrastRatio(parseRgb(darkControlBorder), parseRgb(darkCardBg));
            assertTrue(borderVsCanvas >= 3.0, "SC 1.4.11 border vs #0F172A contrast must be >=3.0:1, got " + borderVsCanvas);
            assertTrue(borderVsCard >= 3.0, "SC 1.4.11 border vs #162033 contrast must be >=3.0:1, got " + borderVsCard);

            // Typography: IBM Plex Sans / IBM Plex Mono, tabular-nums slashed-zero, 1.48 body / 1.15 heading
            String bodyFont = String.valueOf(page.evaluate("() => getComputedStyle(document.body).fontFamily")).toLowerCase(Locale.ROOT);
            String monoFont = String.valueOf(page.locator("code").first().evaluate("el => getComputedStyle(el).fontFamily")).toLowerCase(Locale.ROOT);
            String numericVariant = String.valueOf(page.locator(".kpi-value").first()
                    .evaluate("el => getComputedStyle(el).fontVariantNumeric")).toLowerCase(Locale.ROOT);
            double bodyRatio = ((Number) page.evaluate(
                    "() => parseFloat(getComputedStyle(document.body).lineHeight) / parseFloat(getComputedStyle(document.body).fontSize)"))
                    .doubleValue();
            double headingRatio = ((Number) page.locator("#tab-overview h1").first().evaluate(
                    "el => parseFloat(getComputedStyle(el).lineHeight) / parseFloat(getComputedStyle(el).fontSize)"))
                    .doubleValue();
            assertTrue(bodyFont.contains("ibm plex sans"), "Body font stack must include IBM Plex Sans: " + bodyFont);
            assertTrue(monoFont.contains("ibm plex mono"), "Mono font stack must include IBM Plex Mono: " + monoFont);
            assertTrue(numericVariant.contains("tabular-nums") && numericVariant.contains("slashed-zero"),
                    "KPI figures must use tabular-nums slashed-zero: " + numericVariant);
            assertEquals(1.48, bodyRatio, 0.04, "Body line-height ratio must be 1.48");
            assertEquals(1.15, headingRatio, 0.04, "Heading line-height ratio must be 1.15");

            // 2. K03 invariant: at most 1 visible .btn-primary per screen across all 5 tabs
            for (String tab : List.of("overview", "environment", "runner", "pipelines", "monitor")) {
                page.locator(".nav-tab[data-tab='" + tab + "']").click();
                int visiblePrimaries = countVisiblePrimaryButtons(page);
                assertTrue(visiblePrimaries <= 1,
                        "K03 violation on tab '" + tab + "': expected <=1 visible .btn-primary, found " + visiblePrimaries);
            }
            // Also verify K03 when pipeline editor opens inside pipelines tab
            page.locator(".nav-tab[data-tab='pipelines']").click();
            page.locator("#btn-new-pipeline").click();
            assertEquals(1, countVisiblePrimaryButtons(page),
                    "K03 violation when pipeline editor is open: expected 1 visible .btn-primary");
            page.locator("#btn-close-editor").click();

            // 3. Keyboard-only journey on Monitor tab: verify K03 on Failure Intelligence sub-tabs, filter failed tests, open row -> inspect real PNG + log -> Escape
            page.locator(".nav-tab[data-tab='monitor']").focus();
            page.keyboard().press("Enter");
            page.locator("button[data-intel-tab='mutes']").focus();
            page.keyboard().press("Enter");
            assertTrue(countVisiblePrimaryButtons(page) <= 1,
                    "K03 violation on Monitor > Local Mutes sub-tab");
            page.locator("#results-status-filter").focus();
            assertTrue((Boolean) page.locator("#results-status-filter").evaluate("el => el.matches(':focus-visible')"));
            page.locator("#results-status-filter").selectOption("failed");
            page.waitForFunction("() => document.querySelectorAll('#results-table-body tr[data-row-idx]').length === 1");
            assertTrue(page.locator("#results-table-body").textContent().contains("checkoutFailsWithEvidence"));

            page.locator("#results-table-body tr[data-row-idx]").first().focus();
            assertTrue((Boolean) page.locator("#results-table-body tr[data-row-idx]").first()
                    .evaluate("el => el.matches(':focus-visible')"));
            page.keyboard().press("Enter");
            page.waitForFunction("() => !document.getElementById('modal-backdrop').classList.contains('hidden')");
            assertTrue(page.locator("#modal-title").textContent().contains("checkoutFailsWithEvidence"));
            assertTrue(page.locator("#modal-body").textContent().contains("failure.log")
                    || page.locator("#modal-body").textContent().contains("Expected order confirmation"));
            page.locator("#modal-body button[data-att-preview]").first().focus();
            page.keyboard().press("Enter");
            page.waitForFunction("() => (document.getElementById('att-inline-preview')?.textContent || '').includes('Expected order confirmation banner')");
            page.locator("#modal-body button[data-detail-tab='media']").focus();
            page.keyboard().press("Enter");
            page.waitForFunction("() => { const img = document.querySelector('#modal-body img.att-img'); return img && img.complete && img.naturalWidth > 0; }");
            page.keyboard().press("Escape");
            page.waitForFunction("() => document.getElementById('modal-backdrop').classList.contains('hidden')");
            assertTrue((Boolean) page.evaluate(
                    "() => document.activeElement?.matches?.('#results-table-body tr[data-row-idx]') === true"),
                    "Closing detail modal via Escape must restore keyboard focus to triggering result row");

            // 4. CaliberAsyncAction zero-CLS 4-phase transition on #btn-refresh-results
            double widthBefore = ((Number) page.locator("#btn-refresh-results")
                    .evaluate("el => el.offsetWidth")).doubleValue();
            page.locator("#btn-refresh-results").click();
            page.waitForFunction("() => ['confirmed','idle'].includes(document.getElementById('btn-refresh-results')?.dataset.caliberState || '')");
            double widthAfter = ((Number) page.locator("#btn-refresh-results")
                    .evaluate("el => el.offsetWidth")).doubleValue();
            assertTrue(Math.abs(widthAfter - widthBefore) <= 1.0,
                    "CaliberAsyncAction must preserve layout width with zero CLS: before=" + widthBefore + " after=" + widthAfter);

            // 5. Light mode + prefers-reduced-motion: reduce + RTL logical polarity verification
            page.emulateMedia(new Page.EmulateMediaOptions()
                    .setColorScheme(ColorScheme.LIGHT)
                    .setReducedMotion(ReducedMotion.REDUCE));
            page.locator("#dashboard-theme-select").selectOption("light");
            String lightBodyBg = String.valueOf(page.evaluate("() => getComputedStyle(document.body).backgroundColor"));
            assertEquals("rgb(248, 250, 252)", lightBodyBg, "Light canvas must be #F8FAFC");
            assertEquals("0s", String.valueOf(page.locator("#btn-refresh-results")
                    .evaluate("el => getComputedStyle(el).transitionDuration")),
                    "prefers-reduced-motion: reduce must clamp transition duration to 0s");
            assertEquals("0s", String.valueOf(page.locator("#btn-refresh-results")
                    .evaluate("el => getComputedStyle(el).animationDuration")),
                    "prefers-reduced-motion: reduce must clamp animation duration to 0s");

            page.evaluate("() => { document.documentElement.dir = 'rtl'; }");
            assertEquals("rtl", String.valueOf(page.evaluate("() => getComputedStyle(document.documentElement).direction")));
            assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= window.innerWidth"),
                    "RTL mode must not introduce horizontal overflow at desktop width");
            page.setViewportSize(390, 844);
            assertTrue((Boolean) page.evaluate("() => document.documentElement.scrollWidth <= window.innerWidth"),
                    "RTL mode must not introduce horizontal overflow at 390px narrow mobile width");

            // 6. Strict zero-CLS and zero-error proof across the full user journey
            double cls = ((Number) page.evaluate("() => window.__caliberCls || 0")).doubleValue();
            String clsSources = String.valueOf(page.evaluate("() => JSON.stringify(window.__caliberClsLog || [])"));
            assertEquals(0.0, cls, 0.0001,
                    "Cumulative Layout Shift must remain 0.0 across interactions, got " + cls + " sources=" + clsSources);
            assertTrue(consoleErrors.isEmpty(), "Expected zero console errors: " + consoleErrors);
            assertTrue(pageErrors.isEmpty(), "Expected zero page errors: " + pageErrors);
        } finally {
            server.stop();
        }
    }

    private static void seedExecutionBundle(Path repo) throws Exception {
        Path allure = Files.createDirectories(repo.resolve("allure-results"));
        Files.write(allure.resolve("failure-shot.png"), SAMPLE_PNG);
        Files.writeString(allure.resolve("failure.log"),
                "2026-12-31T15:00:00Z ERROR CheckoutPage: Expected order confirmation banner\n",
                StandardCharsets.UTF_8);
        Files.writeString(allure.resolve("pass-result.json"), """
                {
                  "uuid": "pass-1",
                  "name": "loginSucceeds",
                  "fullName": "com.example.CheckoutTest.loginSucceeds",
                  "status": "passed",
                  "start": 1735600000000,
                  "stop": 1735600000420
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(allure.resolve("fail-result.json"), """
                {
                  "uuid": "fail-1",
                  "name": "checkoutFailsWithEvidence",
                  "fullName": "com.example.CheckoutTest.checkoutFailsWithEvidence",
                  "status": "failed",
                  "statusDetails": {
                    "message": "Expected order confirmation banner to be visible",
                    "trace": "java.lang.AssertionError: Expected order confirmation banner\\n\\tat com.example.CheckoutTest.checkoutFailsWithEvidence(CheckoutTest.java:42)"
                  },
                  "attachments": [
                    {"name": "Failure Screenshot", "source": "failure-shot.png", "type": "image/png"},
                    {"name": "Execution Log", "source": "failure.log", "type": "text/plain"}
                  ],
                  "start": 1735600001000,
                  "stop": 1735600001890
                }
                """, StandardCharsets.UTF_8);

        Path surefire = Files.createDirectories(repo.resolve("target/surefire-reports"));
        Files.writeString(surefire.resolve("TEST-com.example.CheckoutTest.xml"), """
                <testsuite name="com.example.CheckoutTest" tests="2" failures="1" errors="0" skipped="0" time="1.31">
                  <testcase classname="com.example.CheckoutTest" name="loginSucceeds" time="0.42"/>
                  <testcase classname="com.example.CheckoutTest" name="checkoutFailsWithEvidence" time="0.89">
                    <failure message="Expected order confirmation banner"/>
                  </testcase>
                </testsuite>
                """, StandardCharsets.UTF_8);
    }

    private static void installClsObserver(Page page) {
        page.addInitScript("""
                window.__caliberCls = 0;
                window.__caliberClsLog = [];
                if (typeof PerformanceObserver !== 'undefined') {
                  try {
                    new PerformanceObserver(list => {
                      for (const entry of list.getEntries()) {
                        if (!entry.hadRecentInput) {
                          window.__caliberCls += entry.value;
                          window.__caliberClsLog.push({
                            value: entry.value,
                            sources: (entry.sources || []).map(s => s.node ? (s.node.id || s.node.className || s.node.tagName) : 'unknown')
                          });
                        }
                      }
                    }).observe({ type: 'layout-shift', buffered: true });
                  } catch (_) {}
                }
                """);
    }

    private static int countVisiblePrimaryButtons(Page page) {
        return ((Number) page.evaluate("""
                () => Array.from(document.querySelectorAll('.btn-primary')).filter(el => {
                  const style = getComputedStyle(el);
                  const rect = el.getBoundingClientRect();
                  return style.display !== 'none' && style.visibility !== 'hidden' && rect.width > 0 && rect.height > 0;
                }).length
                """)).intValue();
    }

    private static @Nullable Path resolveBrowserExecutable() {
        String configured = System.getProperty("shaft.dashboard.e2e.chrome", "");
        if (!configured.isBlank() && Files.isExecutable(Path.of(configured))) {
            return Path.of(configured);
        }
        for (String candidate : List.of(
                "/usr/bin/google-chrome",
                "/usr/bin/chromium",
                "/usr/bin/chromium-browser",
                "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome")) {
            Path p = Path.of(candidate);
            if (Files.isExecutable(p)) {
                return p;
            }
        }
        return null;
    }

    private static int[] parseRgb(String cssColor) {
        Matcher m = RGB_PATTERN.matcher(cssColor == null ? "" : cssColor);
        assertTrue(m.find(), "Expected rgb(...) color, got: " + cssColor);
        return new int[]{
                Integer.parseInt(m.group(1)),
                Integer.parseInt(m.group(2)),
                Integer.parseInt(m.group(3))
        };
    }

    private static double wcagContrastRatio(int[] first, int[] second) {
        double l1 = relativeLuminance(first);
        double l2 = relativeLuminance(second);
        return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
    }

    private static double relativeLuminance(int[] rgb) {
        return 0.2126 * linearize(rgb[0]) + 0.7152 * linearize(rgb[1]) + 0.0722 * linearize(rgb[2]);
    }

    private static double linearize(int channel) {
        double c = channel / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
