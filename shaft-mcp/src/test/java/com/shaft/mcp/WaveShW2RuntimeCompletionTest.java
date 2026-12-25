package com.shaft.mcp;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WaveShW2RuntimeCompletionTest {
    @TempDir
    Path temp;

    @Test
    void desktopSupervisedA11yGenerationOcclusionAndWin32Pacing() {
        SupervisedA11yWorker worker = new SupervisedA11yWorker(Duration.ofMillis(80));
        List<CoordinateMapperOcclusionPreflight.Window> zOrder = List.of(
                new CoordinateMapperOcclusionPreflight.Window("popup-toast", 10, 10, 80, 40),
                new CoordinateMapperOcclusionPreflight.Window("editor-main", 0, 0, 800, 600));
        try (DesktopA11yRuntimeBridge bridge = new DesktopA11yRuntimeBridge(worker, () -> zOrder)) {
            McpProcessRunner runner = new McpProcessRunner() {
                @Override
                public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                    return new ProcessResult(0, "", "", false);
                }

                @Override
                public Process start(List<String> command, Path wd, Map<String, String> env) {
                    throw new IllegalStateException("unused");
                }
            };
            DesktopMcpService service = new DesktopMcpService(
                    McpWorkspacePolicy.of(temp), runner, null, null, List::of, bridge);

            String sid = "w2-desk";
            McpSessionContext session = McpSessionRegistry.session(sid);
            session.setActiveDesktopWindow("editor-main");
            try {
                Map<String, Object> tree = service.inspectTree("editor-main", sid);
                assertEquals(1, tree.get("generation"));
                assertEquals(1, session.desktopA11yGeneration());
                assertEquals(false, bridge.captureIndependenceMetadata().get("captureBlockedByA11y"));

                // Pre-click occlusion preflight blocks clicking an obscuring popup window.
                Map<String, Object> occluded = service.clickDesktop(null, 25, 25, sid);
                assertEquals(false, occluded.get("clicked"));
                assertEquals(true, occluded.get("occluded"));
                assertEquals("popup-toast", occluded.get("hitWindowId"));
                assertEquals("editor-main", occluded.get("targetWindowId"));
                assertEquals(false, occluded.get("focusOk"));

                // Unoccluded click passes preflight (no popup at 400,400).
                assertNull(bridge.occlusionDiagnostic(400, 400, "editor-main"));
                assertNull(bridge.occlusionDiagnostic(25, 25, ""));

                // Simulate hung A11y call bumping worker generation -> stale @e1 fails fast.
                CountDownLatch hung = new CountDownLatch(1);
                assertThrows(IllegalStateException.class, () -> worker.call(() -> {
                    hung.await();
                    return "late";
                }));
                assertEquals(2, bridge.generation());
                session.replaceElementRefs(Map.of(
                        "@e1", new McpSessionContext.ElementRefEntry("@e1", "button", "Save", "", "", "ACCESSIBILITY_ID", "Save")),
                        "h", "@e1");
                session.setDesktopA11yGeneration(1);
                IllegalStateException stale = assertThrows(
                        IllegalStateException.class,
                        () -> service.clickDesktop("@e1", null, null, sid));
                assertTrue(stale.getMessage().contains(DesktopA11yRuntimeBridge.STALE_A11Y_REF_CODE));

                // Win32 pacing verification metadata: SendWait fallback never claims eventsVerified=true.
                Map<String, Object> sendWaitTyped = DesktopA11yRuntimeBridge.attachWin32PacingMetadata(
                        Map.of("typed", true, "backend", "windows-sendkeys"), "hi world", 0);
                assertEquals(1, sendWaitTyped.get("intervalMs"));
                assertEquals(16, sendWaitTyped.get("expectedEvents"));
                assertEquals(-1, sendWaitTyped.get("insertedEvents"));
                assertEquals(false, sendWaitTyped.get("eventsVerified"));
                assertEquals("unverified_sendwait", sendWaitTyped.get("verificationMode"));

                // Only native SendInput with exact inserted count on non-empty text marks eventsVerified=true.
                Map<String, Object> nativeVerified = DesktopA11yRuntimeBridge.attachWin32PacingMetadata(
                        Map.of("typed", true, "backend", "windows-sendinput"), "hi world", 0, 16);
                assertEquals(true, nativeVerified.get("eventsVerified"));
                assertEquals("native_sendinput", nativeVerified.get("verificationMode"));
                assertEquals(false, DesktopA11yRuntimeBridge.attachWin32PacingMetadata(
                        Map.of("typed", true), "", 0, 0).get("eventsVerified"));
                assertEquals(false, DesktopA11yRuntimeBridge.attachWin32PacingMetadata(
                        Map.of("typed", false), "hi", 0, 4).get("eventsVerified"));
                service.close();
            } finally {
                McpSessionRegistry.closeSession(sid);
            }
        }
    }

    @Test
    void generationFencedAriaSnapshotsPortalsIframeOffsetsSpillAndResolver() throws Exception {
        assertEquals("g7:f2-e3", McpAriaSnapshotFencer.formatRef(7, 2, 3));
        assertThrows(IllegalArgumentException.class, () -> McpAriaSnapshotFencer.formatRef(0, 0, 1));
        assertTrue(McpAriaSnapshotFencer.isCompositeRef("g7:f2-e3"));
        assertFalse(McpAriaSnapshotFencer.isCompositeRef("e3"));
        assertTrue(McpAriaSnapshotFencer.isLikelyUnprefixedRef("14"));
        assertTrue(McpAriaSnapshotFencer.isLikelyUnprefixedRef("e14"));
        assertTrue(McpAriaSnapshotFencer.isLikelyUnprefixedRef("f0-e14"));

        McpAriaSnapshotFencer.ParsedRef parsed = McpAriaSnapshotFencer.parseRef("g7:f2-e3");
        assertEquals(7L, parsed.generation());
        assertEquals(2, parsed.frameOrdinal());
        assertEquals(3, parsed.nodeSequence());
        assertEquals("g7:f2-e3", parsed.canonical());

        IllegalArgumentException malformed = assertThrows(
                IllegalArgumentException.class, () -> McpAriaSnapshotFencer.parseRef("14"));
        assertTrue(malformed.getMessage().contains(McpAriaSnapshotFencer.MALFORMED_REF_ERROR));
        assertThrows(IllegalArgumentException.class, () -> McpAriaSnapshotFencer.parseRef("g0:f0-e1"));

        IllegalStateException stale = assertThrows(
                IllegalStateException.class, () -> McpAriaSnapshotFencer.requireCurrentRef("g6:f0-e1", 7));
        assertTrue(stale.getMessage().contains(McpAriaSnapshotFencer.STALE_REF_ERROR));
        assertEquals(7L, McpAriaSnapshotFencer.requireCurrentRef("g7:f0-e1", 7).generation());

        // Recursive iframe offset + border accumulation (#1910).
        McpAriaSnapshotFencer.Box accumulated = McpAriaSnapshotFencer.accumulateIframeBox(
                new McpAriaSnapshotFencer.Box(10, 20, 100, 30),
                List.of(
                        new McpAriaSnapshotFencer.IframeOffset(1, 50, 40, 2, 3),
                        new McpAriaSnapshotFencer.IframeOffset(2, 15, 25, 1, 1)));
        assertEquals(new McpAriaSnapshotFencer.Box(78, 89, 100, 30), accumulated);
        assertEquals("[box=78,89,100,30]", accumulated.format());
        assertEquals("- button \"Save\"", McpAriaSnapshotFencer.stripCursorPointerNoise("- button \"Save\" [cursor=pointer]"));

        // Body-level portals + host-side ref->URL map + find() pagination (#1177).
        String html = """
                <html><body>
                  <button id="saveBtn" data-box="10,20,80,30">Save</button>
                  <a href="/docs/guide">User Guide</a>
                  <dialog open><button id="confirmPortal">Confirm Portal</button></dialog>
                  <div class="cdk-overlay-container"><div role="menuitem">Overlay Item</div></div>
                  <div popover="auto">Floating Popover</div>
                </body></html>
                """;
        McpAriaSnapshotFencer.FencedSnapshot snap = McpAriaSnapshotFencer.buildFromHtml(
                html,
                "https://shaft.example/app/",
                3L,
                1,
                List.of(new McpAriaSnapshotFencer.IframeOffset(1, 100, 50, 2, 2)),
                true,
                McpAriaSnapshotFencer.DEFAULT_MAX_INLINE_BYTES,
                temp);
        assertFalse(snap.spilled());
        assertTrue(snap.inlineYaml().contains("# generation: 3"));
        assertTrue(snap.inlineYaml().contains("[ref=g3:f1-e1]"));
        assertTrue(snap.inlineYaml().contains("[box=112,72,80,30]"));
        assertTrue(snap.inlineYaml().contains("[portal]"));
        assertEquals("https://shaft.example/docs/guide", snap.refUrlMap().get("g3:f1-e2"));

        List<McpAriaSnapshotFencer.IndexedNode> foundButtons =
                McpAriaSnapshotFencer.find(snap.nodes(), "confirm", "button", "g3:f1-e1", 10);
        assertEquals(1, foundButtons.size());
        assertEquals("Confirm Portal", foundButtons.getFirst().name());
        assertTrue(McpAriaSnapshotFencer.find(snap.nodes(), null, null, "g3:f9-e1", 10).isEmpty());

        // >maxInlineBytes spill to Path.toRealPath()-confined .shaft/mcp-output/page-g4.yml.
        String hugeYaml = "- button \"Item\" [cursor=pointer]\n".repeat(400);
        McpAriaSnapshotFencer.FencedSnapshot spilled = McpAriaSnapshotFencer.fenceRawYaml(hugeYaml, 4L, 512, temp);
        assertTrue(spilled.spilled());
        assertNotNull(spilled.spillPath());
        assertTrue(Files.isRegularFile(spilled.spillPath()));
        assertTrue(spilled.spillPath().toString().endsWith("page-g4.yml"));
        assertFalse(Files.readString(spilled.spillPath()).contains("[cursor=pointer]"));

        // McpElementRefResolver validates composite ref generation & rejects dropped prefix.
        McpSessionRegistry.runInScope("w2-refs", false, () -> {
            McpSessionContext ctx = McpSessionRegistry.currentSession();
            ctx.replaceFencedSnapshot(
                    3L,
                    Map.of("g3:f1-e1", new McpSessionContext.ElementRefEntry(
                            "g3:f1-e1", "button", "Save", "#saveBtn", "//*[@id='saveBtn']", "ID", "saveBtn")),
                    snap.refUrlMap(),
                    "h3",
                    snap.inlineYaml());
            assertEquals("https://shaft.example/docs/guide", ctx.resolvedUrlForRef("g3:f1-e2"));
            assertEquals("//*[@id='saveBtn']", McpElementRefResolver.resolve(null, "g3:f1-e1").value());
            IllegalStateException staleRef = assertThrows(
                    IllegalStateException.class, () -> McpElementRefResolver.resolve(null, "g2:f1-e1"));
            assertTrue(staleRef.getMessage().contains(McpAriaSnapshotFencer.STALE_REF_ERROR));
            IllegalArgumentException droppedPrefix = assertThrows(
                    IllegalArgumentException.class, () -> McpElementRefResolver.resolve(null, "14"));
            assertTrue(droppedPrefix.getMessage().contains(McpAriaSnapshotFencer.MALFORMED_REF_ERROR));
            return null;
        });
        McpSessionRegistry.closeSession("w2-refs");
    }

    @Test
    void localActCacheSecretIsolationAndSecurityGuards() throws Exception {
        // URL normalization strips analytics params while retaining functional query params.
        assertEquals(
                "https://shop.example/checkout?item=42&step=2",
                McpActionCache.normalizeUrl("https://SHOP.EXAMPLE/checkout?utm_source=x&step=2&fbclid=abc&item=42&_ga=1"));

        McpActionCache cache = new McpActionCache(temp, "checkout-suite", 1);
        String chain = "[[\"hasTagName\",\"button\"],[\"containsText\",\"Pay Now\"]]";
        String url = "https://shop.example/checkout?utm_campaign=spring&item=42";

        McpActionCache.LookupResult miss = cache.lookup(url, "click", "Click Pay Now", null, null);
        assertEquals(McpActionCache.CacheStatus.MISS, miss.status());

        McpActionCache.LookupResult stored = cache.recordVerified(
                url, "click", "Click Pay Now", null, null, chain, "dom-v1");
        assertEquals(McpActionCache.CacheStatus.HIT, stored.status());
        assertTrue(stored.javaCodeMarkdown().contains("### Ran SHAFT Java code"));
        assertTrue(stored.javaCodeMarkdown().contains("SHAFT.GUI.Locator.hasTagName(\"button\")"));
        assertTrue(Files.isRegularFile(cache.suiteFile()));

        // Zero-LLM replay HIT across different analytics query params.
        McpActionCache.LookupResult hit = cache.lookup(
                "https://shop.example/checkout?item=42&gclid=999", "click", "  click   pay now ", null, null);
        assertEquals(McpActionCache.CacheStatus.HIT, hit.status());
        assertEquals(0, hit.llmCallsUsed());
        assertEquals(chain, hit.entry().locatorChainJson());

        // Stale selector healing atomically updates cache.
        String healedChain = "[[\"hasTagName\",\"button\"],[\"hasAttribute\",\"data-testid\",\"pay-v2\"]]";
        McpActionCache.LookupResult healed = cache.healStaleEntry(
                url, "click", "Click Pay Now", null, healedChain, "dom-v2");
        assertEquals(McpActionCache.CacheStatus.MISS_STALE_SELECTOR, healed.status());
        assertEquals(1, healed.llmCallsUsed());
        assertEquals(healedChain, cache.lookup(url, "click", "Click Pay Now", null, null).entry().locatorChainJson());

        // %SECRET_KEY% forces CacheStatus.DISABLED everywhere and expands only at execution time.
        assertEquals(McpActionCache.CacheStatus.DISABLED,
                cache.lookup(url, "type", "Enter password", null, "%USER_PASSWORD%").status());
        assertEquals(McpActionCache.CacheStatus.DISABLED,
                cache.recordVerified(url, "type", "Enter password", null, "%USER_PASSWORD%", chain, "dom-v2").status());
        assertEquals(McpActionCache.CacheStatus.DISABLED,
                cache.healStaleEntry(url, "type", "Type %USER_PASSWORD%", null, chain, "dom-v2").status());
        assertEquals("s3cr3t!", McpActionCache.resolveSecretsForExecution(
                "%USER_PASSWORD%", k -> "USER_PASSWORD".equals(k) ? "s3cr3t!" : null));
        assertThrows(IllegalStateException.class,
                () -> McpActionCache.resolveSecretsForExecution("%MISSING_KEY%", k -> null));

        System.setProperty("shaft.secret.DEMO_TOKEN", "tok-live-123");
        try {
            assertEquals("tok-live-123", ElementService.resolveExecutionSecretsIfPresent("%DEMO_TOKEN%"));
            assertEquals("plain-text", ElementService.resolveExecutionSecretsIfPresent("plain-text"));
        } finally {
            System.clearProperty("shaft.secret.DEMO_TOKEN");
        }

        // Compound dialog + filechooser queue (#44595).
        McpBrowserSecurityGuard.ModalQueue queue = new McpBrowserSecurityGuard.ModalQueue();
        List<String> order = new ArrayList<>();
        queue.enqueue(new McpBrowserSecurityGuard.PendingModal(
                McpBrowserSecurityGuard.ModalKind.DIALOG, "Confirm upload", () -> order.add("dialog")));
        queue.enqueue(new McpBrowserSecurityGuard.PendingModal(
                McpBrowserSecurityGuard.ModalKind.FILE_CHOOSER, "Pick file", () -> order.add("filechooser")));
        McpBrowserSecurityGuard.ModalDrainResult drained = queue.drainAll(10);
        assertEquals(2, drained.clearedCount());
        assertEquals(0, drained.remainingCount());
        assertEquals(List.of("DIALOG", "FILE_CHOOSER"), drained.clearedKinds());
        assertEquals(List.of("dialog", "filechooser"), order);

        // Navigation, new-tab, URL redaction, secure loopback cookies, CDP headers, DNS rebinding (CVE-2025-9611).
        McpBrowserSecurityGuard.validateNavigationUrl("https://app.example/home", false);
        McpBrowserSecurityGuard.validateNavigationUrl("about:blank", false);
        McpBrowserSecurityGuard.validateNavigationUrl("file:///tmp/demo.html", true);
        assertThrows(SecurityException.class, () -> McpBrowserSecurityGuard.validateNavigationUrl("file:///etc/passwd", false));
        assertThrows(SecurityException.class, () -> McpBrowserSecurityGuard.validateNavigationUrl("javascript:alert(1)", false));
        assertThrows(IllegalArgumentException.class, () -> McpBrowserSecurityGuard.validateNavigationUrl(" ", false));
        assertThrows(SecurityException.class, () -> new BrowserService().navigate("file:///etc/passwd", false));

        assertTrue(McpBrowserSecurityGuard.isInterceptableNewTabUrl("https://app.example/next"));
        assertFalse(McpBrowserSecurityGuard.isInterceptableNewTabUrl("about:blank"));
        assertFalse(McpBrowserSecurityGuard.isInterceptableNewTabUrl("javascript:void(0)"));

        assertEquals(
                "https://app.example/cb?code=[REDACTED]&state=[REDACTED]&view=full#ok",
                McpBrowserSecurityGuard.redactUrlParams("https://app.example/cb?code=abc&state=xyz&view=full#ok"));

        assertTrue(McpBrowserSecurityGuard.isSecureLoopbackCookieHost("app.localhost:8443"));
        assertTrue(McpBrowserSecurityGuard.isSecureLoopbackCookieHost("127.0.1.5"));
        assertTrue(McpBrowserSecurityGuard.isSecureLoopbackCookieHost("[::1]:8081"));
        assertFalse(McpBrowserSecurityGuard.isSecureLoopbackCookieHost("evil.example"));
        assertFalse(McpBrowserSecurityGuard.isSecureLoopbackCookieHost("127.999.0.1"));

        Map<String, String> cdpHeaders = McpBrowserSecurityGuard.cdpVersionHeaders(Map.of("Authorization", "Bearer abc"));
        assertEquals("application/json", cdpHeaders.get("Accept"));
        assertEquals("Bearer abc", cdpHeaders.get("Authorization"));

        assertTrue(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin("127.0.0.1:8081", "http://localhost:3000", Set.of()));
        assertTrue(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin("mcp.internal:8081", null, Set.of("mcp.internal")));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin("rebind.evil.test", null, Set.of()));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin("127.0.0.1:8081", "https://evil.test", Set.of()));

        assertTrue(McpBrowserSecurityGuard.waitForSettledDomScript(400, 3000).contains("MutationObserver"));
        assertTrue(McpBrowserSecurityGuard.rolelessScrollableDivWheelScript(240).contains("overflowY"));

        // Servlet Host/Origin filter enforcement.
        McpHttpHostOriginFilter filter = new McpHttpHostOriginFilter("trusted.internal");
        MockHttpServletRequest badReq = new MockHttpServletRequest("POST", "/mcp");
        badReq.addHeader("Host", "rebind.evil.test:8081");
        MockHttpServletResponse badRes = new MockHttpServletResponse();
        AtomicInteger passedThrough = new AtomicInteger();
        FilterChain chainFn = (req, res) -> passedThrough.incrementAndGet();
        filter.doFilter(badReq, badRes, chainFn);
        assertEquals(403, badRes.getStatus());
        assertEquals(0, passedThrough.get());

        MockHttpServletRequest okReq = new MockHttpServletRequest("POST", "/mcp");
        okReq.addHeader("Host", "127.0.0.1:8081");
        okReq.addHeader("Origin", "http://localhost:5173");
        MockHttpServletResponse okRes = new MockHttpServletResponse();
        filter.doFilter(okReq, okRes, chainFn);
        assertEquals(200, okRes.getStatus());
        assertEquals(1, passedThrough.get());
    }

    @Test
    void mobileSpatialSelectorsCanonicalQuiescenceEphemeralPortAndIosPreflights() {
        McpMobileSpatialAndQuiescence.Rect parsedBounds =
                McpMobileSpatialAndQuiescence.parseAndroidBounds("[10,20][110,60]").orElseThrow();
        assertEquals(new McpMobileSpatialAndQuiescence.Rect(10, 20, 100, 40), parsedBounds);
        assertTrue(McpMobileSpatialAndQuiescence.parseAndroidBounds("bad").isEmpty());

        McpMobileSpatialAndQuiescence.MobileNode card = new McpMobileSpatialAndQuiescence.MobileNode(
                "card", "Card", new McpMobileSpatialAndQuiescence.Rect(0, 0, 300, 200), null);
        McpMobileSpatialAndQuiescence.MobileNode label = new McpMobileSpatialAndQuiescence.MobileNode(
                "lbl", "Email", new McpMobileSpatialAndQuiescence.Rect(20, 40, 80, 30), "card");
        McpMobileSpatialAndQuiescence.MobileNode inputRight = new McpMobileSpatialAndQuiescence.MobileNode(
                "inp", "Email Input", new McpMobileSpatialAndQuiescence.Rect(110, 40, 150, 30), "card");
        McpMobileSpatialAndQuiescence.MobileNode submitBelow = new McpMobileSpatialAndQuiescence.MobileNode(
                "btn", "Submit", new McpMobileSpatialAndQuiescence.Rect(20, 100, 120, 40), "card");
        McpMobileSpatialAndQuiescence.MobileNode headerAbove = new McpMobileSpatialAndQuiescence.MobileNode(
                "hdr", "Header", new McpMobileSpatialAndQuiescence.Rect(20, 5, 120, 25), "card");
        List<McpMobileSpatialAndQuiescence.MobileNode> all = List.of(card, label, inputRight, submitBelow, headerAbove);

        assertEquals("btn", McpMobileSpatialAndQuiescence.below(label, all).orElseThrow().id());
        assertEquals("hdr", McpMobileSpatialAndQuiescence.above(label, all).orElseThrow().id());
        assertEquals("inp", McpMobileSpatialAndQuiescence.rightOf(label, all).orElseThrow().id());
        assertEquals("lbl", McpMobileSpatialAndQuiescence.leftOf(inputRight, all).orElseThrow().id());
        assertEquals(List.of("card"), McpMobileSpatialAndQuiescence.containsChild(label, all).stream()
                .map(McpMobileSpatialAndQuiescence.MobileNode::id).toList());
        assertEquals(4, McpMobileSpatialAndQuiescence.childOf(card, all).size());

        // Canonical WindowRoots order yields identical hash regardless of input order (#3756).
        McpMobileSpatialAndQuiescence.WindowRoot r1 =
                new McpMobileSpatialAndQuiescence.WindowRoot(2, "com.app.main", "[0,0][1080,2400]", "<App/>");
        McpMobileSpatialAndQuiescence.WindowRoot r2 =
                new McpMobileSpatialAndQuiescence.WindowRoot(1, "com.android.systemui", "[0,0][1080,80]", "<Bar/>");
        assertEquals(
                McpMobileSpatialAndQuiescence.canonicalWindowRootsHash(List.of(r1, r2)),
                McpMobileSpatialAndQuiescence.canonicalWindowRootsHash(List.of(r2, r1)));

        // Early-exit settle loop breaks immediately on quiet probe (#3860).
        McpMobileSpatialAndQuiescence.QuiescenceResult quiet = McpMobileSpatialAndQuiescence.waitForWindowToSettle(
                () -> List.of(r1, r2), () -> true, 400L, 5L, 1_500L);
        assertTrue(quiet.settled());
        assertTrue(quiet.earlyExit());
        assertEquals(1, quiet.polls());
        assertTrue(quiet.elapsedMs() < 400L);

        // Consecutive identical canonical hashes settle cleanly.
        McpMobileSpatialAndQuiescence.QuiescenceResult steady = McpMobileSpatialAndQuiescence.waitForWindowToSettle(
                () -> List.of(r1, r2), () -> false, 400L, 1L, 1_500L);
        assertTrue(steady.settled());
        assertFalse(steady.earlyExit());
        assertEquals(2, steady.polls());

        // Stuck splash animation leash (starting_reveal) diagnosed explicitly (#3756).
        AtomicInteger seq = new AtomicInteger();
        McpMobileSpatialAndQuiescence.QuiescenceResult stuck = McpMobileSpatialAndQuiescence.waitForWindowToSettle(
                () -> List.of(new McpMobileSpatialAndQuiescence.WindowRoot(
                        3, "starting_reveal", "[0,0][1080,2400]", "<S n='" + seq.incrementAndGet() + "'/>")),
                () -> false, 300L, 2L, 5L);
        assertFalse(stuck.settled());
        assertTrue(stuck.splashLeashStuck());
        assertTrue(stuck.diagnostic().contains("starting_reveal"));

        // Ephemeral port allocation avoids hardcoded singleton port 7001 (#3191).
        int p1 = McpMobileSpatialAndQuiescence.allocateEphemeralPort();
        assertTrue(p1 > 0 && p1 <= 65535);
        assertNotEquals(7001, p1);

        // Xcode simulator CPU arch preflight (#2932).
        assertTrue(McpMobileSpatialAndQuiescence.preflightIosSimulatorArchitecture("aarch64", "arm64", false).compatible());
        McpMobileSpatialAndQuiescence.IosArchPreflightResult rosetta =
                McpMobileSpatialAndQuiescence.preflightIosSimulatorArchitecture("aarch64", "x86_64", true);
        assertTrue(rosetta.compatible());
        assertTrue(rosetta.diagnostic().contains("Rosetta"));
        assertFalse(McpMobileSpatialAndQuiescence.preflightIosSimulatorArchitecture("arm64", "x86_64", false).compatible());

        // Bounded iOS WKWebView cross-origin iframe dump (#2293).
        String smallXml = "<App><XCUIElementTypeWebView><XCUIElementTypeButton/></XCUIElementTypeWebView></App>";
        assertEquals(smallXml, McpMobileSpatialAndQuiescence.boundWkWebViewHierarchy(smallXml, 500));
        String hugeWebView = "<App><XCUIElementTypeWebView>" + "<XCUIElementTypeOther/>".repeat(80)
                + "</XCUIElementTypeWebView></App>";
        String bounded = McpMobileSpatialAndQuiescence.boundWkWebViewHierarchy(hugeWebView, 120);
        assertTrue(bounded.contains("WKWebView cross-origin subtree truncated"));
        assertTrue(bounded.length() < hugeWebView.length());
    }

    @Test
    void edgeBranchesForHighPatchCoverage() throws Exception {
        // McpActionCache edge branches: validation, confirmation threshold > 1, malformed/empty URL, ports, corrupt file.
        assertThrows(IllegalArgumentException.class, () -> new McpActionCache(temp, "../bad", 1));
        assertThrows(IllegalArgumentException.class, () -> new McpActionCache(temp, "ok", 0));
        assertEquals("", McpActionCache.normalizeUrl(null));
        assertEquals("", McpActionCache.normalizeUrl(" "));
        assertEquals("https://host.test:8443/", McpActionCache.normalizeUrl("https://host.test:8443"));
        assertEquals("/relative/path", McpActionCache.normalizeUrl("/relative/path"));
        assertEquals("://broken url", McpActionCache.normalizeUrl("://broken url"));
        assertEquals("", McpActionCache.resolveSecretsForExecution(null, k -> "v"));
        assertEquals("", McpActionCache.resolveSecretsForExecution("", k -> "v"));

        McpActionCache multi = new McpActionCache(temp, "threshold-two", 2);
        String chain = "[[\"hasTagName\",\"button\"]]";
        assertEquals(McpActionCache.CacheStatus.MISS,
                multi.recordVerified("https://a.test/p?k=1&&flag", "click", "Go", "#s", null, chain, "h1").status());
        assertEquals(McpActionCache.CacheStatus.MISS,
                multi.lookup("https://a.test/p?k=1&flag", "click", "Go", "#s", null).status());
        assertEquals(McpActionCache.CacheStatus.HIT,
                multi.recordVerified("https://a.test/p?k=1&flag", "click", "Go", "#s", null, chain, "h1").status());
        Files.writeString(multi.suiteFile(), "not-json");
        assertEquals(McpActionCache.CacheStatus.MISS,
                multi.lookup("https://a.test/p?k=1&flag", "click", "Go", "#s", null).status());
        Files.writeString(multi.suiteFile(), "   ");
        assertEquals(McpActionCache.CacheStatus.MISS,
                multi.lookup("https://a.test/p?k=1&flag", "click", "Go", "#s", null).status());

        // McpAriaSnapshotFencer edge branches: null/empty inputs, input types, invalid data-box, spill fallback, null workspace.
        assertEquals("", McpAriaSnapshotFencer.stripCursorPointerNoise(null));
        assertEquals("", McpAriaSnapshotFencer.stripCursorPointerNoise(""));
        assertTrue(McpAriaSnapshotFencer.find(List.of(), "q", "button", null, 0).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> McpAriaSnapshotFencer.parseRef("g999999999999999999999:f0-e1"));
        assertEquals(new McpAriaSnapshotFencer.Box(1, 2, 3, 4),
                McpAriaSnapshotFencer.accumulateIframeBox(new McpAriaSnapshotFencer.Box(1, 2, 3, 4), null));

        String richHtml = """
                <html><body>
                  <input type="checkbox" id="c1" data-box="bad"/>
                  <input type="radio" title="Pick Radio" data-box="a,b,c,d"/>
                  <input type="submit" placeholder="Go"/>
                  <input type="search" aria-label="Search Box"/>
                  <input type="text" id="t1"/>
                  <textarea id="ta1"></textarea>
                  <select id="s1"></select>
                  <button>It's quoted</button>
                  <a href="relative/page">Rel</a>
                </body></html>
                """;
        McpAriaSnapshotFencer.FencedSnapshot rich = McpAriaSnapshotFencer.buildFromHtml(
                richHtml, "", 5L, 0, List.of(), true, 0, null);
        assertFalse(rich.spilled());
        assertFalse(McpAriaSnapshotFencer.find(rich.nodes(), "", "checkbox", "", 1).isEmpty());
        assertTrue(McpAriaSnapshotFencer.find(rich.nodes(), "nomatch", "", "g5:f0-e1", 5).isEmpty());
        McpAriaSnapshotFencer.FencedSnapshot spilledNoRoot =
                McpAriaSnapshotFencer.fenceRawYaml("- button \"X\"\n".repeat(100), 6L, 64, null);
        assertTrue(spilledNoRoot.spilled());
        assertNull(spilledNoRoot.spillPath());
        String inlineOk = McpAriaSnapshotFencer.fenceRawYamlInline("- button \"Hi\" [cursor=pointer]", 7L, 4096, temp);
        assertTrue(inlineOk.contains("# generation: 7"));
        assertFalse(inlineOk.contains("[cursor=pointer]"));
        String inlineFallback = McpAriaSnapshotFencer.fenceRawYamlInline(
                "- button \"X\"\n".repeat(100), 8L, 64, temp.resolve("does-not-exist-dir"));
        assertTrue(inlineFallback.contains("# generation: 8"));

        // McpBrowserSecurityGuard & McpHttpHostOriginFilter edge branches.
        assertEquals("", McpBrowserSecurityGuard.redactUrlParams(null));
        assertEquals("https://a.test/no-query", McpBrowserSecurityGuard.redactUrlParams("https://a.test/no-query"));
        assertEquals("https://a.test/?flag&token=[REDACTED]",
                McpBrowserSecurityGuard.redactUrlParams("https://a.test/?flag&token=secret"));
        assertFalse(McpBrowserSecurityGuard.isInterceptableNewTabUrl(null));
        assertFalse(McpBrowserSecurityGuard.isInterceptableNewTabUrl("://bad"));
        assertThrows(IllegalArgumentException.class, () -> McpBrowserSecurityGuard.validateNavigationUrl("://bad uri", false));
        assertFalse(McpBrowserSecurityGuard.isSecureLoopbackCookieHost(null));
        assertFalse(McpBrowserSecurityGuard.isSecureLoopbackCookieHost(""));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin(null, null, null));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin("127.0.0.1", "ftp://127.0.0.1", Set.of()));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin("127.0.0.1", "://bad", Set.of()));
        assertTrue(McpBrowserSecurityGuard.cdpVersionHeaders(null).containsKey("Accept"));
        assertTrue(McpHttpHostOriginFilter.parseAllowedHosts(null).isEmpty());
        assertTrue(McpHttpHostOriginFilter.parseAllowedHosts(" , ").isEmpty());
        assertEquals(Set.of("a.test", "b.test"), McpHttpHostOriginFilter.parseAllowedHosts("a.test, b.test"));

        // McpMobileSpatialAndQuiescence & McpMobileToolchainService edge branches.
        assertTrue(McpMobileSpatialAndQuiescence.parseAndroidBounds(null).isEmpty());
        assertTrue(McpMobileSpatialAndQuiescence.canonicalizeWindowRoots(null).isEmpty());
        assertEquals("", McpMobileSpatialAndQuiescence.boundWkWebViewHierarchy(null, 0));
        assertTrue(McpMobileSpatialAndQuiescence.preflightIosSimulatorArchitecture(null, "arm64", false).compatible());
        assertFalse(McpMobileSpatialAndQuiescence.preflightIosSimulatorArchitecture("x86_64", "riscv64", false).compatible());
        AtomicInteger counter = new AtomicInteger();
        McpMobileSpatialAndQuiescence.QuiescenceResult timedOut = McpMobileSpatialAndQuiescence.waitForWindowToSettle(
                () -> List.of(new McpMobileSpatialAndQuiescence.WindowRoot(
                        1, "com.app", "[0,0][100,100]", "<N v='" + counter.incrementAndGet() + "'/>")),
                () -> false, 10L, 2L, 1_500L);
        assertFalse(timedOut.settled());
        assertFalse(timedOut.splashLeashStuck());
        McpMobileToolchainService toolchain = new McpMobileToolchainService(
                McpProcessRunner.system(), Map.of(), temp, "Mac OS X", "aarch64");
        assertTrue(toolchain.preflightIosSimulatorArch("arm64", false).compatible());

        // McpSessionContext + ElementService edge branches.
        McpSessionContext ctx = McpSessionRegistry.session("w2-edge-ctx");
        try {
            assertEquals(1L, ctx.nextSnapshotGeneration());
            assertNotNull(ctx.modalQueue());
            ctx.modalQueue().enqueue(new McpBrowserSecurityGuard.PendingModal(
                    McpBrowserSecurityGuard.ModalKind.DIALOG, "m", () -> {
                    }));
            assertEquals(1, ctx.modalQueue().size());
            assertNull(ctx.resolvedUrlForRef(null));
            assertEquals("", ElementService.resolveExecutionSecretsIfPresent(null));
        } finally {
            McpSessionRegistry.closeSession("w2-edge-ctx");
        }
        assertEquals(0, ctx.modalQueue().size());
    }

    @Test
    void sh8627R1SecurityAndBoundaryRegressionSuite() throws Exception {
        // P0-1: env secret lookup requires SHAFT_SECRET_ prefix (never exposes raw PATH/HOME/etc.).
        assertThrows(IllegalStateException.class,
                () -> ElementService.resolveExecutionSecretsIfPresent("%PATH%"));
        assertTrue(McpActionCache.containsSecretPlaceholder("%secret:api_token%"));
        assertTrue(McpActionCache.containsSecretPlaceholder("%API_KEY%"));
        assertFalse(McpActionCache.containsSecretPlaceholder("hello%20world%2Fpath"));
        assertEquals("s3cr3t", McpActionCache.resolveSecretsForExecution(
                "%secret:db_pass%", k -> "db_pass".equals(k) ? "s3cr3t" : null));

        // P0-2: file:// blocked across openForIntent, navigateWithBasicAuth, PlaywrightService.navigate/newWindow.
        BrowserService browserService = new BrowserService();
        assertThrows(SecurityException.class,
                () -> browserService.openForIntent("file:///etc/passwd", "read", 1000, 5));
        assertThrows(SecurityException.class,
                () -> browserService.navigateWithBasicAuth("file:///etc/passwd", "u", "p", "https://ok.test"));
        assertThrows(SecurityException.class,
                () -> browserService.navigateWithBasicAuth("https://ok.test", "u", "p", "file:///etc/passwd"));
        PlaywrightService pwService = new PlaywrightService();
        assertThrows(SecurityException.class, () -> pwService.navigate("file:///etc/passwd"));
        assertThrows(SecurityException.class, () -> pwService.newWindow("file:///etc/passwd", "TAB"));

        // P0-3: Strict RFC 3986 Host/Origin parsing + multi-header rejection.
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin("127.0.0.1:80@evil.com", null, Set.of()));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin("[::1]evil.com", null, Set.of()));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin("localhost:abc", null, Set.of()));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin("localhost:99999", null, Set.of()));
        assertFalse(McpBrowserSecurityGuard.isSecureLoopbackCookieHost("evil.com/.localhost"));
        assertFalse(McpBrowserSecurityGuard.isSecureLoopbackCookieHost("evil.com@x.localhost"));
        assertFalse(McpBrowserSecurityGuard.isSecureLoopbackCookieHost(".localhost"));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin(
                "127.0.0.1:8081", "http://user@127.0.0.1:8081", Set.of()));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin(
                "127.0.0.1:8081", "http://127.0.0.1:8081/path", Set.of()));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin(
                "127.0.0.1:8081", "http://127.0.0.1:8081?q=1", Set.of()));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin(
                "127.0.0.1:8081", "http://127.0.0.1:8081#frag", Set.of()));

        McpHttpHostOriginFilter filter = new McpHttpHostOriginFilter("");
        MockHttpServletRequest dupHostReq = new MockHttpServletRequest("POST", "/mcp");
        dupHostReq.addHeader("Host", "127.0.0.1:8081");
        dupHostReq.addHeader("Host", "evil.test:8081");
        MockHttpServletResponse dupHostRes = new MockHttpServletResponse();
        AtomicInteger passed = new AtomicInteger();
        filter.doFilter(dupHostReq, dupHostRes, (req, res) -> passed.incrementAndGet());
        assertEquals(403, dupHostRes.getStatus());
        assertEquals(0, passed.get());

        MockHttpServletRequest dupOriginReq = new MockHttpServletRequest("POST", "/mcp");
        dupOriginReq.addHeader("Host", "127.0.0.1:8081");
        dupOriginReq.addHeader("Origin", "http://localhost:3000");
        dupOriginReq.addHeader("Origin", "https://evil.test");
        MockHttpServletResponse dupOriginRes = new MockHttpServletResponse();
        filter.doFilter(dupOriginReq, dupOriginRes, (req, res) -> passed.incrementAndGet());
        assertEquals(403, dupOriginRes.getStatus());
        assertEquals(0, passed.get());

        // P1-1: Fragment & userinfo redaction + redactUrlIfEnabled toggle.
        assertEquals(
                "https://[REDACTED]@app.example/cb?code=[REDACTED]#access_token=[REDACTED]&tab=home",
                McpBrowserSecurityGuard.redactUrlParams(
                        "https://alice:pw@app.example/cb?code=123#access_token=tok99&tab=home"));
        assertEquals(
                "https://app.example/#/cb?token=[REDACTED]&ok=1",
                McpBrowserSecurityGuard.redactUrlParams("https://app.example/#/cb?token=xyz&ok=1"));
        assertEquals(
                "https://app.example/?token=[REDACTED]",
                McpBrowserSecurityGuard.redactUrlIfEnabled("https://app.example/?token=xyz"));
        System.setProperty("shaft.mcp.redactUrlParams", "false");
        try {
            assertEquals("https://app.example/?token=xyz",
                    McpBrowserSecurityGuard.redactUrlIfEnabled("https://app.example/?token=xyz"));
        } finally {
            System.clearProperty("shaft.mcp.redactUrlParams");
        }

        // P1-2: McpActionCache cacheKey(), rawUrl secret guard, URL redaction, and symlink rejection.
        String k1 = McpActionCache.cacheKey("https://a.test/?utm_source=x&token=abc", "click", "Go", null);
        String k2 = McpActionCache.cacheKey("https://a.test/?token=def", "click", "go", "");
        assertEquals(k1, k2);
        McpActionCache cache = new McpActionCache(temp, "sec-suite", 1);
        assertEquals(McpActionCache.CacheStatus.DISABLED,
                cache.lookup("https://a.test/?k=%secret:tok%", "click", "Go", null, null).status());
        Path outside = Files.createTempDirectory("shaft-escape-test");
        Path symlinkRoot = temp.resolve("sym-act");
        Files.createDirectories(symlinkRoot);
        Files.createSymbolicLink(symlinkRoot.resolve(".shaft"), outside);
        McpActionCache escapedCache = new McpActionCache(symlinkRoot, "escape", 1);
        assertThrows(SecurityException.class, () -> escapedCache.recordVerified(
                "https://a.test/", "click", "Go", null, null, "[[\"hasTagName\",\"button\"]]", "h"));

        // P1-3: spillToWorkspace rejects symlink .shaft and dangling symlink target, plus generation < 1.
        Path spillSymRoot = temp.resolve("sym-spill");
        Files.createDirectories(spillSymRoot);
        Files.createSymbolicLink(spillSymRoot.resolve(".shaft"), outside);
        assertThrows(SecurityException.class,
                () -> McpAriaSnapshotFencer.fenceRawYaml("x".repeat(500), 1L, 64, spillSymRoot));
        Path danglingRoot = temp.resolve("dangling-spill");
        Path mcpOut = danglingRoot.resolve(".shaft/mcp-output");
        Files.createDirectories(mcpOut);
        Files.createSymbolicLink(mcpOut.resolve("page-g2.yml"), outside.resolve("nonexistent.yml"));
        assertThrows(SecurityException.class,
                () -> McpAriaSnapshotFencer.fenceRawYaml("x".repeat(500), 2L, 64, danglingRoot));
        assertThrows(IllegalArgumentException.class,
                () -> McpAriaSnapshotFencer.fenceRawYaml("x".repeat(500), 0L, 64, temp));

        // P1-4: portal=true on interactive descendants inside <dialog> & subtreePrefix prevents f1 matching f10.
        String portalHtml = "<html><body><dialog open><button id='ok'>OK</button></dialog></body></html>";
        McpAriaSnapshotFencer.FencedSnapshot portalSnap = McpAriaSnapshotFencer.buildFromHtml(
                portalHtml, "https://a.test/", 1L, 1, List.of(), false, 4096, temp);
        assertTrue(portalSnap.nodes().stream().anyMatch(n -> "OK".equals(n.name()) && n.portal()));
        List<McpAriaSnapshotFencer.IndexedNode> multiFrame = List.of(
                new McpAriaSnapshotFencer.IndexedNode("g3:f1-e1", 1, "button", "A", false, null, null, "", ""),
                new McpAriaSnapshotFencer.IndexedNode("g3:f10-e1", 10, "button", "B", false, null, null, "", ""));
        List<McpAriaSnapshotFencer.IndexedNode> onlyF1 = McpAriaSnapshotFencer.find(multiFrame, null, null, "g3:f1", 10);
        assertEquals(1, onlyF1.size());
        assertEquals("g3:f1-e1", onlyF1.getFirst().ref());

        // P1-5: Wedged SupervisedA11yWorker recovers immediately after timeout + ref click occlusion check.
        try (SupervisedA11yWorker recovering = new SupervisedA11yWorker(Duration.ofMillis(60))) {
            CountDownLatch forever = new CountDownLatch(1);
            assertThrows(IllegalStateException.class, () -> recovering.call(() -> {
                forever.await();
                return "never";
            }));
            SupervisedA11yWorker.GenerationResult<String> afterTimeout =
                    recovering.callWithGeneration(() -> "recovered");
            assertEquals(2, afterTimeout.generation());
            assertEquals("recovered", afterTimeout.value());
        }
        List<CoordinateMapperOcclusionPreflight.Window> refZOrder = List.of(
                new CoordinateMapperOcclusionPreflight.Window("toast", 0, 0, 100, 100),
                new CoordinateMapperOcclusionPreflight.Window("target-win", 0, 0, 800, 600));
        try (DesktopA11yRuntimeBridge refBridge = new DesktopA11yRuntimeBridge(
                new SupervisedA11yWorker(Duration.ofSeconds(1)), () -> refZOrder)) {
            DesktopMcpService refDesktop = new DesktopMcpService(
                    McpWorkspacePolicy.of(temp), McpProcessRunner.system(), null, null, List::of, refBridge);
            String refSid = "w2-ref-occluded";
            McpSessionContext refSession = McpSessionRegistry.session(refSid);
            refSession.setActiveDesktopWindow("target-win");
            refSession.replaceElementRefs(Map.of(
                    "@e1", new McpSessionContext.ElementRefEntry(
                            "@e1", "button", "OK", "bounds=10,10,40,40", "", "ACCESSIBILITY_ID", "OK")),
                    "h", "@e1");
            try {
                Map<String, Object> blockedRefClick = refDesktop.clickDesktop("@e1", null, null, refSid);
                assertEquals(false, blockedRefClick.get("clicked"));
                assertEquals(true, blockedRefClick.get("occluded"));
                assertEquals("toast", blockedRefClick.get("hitWindowId"));
            } finally {
                McpSessionRegistry.closeSession(refSid);
            }
        }

        // P1-6: Balanced depth-tracking WKWebView truncation produces well-formed XML even when nested.
        String nestedWebView = "<App><XCUIElementTypeWebView name=\"outer\">"
                + "<XCUIElementTypeWebView name=\"inner\">" + "<XCUIElementTypeOther/>".repeat(30)
                + "</XCUIElementTypeWebView></XCUIElementTypeWebView><XCUIElementTypeButton/></App>";
        String cleanBounded = McpMobileSpatialAndQuiescence.boundWkWebViewHierarchy(nestedWebView, 100);
        assertTrue(cleanBounded.contains("<XCUIElementTypeWebView name=\"outer\"><!-- WKWebView cross-origin subtree truncated"));
        assertTrue(cleanBounded.contains("</XCUIElementTypeWebView><XCUIElementTypeButton/></App>"));

        // P1-7: Splash leash blocks false quiet early-exit; P2-2 negative/overflow Android bounds.
        McpMobileSpatialAndQuiescence.QuiescenceResult splashNotQuiet = McpMobileSpatialAndQuiescence.waitForWindowToSettle(
                () -> List.of(new McpMobileSpatialAndQuiescence.WindowRoot(
                        1, "starting_reveal", "[0,0][100,100]", "<Splash/>")),
                () -> true, 40L, 5L, 5L);
        assertFalse(splashNotQuiet.settled());
        assertTrue(splashNotQuiet.splashLeashStuck());
        assertEquals(new McpMobileSpatialAndQuiescence.Rect(-20, -10, 120, 60),
                McpMobileSpatialAndQuiescence.parseAndroidBounds("[-20,-10][100,50]").orElseThrow());
        assertTrue(McpMobileSpatialAndQuiescence.parseAndroidBounds("[999999999999,0][1,1]").isEmpty());
    }

    @Test
    void sh8627R2SecurityAndXmlRegressionSuite() throws Exception {
        // P0-1: PlannerService blocks file://localhost/etc/passwd before crawl loop and rethrows SecurityException.
        PlannerService planner = new PlannerService(
                McpWorkspacePolicy.of(temp),
                url -> {
                    throw new SecurityException("blocked-in-inspector");
                },
                url -> {
                });
        assertThrows(SecurityException.class,
                () -> planner.crawl("file://localhost/etc/passwd", "read", 1, 1));
        assertThrows(SecurityException.class,
                () -> planner.crawl("https://app.example/start", "read", 1, 1));

        // P1-1: Unicode \u0130stanbul + quote-aware label="Next >" / label="foo/>" + lowercase tag + closing space.
        String trickyXml = "<App title=\"\u0130stanbul\">"
                + "<xcuielementtypewebview label=\"Next >\" alt=\"foo/>\">"
                + "<XCUIElementTypeOther/>".repeat(30)
                + "</xcuielementtypewebview ><XCUIElementTypeButton/></App>";
        String boundedTricky = McpMobileSpatialAndQuiescence.boundWkWebViewHierarchy(trickyXml, 80);
        assertTrue(boundedTricky.startsWith("<App title=\"\u0130stanbul\"><xcuielementtypewebview label=\"Next >\" alt=\"foo/>\"><!-- WKWebView"));
        assertTrue(boundedTricky.endsWith("</xcuielementtypewebview><XCUIElementTypeButton/></App>"));

        // P1-2: Percent-decoded query/fragment redaction + malformed % safe fallback + user:p@ss@host authority scan.
        assertEquals(
                "https://app.example/cb?%61ccess_token=[REDACTED]&%ZZ=1#t=1&%74oken=[REDACTED]",
                McpBrowserSecurityGuard.redactUrlParams(
                        "https://app.example/cb?%61ccess_token=secret1&%ZZ=1#t=1&%74oken=secret2"));
        assertEquals(
                "https://[REDACTED]@host.test/path",
                McpBrowserSecurityGuard.redactUrlParams("https://user:p@ss@host.test/path"));
        assertEquals(
                "https://[REDACTED]@host.test/path",
                McpBrowserSecurityGuard.redactUrlParams("https://user:a\nb@host.test/path"));

        // P1-3: McpActionCache.normalizeUrl parses raw URI first, stripping userinfo & analytics cleanly.
        assertEquals(
                "https://example.com/login",
                McpActionCache.normalizeUrl("https://demo@example.com/login?utm_source=google#sec"));
        assertEquals(
                "https://example.com/cb?token=[REDACTED]",
                McpActionCache.normalizeUrl("https://demo:pw@example.com/cb?utm_medium=ad&token=abc"));

        // P2-1: Reject leading-zero port (080) and leading-zero IPv4 loopback octet (127.0.0.01).
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin("localhost:080", null, Set.of()));
        assertFalse(McpBrowserSecurityGuard.isSecureLoopbackCookieHost("127.0.0.01"));
        assertFalse(McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin("127.0.0.01:8081", null, Set.of()));

        // P2-2: 64-bit width/height overflow guard + inverted bounds clamping.
        assertTrue(McpMobileSpatialAndQuiescence.parseAndroidBounds("[-2000000000,0][2000000000,10]").isEmpty());
        assertEquals(new McpMobileSpatialAndQuiescence.Rect(50, 50, 0, 0),
                McpMobileSpatialAndQuiescence.parseAndroidBounds("[50,50][10,10]").orElseThrow());

        // P2-3: generation < 1 rejected at entry of buildFromHtml and fenceRawYaml even without spill.
        assertThrows(IllegalArgumentException.class,
                () -> McpAriaSnapshotFencer.buildFromHtml("<button>A</button>", "https://a.test/", 0L, 0, List.of(), false, 4096, null));
        assertThrows(IllegalArgumentException.class,
                () -> McpAriaSnapshotFencer.fenceRawYaml("- button \"A\"", 0L, 4096, null));
    }
}
