package com.shaft.tools.io.internal;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.FrameLocator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.ColorScheme;
import com.microsoft.playwright.options.ReducedMotion;
import com.microsoft.playwright.Playwright;
import com.sun.net.httpserver.HttpServer;
import org.testng.Assert;
import org.testng.SkipException;
import org.testng.annotations.Test;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * Opens the generated trace viewer from inside a real Allure 3 and a real Allure 2 report (issues #6731, #6752): each
 * report is generated with its cached Allure CLI, served over HTTP and driven in headless Chromium.
 */
public class TraceViewerAllureAcceptanceTest {
    private static final String RESULT = """
            {"uuid":"aaaa","historyId":"h1","name":"traceViewer","fullName":"customer.CheckoutTest.traceViewer",
             "status":"failed","stage":"finished","start":1000,"stop":2000,"statusDetails":{"message":"boom"},
             "attachments":[{"name":"SHAFT trace viewer","source":"aaaa-attachment.html","type":"text/html"}],
             "labels":[{"name":"suite","value":"CheckoutTest"}]}
            """;

    @Test(groups = "trace-viewer-browser-acceptance")
    public void viewerShouldBeUsableInsideARealAllure3Report() throws Exception {
        Path cli = Path.of(System.getProperty("user.home"), ".m2", "repository", "allure", "allure-cli",
                System.getProperty("shaft.allure.cli.version", "3.34.1"), "node_modules", "allure", "cli.js");
        verifyViewerInReportGeneratedBy(cli, List.of("node", cli.toString()),
                TraceViewerAllureAcceptanceTest::openAttachmentInAllure3, true);
    }

    @Test(groups = "trace-viewer-browser-acceptance")
    public void viewerShouldBeUsableInsideARealAllure2Report() throws Exception {
        String version = System.getProperty("shaft.allure2.cli.version", "2.46.2");
        String executable = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")
                ? "allure.bat" : "allure";
        Path cli = Path.of(System.getProperty("user.home"), ".m2", "repository", "allure", "allure2-cli", version,
                "allure-" + version, "bin", executable);
        verifyViewerInReportGeneratedBy(cli, List.of(cli.toString()),
                TraceViewerAllureAcceptanceTest::openAttachmentInAllure2, false);
    }

    private static void verifyViewerInReportGeneratedBy(Path cli, List<String> command,
                                                         BiConsumer<Page, String> openAttachment,
                                                         boolean patchAllureTheme) throws Exception {
        if (!Files.isRegularFile(cli)) {
            throw new SkipException("The Allure CLI is not cached at " + cli);
        }
        Path chrome = TraceViewerBrowserAcceptanceTest.chromeExecutable();
        Path report = generateReport(command);
        if (patchAllureTheme) {
            AllureManagerThemePatches.patchGeneratedAllureReportIndex(report);
        }
        HttpServer server = serve(report);
        try (Playwright playwright = Playwright.create();
             Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                     .setExecutablePath(chrome).setHeadless(true))) {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            for (ColorScheme scheme : List.of(ColorScheme.LIGHT, ColorScheme.DARK)) {
                verifyViewerInReport(browser, origin, scheme, ReducedMotion.NO_PREFERENCE,
                        openAttachment, patchAllureTheme);
            }
            if (patchAllureTheme) {
                verifyViewerInReport(browser, origin, ColorScheme.DARK, ReducedMotion.REDUCE,
                        openAttachment, true);
            }
        } finally {
            server.stop(0);
        }
    }

    private static Path generateReport(List<String> cliCommand) throws Exception {
        TraceViewerBrowserAcceptanceTest.ViewerFixture fixture = TraceViewerBrowserAcceptanceTest.generateViewerFixture();
        Path work = Files.createTempDirectory("trace-viewer-allure");
        Path results = Files.createDirectories(work.resolve("results"));
        Path report = work.resolve("report");
        Files.copy(fixture.html(), results.resolve("aaaa-attachment.html"));
        Files.writeString(results.resolve("aaaa-result.json"), RESULT);
        List<String> command = new ArrayList<>(cliCommand);
        command.addAll(List.of("generate", results.toString(), "-o", report.toString()));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        Assert.assertTrue(process.waitFor(120, TimeUnit.SECONDS) && process.exitValue() == 0, output);
        return report;
    }

    private static HttpServer serve(Path report) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            Path file = report.resolve(path.equals("/") ? "index.html" : path.substring(1)).normalize();
            if (!file.startsWith(report) || !Files.isRegularFile(file)) {
                exchange.sendResponseHeaders("/favicon.ico".equals(path) ? 204 : 404, -1);
            } else {
                byte[] body = Files.readAllBytes(file);
                exchange.getResponseHeaders().add("Content-Type", contentType(file.getFileName().toString()));
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();
        return server;
    }

    private static String contentType(String name) {
        if (name.endsWith(".html")) {
            return "text/html";
        }
        if (name.endsWith(".js")) {
            return "text/javascript";
        }
        if (name.endsWith(".css")) {
            return "text/css";
        }
        if (name.endsWith(".svg")) {
            return "image/svg+xml";
        }
        if (name.endsWith(".woff2")) {
            return "font/woff2";
        }
        return name.endsWith(".json") ? "application/json" : "application/octet-stream";
    }

    private static void openAttachmentInAllure3(Page page, String origin) {
        page.navigate(origin);
        page.getByText("traceViewer").first().click();
        page.getByText("SHAFT trace viewer").first().click();
        page.locator("[data-testid*=attachment], [class*=ttachment]").first().click();
    }

    private static void openAttachmentInAllure2(Page page, String origin) {
        page.navigate(origin + "#suites");
        page.getByText("CheckoutTest").first().click();
        page.getByText("traceViewer").first().click();
        page.getByText("SHAFT trace viewer").first().click();
    }

    private static boolean isExternal(String url, String origin) {
        return !url.startsWith(origin) && !url.startsWith("data:") && !url.startsWith("blob:")
                && !url.startsWith("about:");
    }

    private static void verifyViewerInReport(Browser browser, String origin, ColorScheme scheme,
                                             ReducedMotion motion,
                                             BiConsumer<Page, String> openAttachment,
                                             boolean verifyCaliberHostPatch) {
        var context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900)
                .setColorScheme(scheme).setReducedMotion(motion));
        try {
            Page page = context.newPage();
            List<String> problems = new ArrayList<>();
            page.onPageError(problems::add);
            page.onConsoleMessage(msg -> {
                if ("error".equalsIgnoreCase(msg.type()) && !isKnownAllureHostConsoleNoise(msg.text())) {
                    problems.add("console error: " + msg.text());
                }
            });
            page.onRequest(request -> {
                if (request.frame().parentFrame() != null && isExternal(request.url(), origin)) {
                    problems.add("viewer external request " + request.url());
                }
            });
            openAttachment.accept(page, origin);
            if (verifyCaliberHostPatch) {
                assertCaliberHostHeader(page, scheme, motion);
            }
            FrameLocator frame = page.frameLocator("iframe").first();
            frame.locator("#theme-toggle").waitFor();
            frame.locator("#action-search").waitFor();
            Assert.assertTrue(frame.locator("#action-search").isVisible(), "The viewer must render in Allure.");
            Assert.assertTrue(frame.locator("button[data-tab=console]").isVisible());
            Assert.assertTrue(frame.locator("button[data-tab=comparison]").isVisible(),
                    "Snapshot tabs carry captured evidence, so they stay visible.");
            Assert.assertTrue(frame.locator("button[data-tab=mobile]").isHidden(),
                    "#6730: a web trace has no mobile evidence, so that tab stays hidden in Allure too.");
            assertThemeFollowsAllure(frame, scheme);
            String pressed = frame.locator("#theme-toggle").getAttribute("aria-pressed");
            frame.locator("#theme-toggle").click();
            Assert.assertNotEquals(frame.locator("#theme-toggle").getAttribute("aria-pressed"), pressed,
                    "The manual theme toggle must work inside Allure's sandboxed frame.");
            frame.locator("#theme-toggle").click();
            keepScreenshot(page, scheme == ColorScheme.DARK ? "-allure-dark" : "-allure-light");
            Assert.assertTrue(problems.isEmpty(), "The viewer must not error or reach the network: " + problems);
        } finally {
            context.close();
        }
    }

    private static boolean isKnownAllureHostConsoleNoise(String text) {
        if (text == null) {
            return false;
        }
        return text.contains("Unrecognized Content-Security-Policy directive 'navigate-to'")
                || text.contains("Failed to load resource: the server responded with a status of 404");
    }

    private static void assertCaliberHostHeader(Page page, ColorScheme scheme, ReducedMotion motion) {
        page.locator("#shaft-header-buttons").waitFor();
        String headerBg = String.valueOf(page.locator("#shaft-header-buttons")
                .evaluate("e => getComputedStyle(e).backgroundColor"));
        if (scheme == ColorScheme.DARK) {
            Assert.assertEquals(headerBg, "rgb(15, 23, 42)", "Allure 3 dark header bar must use Obsidian #0F172A");
        } else {
            Assert.assertEquals(headerBg, "rgb(255, 255, 255)", "Allure 3 light header bar must use #FFFFFF");
        }
        String selectBorder = String.valueOf(page.locator("#shaft-theme-select")
                .evaluate("e => getComputedStyle(e).borderTopColor"));
        double contrast = TraceViewerBrowserAcceptanceTest.rgbContrastRatio(selectBorder, headerBg);
        Assert.assertTrue(contrast >= 3.0,
                "Allure 3 theme selector border contrast must be >= 3.0:1 (" + selectBorder + " on " + headerBg + "): "
                        + contrast);
        page.locator("#shaft-theme-select").focus();
        page.keyboard().press("Tab");
        var focusedHeaderBtn = page.locator("#shaft-header-buttons .shaft-header-btn").first();
        Assert.assertEquals(focusedHeaderBtn.evaluate(
                        "e => e === document.activeElement && e.matches(':focus-visible') && getComputedStyle(e).outlineStyle !== 'none' && parseFloat(getComputedStyle(e).outlineWidth) >= 1"),
                true, "Allure 3 header control must render a visible focus outline on keyboard navigation");
        String focusOutline = String.valueOf(focusedHeaderBtn.evaluate("e => getComputedStyle(e).outlineColor"));
        double focusContrast = TraceViewerBrowserAcceptanceTest.rgbContrastRatio(focusOutline, headerBg);
        Assert.assertTrue(focusContrast >= 3.0,
                "Allure 3 focus outline contrast must be >= 3.0:1 (" + focusOutline + " on " + headerBg + "): "
                        + focusContrast);
        if (motion == ReducedMotion.REDUCE) {
            Assert.assertEquals(page.locator(".shaft-header-btn").first()
                    .evaluate("e => getComputedStyle(e).transitionDuration"), "0s");
            String animDurations = String.valueOf(page.evaluate("""
                    () => {
                      const a = document.createElement('span');
                      a.className = 'caliber-confirm-pulse';
                      const b = document.createElement('span');
                      b.className = 'caliber-optical-icon-swap';
                      document.body.append(a, b);
                      const res = getComputedStyle(a).animationDuration + '|' + getComputedStyle(b).animationDuration;
                      a.remove();
                      b.remove();
                      return res;
                    }"""));
            Assert.assertEquals(animDurations, "0s|0s",
                    "Allure 3 ConfirmPulse and OpticalIconSwap must clamp to 0s under prefers-reduced-motion: reduce");
        }
        @SuppressWarnings("unchecked")
        List<String> bannedFound = (List<String>) page.evaluate("""
                () => {
                  const banned = [
                    '#c4162a','#526378','#e11d48','#06080d','#10141c','#161c28','#f2f7ff',
                    '#ff3b4d','#2f7dff','#61d4ff','#1b5fd6','#0a6fbf','#0060a8','#006ec0',
                    '#0162ab','#00e5ff','#474747','#484848','#083344','#06b6d4','#0b1220',
                    '#07111f','#102a31','#00263f','#af0505','#ffb547','#ffc46b','#7fd8c4',
                    '#4cc2ff','#8cc8ff','#7cc4fa','#f5fdff','#dff5f4','#0ea5e9','#14b8a6',
                    '#00447a','#b3dcff','#d9eeff'
                  ];
                  const styles = ['shaft-allure-theme-colors','shaft-header-buttons-style']
                    .map(id => (document.getElementById(id)?.textContent || '').toLowerCase()).join('\\n');
                  return banned.filter(hex => styles.includes(hex));
                }""");
        Assert.assertTrue(bannedFound.isEmpty(), "Patched Allure 3 host CSS contains banned hexes: " + bannedFound);
    }

    private static void assertThemeFollowsAllure(FrameLocator frame, ColorScheme scheme) {
        double luminance = ((Number) frame.locator("body").evaluate("""
                body => { const m = getComputedStyle(body).backgroundColor.match(/\\d+/g).map(Number);
                  return (0.2126 * m[0] + 0.7152 * m[1] + 0.0722 * m[2]) / 255; }""")).doubleValue();
        if (scheme == ColorScheme.DARK) {
            Assert.assertTrue(luminance < 0.25, "The viewer must follow Allure's dark theme: " + luminance);
        } else {
            Assert.assertTrue(luminance > 0.75, "The viewer must follow Allure's light theme: " + luminance);
        }
    }

    private static void keepScreenshot(Page page, String suffix) {
        String target = System.getProperty("shaft.trace.viewer.screenshot", "");
        if (target.isBlank()) {
            return;
        }
        Path base = Path.of(target).toAbsolutePath().normalize();
        String name = base.getFileName().toString();
        int dot = name.lastIndexOf('.');
        page.screenshot(new Page.ScreenshotOptions().setFullPage(true).setPath(base.resolveSibling(
                dot < 0 ? name + suffix : name.substring(0, dot) + suffix + name.substring(dot))));
    }
}
