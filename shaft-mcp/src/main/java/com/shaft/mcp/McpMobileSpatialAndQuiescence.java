package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Spatial/relational mobile selectors ({@code below}, {@code above}, {@code leftOf}, {@code rightOf},
 * {@code containsChild}, {@code childOf}), sub-500ms canonical-root quiescence settling with early
 * exit and splash-leash detection, ephemeral forwarding port allocation, Xcode simulator CPU arch
 * preflight, and bounded iOS {@code WKWebView} cross-origin iframe serialization (#8514 / #8559).
 */
public final class McpMobileSpatialAndQuiescence {
    /** Default sub-500ms settle budget (eliminating Maestro's 2.5s double waitForIdle tax). */
    public static final long DEFAULT_SETTLE_BUDGET_MS = 400L;
    /** Splash-animation leash warning threshold (Maestro #3756). */
    public static final long DEFAULT_SPLASH_LEASH_MS = 1_500L;
    /** Default cap on iOS WKWebView nested cross-origin iframe nodes (Maestro #2293). */
    public static final int DEFAULT_MAX_WKWEBVIEW_NODES = 64;

    private static final Pattern ANDROID_BOUNDS = Pattern.compile("\\[(-?\\d+),(-?\\d+)]\\[(-?\\d+),(-?\\d+)]");
    private static final String WKWEBVIEW_TAG = "XCUIElementTypeWebView";

    private McpMobileSpatialAndQuiescence() {
        throw new IllegalStateException("Utility class");
    }

    /** Normalized rectangle bounds of a mobile accessibility node. */
    public record Rect(int x, int y, int width, int height) {
        /** Right edge coordinate. */
        public int right() {
            return x + width;
        }

        /** Bottom edge coordinate. */
        public int bottom() {
            return y + height;
        }

        /** Horizontal center. */
        public double centerX() {
            return x + width / 2.0;
        }

        /** Vertical center. */
        public double centerY() {
            return y + height / 2.0;
        }

        /** Returns {@code true} when {@code other} is fully contained inside this rectangle. */
        public boolean contains(Rect other) {
            return other.x >= x && other.y >= y && other.right() <= right() && other.bottom() <= bottom();
        }
    }

    /** One parsed mobile accessibility node with optional parent linkage and normalized bounds. */
    public record MobileNode(
            String id,
            String label,
            Rect bounds,
            @Nullable String parentId) {
        /** Validates required fields. */
        public MobileNode {
            Objects.requireNonNull(id, "id");
            label = label == null ? "" : label;
            Objects.requireNonNull(bounds, "bounds");
        }
    }

    /** One OS window root captured before canonical ordering and hashing (Maestro #3756). */
    public record WindowRoot(int windowLayer, String packageName, String bounds, String hierarchyXml) {
        /** Normalizes nullable fields. */
        public WindowRoot {
            packageName = packageName == null ? "" : packageName;
            bounds = bounds == null ? "" : bounds;
            hierarchyXml = hierarchyXml == null ? "" : hierarchyXml;
        }
    }

    /** Outcome of the single-pass mobile quiescence settle loop. */
    public record QuiescenceResult(
            boolean settled,
            boolean earlyExit,
            boolean splashLeashStuck,
            int polls,
            long elapsedMs,
            String canonicalHash,
            String diagnostic) {
    }

    /** Result of Xcode simulator CPU architecture preflight (Maestro #2932). */
    public record IosArchPreflightResult(
            boolean compatible,
            String hostArch,
            String simulatorArch,
            String diagnostic) {
    }

    /** Parses Android {@code [x1,y1][x2,y2]} bounds (including negative off-screen coords) into a {@link Rect}. */
    public static Optional<Rect> parseAndroidBounds(@Nullable String rawBounds) {
        if (rawBounds == null || rawBounds.isBlank()) {
            return Optional.empty();
        }
        Matcher m = ANDROID_BOUNDS.matcher(rawBounds.trim());
        if (!m.matches()) {
            return Optional.empty();
        }
        try {
            int x1 = Integer.parseInt(m.group(1));
            int y1 = Integer.parseInt(m.group(2));
            int x2 = Integer.parseInt(m.group(3));
            int y2 = Integer.parseInt(m.group(4));
            long width = (long) x2 - (long) x1;
            long height = (long) y2 - (long) y1;
            if (width > Integer.MAX_VALUE || height > Integer.MAX_VALUE) {
                return Optional.empty();
            }
            return Optional.of(new Rect(x1, y1, (int) Math.max(0L, width), (int) Math.max(0L, height)));
        } catch (NumberFormatException overflow) {
            return Optional.empty();
        }
    }

    /** Finds the nearest node strictly below {@code anchor}. */
    public static Optional<MobileNode> below(MobileNode anchor, List<MobileNode> candidates) {
        return nearest(anchor, candidates, c -> c.bounds().y() >= anchor.bounds().bottom());
    }

    /** Finds the nearest node strictly above {@code anchor}. */
    public static Optional<MobileNode> above(MobileNode anchor, List<MobileNode> candidates) {
        return nearest(anchor, candidates, c -> c.bounds().bottom() <= anchor.bounds().y());
    }

    /** Finds the nearest node strictly left of {@code anchor}. */
    public static Optional<MobileNode> leftOf(MobileNode anchor, List<MobileNode> candidates) {
        return nearest(anchor, candidates, c -> c.bounds().right() <= anchor.bounds().x());
    }

    /** Finds the nearest node strictly right of {@code anchor}. */
    public static Optional<MobileNode> rightOf(MobileNode anchor, List<MobileNode> candidates) {
        return nearest(anchor, candidates, c -> c.bounds().x() >= anchor.bounds().right());
    }

    /** Returns containers that hold {@code child} either by parent link or geometric containment. */
    public static List<MobileNode> containsChild(MobileNode child, List<MobileNode> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        List<MobileNode> matches = new ArrayList<>();
        for (MobileNode candidate : candidates) {
            if (candidate.id().equals(child.id())) {
                continue;
            }
            boolean linked = candidate.id().equals(child.parentId());
            if (linked || candidate.bounds().contains(child.bounds())) {
                matches.add(candidate);
            }
        }
        return List.copyOf(matches);
    }

    /** Returns direct or geometrically enclosed child nodes of {@code parent}. */
    public static List<MobileNode> childOf(MobileNode parent, List<MobileNode> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        List<MobileNode> matches = new ArrayList<>();
        for (MobileNode candidate : candidates) {
            if (candidate.id().equals(parent.id())) {
                continue;
            }
            boolean linked = parent.id().equals(candidate.parentId());
            if (linked || parent.bounds().contains(candidate.bounds())) {
                matches.add(candidate);
            }
        }
        return List.copyOf(matches);
    }

    /**
     * Sorts window roots canonically by {@code (windowLayer, packageName, bounds)} before hashing
     * so unstable {@code getWindowRoots()} order never causes false layout churn (Maestro #3756).
     */
    public static List<WindowRoot> canonicalizeWindowRoots(@Nullable List<WindowRoot> roots) {
        if (roots == null || roots.isEmpty()) {
            return List.of();
        }
        return roots.stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingInt(WindowRoot::windowLayer)
                        .thenComparing(WindowRoot::packageName)
                        .thenComparing(WindowRoot::bounds)
                        .thenComparing(WindowRoot::hierarchyXml))
                .toList();
    }

    /** Computes a deterministic SHA-256 hash over canonically ordered window roots. */
    public static String canonicalWindowRootsHash(@Nullable List<WindowRoot> roots) {
        List<WindowRoot> sorted = canonicalizeWindowRoots(roots);
        StringBuilder sb = new StringBuilder();
        for (WindowRoot root : sorted) {
            sb.append(root.windowLayer()).append('|')
                    .append(root.packageName()).append('|')
                    .append(root.bounds()).append('|')
                    .append(root.hierarchyXml()).append('\n');
        }
        return sha256(sb.toString());
    }

    /**
     * Runs a single configurable quiescence settle loop that breaks immediately when
     * {@code windowQuietProbe} reports quiet (Maestro #3860) or two consecutive canonical root
     * hashes match, and emits an explicit diagnostic when an OS splash animation leash
     * ({@code starting_reveal}) stays stuck past {@code splashLeashThresholdMs} (Maestro #3756).
     */
    public static QuiescenceResult waitForWindowToSettle(
            Supplier<List<WindowRoot>> rootsSupplier,
            BooleanSupplier windowQuietProbe,
            long budgetMs,
            long pollIntervalMs,
            long splashLeashThresholdMs) {
        long startNs = System.nanoTime();
        long maxBudget = Math.max(1L, budgetMs);
        long leashLimit = splashLeashThresholdMs <= 0 ? DEFAULT_SPLASH_LEASH_MS : splashLeashThresholdMs;
        String previousHash = null;
        int polls = 0;
        while (true) {
            List<WindowRoot> roots = rootsSupplier.get();
            String currentHash = canonicalWindowRootsHash(roots);
            polls++;
            long elapsedMs = elapsedMs(startNs);
            boolean stuckLeash = hasStuckSplashLeash(roots);
            QuiescenceResult terminal = checkTerminalState(
                    stuckLeash, windowQuietProbe, previousHash, currentHash, polls, elapsedMs, maxBudget, leashLimit);
            if (terminal != null) {
                return terminal;
            }
            previousHash = currentHash;
            long sleepMs = pollIntervalMs <= 0L ? 0L : Math.min(pollIntervalMs, maxBudget - elapsedMs);
            if (!sleepQuietly(sleepMs)) {
                return new QuiescenceResult(false, false, false, polls, elapsedMs(startNs), currentHash,
                        "Mobile settle loop interrupted.");
            }
        }
    }

    private static @Nullable QuiescenceResult checkTerminalState(
            boolean stuckLeash,
            BooleanSupplier windowQuietProbe,
            @Nullable String previousHash,
            String currentHash,
            int polls,
            long elapsedMs,
            long maxBudget,
            long leashLimit) {
        if (stuckLeash && elapsedMs >= leashLimit) {
            return new QuiescenceResult(false, true, true, polls, elapsedMs, currentHash,
                    "Detected stuck OS splash animation leash (starting_reveal) after " + elapsedMs + " ms.");
        }
        if (!stuckLeash && windowQuietProbe.getAsBoolean()) {
            return new QuiescenceResult(true, true, false, polls, elapsedMs, currentHash, "");
        }
        if (!stuckLeash && hashesEqual(previousHash, currentHash)) {
            return new QuiescenceResult(true, false, false, polls, elapsedMs, currentHash, "");
        }
        if (elapsedMs >= maxBudget) {
            return new QuiescenceResult(false, false, stuckLeash, polls, elapsedMs, currentHash,
                    "Mobile UI did not settle within " + maxBudget + " ms.");
        }
        return null;
    }

    private static boolean hashesEqual(@Nullable String previousHash, String currentHash) {
        return previousHash != null && MessageDigest.isEqual(
                currentHash.getBytes(StandardCharsets.UTF_8),
                previousHash.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Allocates an ephemeral loopback forwarding port via {@code ServerSocketChannel.open()} bound
     * to port {@code 0} instead of hardcoding singleton port {@code 7001} (Maestro #3191).
     */
    public static int allocateEphemeralPort() {
        try (ServerSocketChannel channel = ServerSocketChannel.open()) {
            channel.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 1);
            return ((InetSocketAddress) channel.getLocalAddress()).getPort();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to allocate ephemeral local forwarding port.", ex);
        }
    }

    /**
     * Preflights Xcode iOS simulator CPU architecture against the host CPU (Maestro #2932).
     */
    public static IosArchPreflightResult preflightIosSimulatorArchitecture(
            @Nullable String hostArch,
            @Nullable String simulatorArch,
            boolean rosettaAvailable) {
        String normHost = normalizeArch(hostArch);
        String normSim = normalizeArch(simulatorArch);
        if (normHost.isEmpty() || normSim.isEmpty() || normHost.equals(normSim)) {
            return new IosArchPreflightResult(true, normHost, normSim, "");
        }
        if ("arm64".equals(normHost) && "x86_64".equals(normSim) && rosettaAvailable) {
            return new IosArchPreflightResult(true, normHost, normSim,
                    "Running x86_64 iOS Simulator under Rosetta 2 on arm64 host; prefer arm64 runtime for stability.");
        }
        return new IosArchPreflightResult(false, normHost, normSim,
                "Xcode simulator architecture mismatch: host=" + normHost + " simulator=" + normSim
                        + " (install matching simulator runtime or enable Rosetta 2).");
    }

    /**
     * Bounds iOS {@code XCUIElementTypeWebView} / cross-origin iframe hierarchy dumps using an
     * ASCII case-insensitive, quote-aware, depth-tracking balanced tag scanner so Unicode case
     * expansion (e.g. {@code \u0130}) and attribute {@code >}/{@code />} characters never corrupt
     * XML structure (Maestro #2293).
     */
    public static String boundWkWebViewHierarchy(@Nullable String xmlSource, int maxWebViewChars) {
        if (xmlSource == null || xmlSource.isEmpty()) {
            return "";
        }
        int cap = maxWebViewChars <= 0 ? DEFAULT_MAX_WKWEBVIEW_NODES * 128 : maxWebViewChars;
        StringBuilder out = new StringBuilder(xmlSource.length());
        int cursor = 0;
        while (cursor < xmlSource.length()) {
            int openStart = findNextWebViewOpen(xmlSource, cursor);
            if (openStart < 0) {
                out.append(xmlSource, cursor, xmlSource.length());
                break;
            }
            out.append(xmlSource, cursor, openStart);
            int openEnd = findTagCloseQuoteAware(xmlSource, openStart + 1);
            if (openEnd < 0) {
                out.append(xmlSource, openStart, xmlSource.length());
                break;
            }
            if (isSelfClosingTag(xmlSource, openStart, openEnd)) {
                out.append(xmlSource, openStart, openEnd + 1);
                cursor = openEnd + 1;
                continue;
            }
            int closeEnd = findMatchingWebViewCloseEnd(xmlSource, openEnd + 1);
            if (closeEnd < 0) {
                out.append(xmlSource, openStart, xmlSource.length());
                break;
            }
            appendBoundedWebViewBlock(out, xmlSource, openStart, openEnd, closeEnd, cap);
            cursor = closeEnd;
        }
        return out.toString();
    }

    private static int findNextWebViewOpen(String xml, int from) {
        int tagLen = WKWEBVIEW_TAG.length();
        int idx = from;
        while (idx < xml.length()) {
            int lt = xml.indexOf('<', idx);
            if (lt < 0 || lt + 1 + tagLen >= xml.length()) {
                return -1;
            }
            if (asciiMatchesIgnoreCase(xml, lt + 1, WKWEBVIEW_TAG)) {
                char next = xml.charAt(lt + 1 + tagLen);
                if (next == '>' || next == '/' || Character.isWhitespace(next)) {
                    return lt;
                }
            }
            idx = lt + 1;
        }
        return -1;
    }

    private static int findNextWebViewClose(String xml, int from) {
        int tagLen = WKWEBVIEW_TAG.length();
        int idx = from;
        while (idx < xml.length()) {
            int lt = xml.indexOf("</", idx);
            if (lt < 0 || lt + 2 + tagLen >= xml.length()) {
                return -1;
            }
            if (asciiMatchesIgnoreCase(xml, lt + 2, WKWEBVIEW_TAG)) {
                int end = skipAsciiWhitespace(xml, lt + 2 + tagLen);
                if (end < xml.length() && xml.charAt(end) == '>') {
                    return lt;
                }
            }
            idx = lt + 2;
        }
        return -1;
    }

    private static int findMatchingWebViewCloseEnd(String xml, int start) {
        int depth = 1;
        int pos = start;
        while (pos < xml.length()) {
            int nextOpen = findNextWebViewOpen(xml, pos);
            int nextClose = findNextWebViewClose(xml, pos);
            if (nextClose < 0) {
                return -1;
            }
            if (nextOpen >= 0 && nextOpen < nextClose) {
                int openEnd = findTagCloseQuoteAware(xml, nextOpen + 1);
                if (openEnd < 0) {
                    return -1;
                }
                if (!isSelfClosingTag(xml, nextOpen, openEnd)) {
                    depth++;
                }
                pos = openEnd + 1;
            } else {
                int closeEnd = xml.indexOf('>', nextClose + 2 + WKWEBVIEW_TAG.length());
                if (closeEnd < 0) {
                    return -1;
                }
                depth--;
                pos = closeEnd + 1;
                if (depth == 0) {
                    return pos;
                }
            }
        }
        return -1;
    }

    private static int findTagCloseQuoteAware(String xml, int start) {
        char quote = 0;
        for (int i = start; i < xml.length(); i++) {
            char c = xml.charAt(i);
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

    private static boolean isSelfClosingTag(String xml, int openStart, int openEnd) {
        int prev = openEnd - 1;
        while (prev > openStart && Character.isWhitespace(xml.charAt(prev))) {
            prev--;
        }
        return prev > openStart && xml.charAt(prev) == '/';
    }

    private static boolean asciiMatchesIgnoreCase(String text, int offset, String asciiTarget) {
        int len = asciiTarget.length();
        if (offset < 0 || offset + len > text.length()) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            char a = text.charAt(offset + i);
            char b = asciiTarget.charAt(i);
            if (a != b && toAsciiLower(a) != toAsciiLower(b)) {
                return false;
            }
        }
        return true;
    }

    private static char toAsciiLower(char c) {
        return (c >= 'A' && c <= 'Z') ? (char) (c + 32) : c;
    }

    private static int skipAsciiWhitespace(String text, int index) {
        int i = index;
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static void appendBoundedWebViewBlock(
            StringBuilder out, String xmlSource, int openStart, int openEnd, int closeEnd, int cap) {
        int totalLen = closeEnd - openStart;
        if (totalLen <= cap) {
            out.append(xmlSource, openStart, closeEnd);
            return;
        }
        String openTag = xmlSource.substring(openStart, openEnd + 1);
        String exactTagName = xmlSource.substring(openStart + 1, openStart + 1 + WKWEBVIEW_TAG.length());
        out.append(openTag)
                .append("<!-- WKWebView cross-origin subtree truncated (")
                .append(totalLen)
                .append(" chars) --></")
                .append(exactTagName)
                .append('>');
    }

    private static Optional<MobileNode> nearest(
            MobileNode anchor,
            List<MobileNode> candidates,
            java.util.function.Predicate<MobileNode> predicate) {
        if (candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }
        return candidates.stream()
                .filter(c -> c != null && !c.id().equals(anchor.id()) && predicate.test(c))
                .min(Comparator.comparingDouble(c -> distance(anchor.bounds(), c.bounds())));
    }

    private static double distance(Rect a, Rect b) {
        return Math.hypot(a.centerX() - b.centerX(), a.centerY() - b.centerY());
    }

    private static boolean hasStuckSplashLeash(@Nullable List<WindowRoot> roots) {
        if (roots == null) {
            return false;
        }
        for (WindowRoot root : roots) {
            if (root != null && (root.packageName().toLowerCase(Locale.ROOT).contains("starting_reveal")
                    || root.hierarchyXml().toLowerCase(Locale.ROOT).contains("starting_reveal"))) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeArch(@Nullable String arch) {
        if (arch == null || arch.isBlank()) {
            return "";
        }
        String lower = arch.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("aarch64") || lower.contains("arm64")) {
            return "arm64";
        }
        if (lower.contains("x86_64") || lower.contains("amd64") || lower.contains("x64")) {
            return "x86_64";
        }
        return lower;
    }

    private static long elapsedMs(long startNs) {
        return Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
    }

    private static boolean sleepQuietly(long millis) {
        if (millis <= 0) {
            return true;
        }
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static String sha256(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
