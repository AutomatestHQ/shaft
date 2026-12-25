package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Browser security, compound modal-queue clearing, URL redaction, CDP auth forwarding,
 * secure loopback cookie matching, and DNS-rebinding Host/Origin guards (#8514 / #8559).
 */
public final class McpBrowserSecurityGuard {
    /** Default MutationObserver settle duration (Stagehand {@code waitForSettledDom}). */
    public static final int DEFAULT_SETTLED_DOM_MS = 400;

    private static final Set<String> REDACTED_URL_PARAMS = Set.of(
            "access_token", "id_token", "refresh_token", "code", "token", "state",
            "api_key", "apikey", "secret", "client_secret", "password", "passwd");
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "localhost", "::1", "[::1]");
    private static final Pattern IPV4_LOOPBACK = Pattern.compile("^127(?:\\.\\d{1,3}){3}$");

    private McpBrowserSecurityGuard() {
        throw new IllegalStateException("Utility class");
    }

    /** Kind of blocking browser modal queued ahead of an action. */
    public enum ModalKind {
        DIALOG,
        FILE_CHOOSER
    }

    /** One queued modal event (alert/confirm/prompt or file chooser). */
    public record PendingModal(ModalKind kind, String message, Runnable clearAction) {
        /** Validates required fields. */
        public PendingModal {
            Objects.requireNonNull(kind, "kind");
            message = message == null ? "" : message;
            Objects.requireNonNull(clearAction, "clearAction");
        }
    }

    /** Result of draining stacked compound modals (e.g. {@code alert -> filechooser}). */
    public record ModalDrainResult(int clearedCount, int remainingCount, List<String> clearedKinds) {
        /** Defensive immutable copy. */
        public ModalDrainResult {
            clearedKinds = clearedKinds == null ? List.of() : List.copyOf(clearedKinds);
        }
    }

    /**
     * Non-blocking compound modal queue supporting stacked {@code dialog} and {@code filechooser}
     * events cleared sequentially without deadlocking the browser action loop.
     */
    public static final class ModalQueue {
        private final Deque<PendingModal> queue = new ArrayDeque<>();

        /** Enqueues a pre-attached modal event. */
        public synchronized void enqueue(PendingModal modal) {
            queue.addLast(Objects.requireNonNull(modal, "modal"));
        }

        /** Returns the number of queued modals. */
        public synchronized int size() {
            return queue.size();
        }

        /** Drains up to {@code maxModals} stacked modals in FIFO order. */
        public ModalDrainResult drainAll(int maxModals) {
            int limit = maxModals <= 0 ? 16 : maxModals;
            List<String> cleared = new ArrayList<>();
            while (cleared.size() < limit) {
                PendingModal next;
                synchronized (this) {
                    next = queue.pollFirst();
                }
                if (next == null) {
                    break;
                }
                next.clearAction().run();
                cleared.add(next.kind().name());
            }
            return new ModalDrainResult(cleared.size(), size(), cleared);
        }
    }

    /**
     * Validates a navigation URL, rejecting {@code file://} by default unless explicitly opted in
     * (Playwright MCP #1651) and permitting only {@code http}, {@code https}, or {@code about:blank}.
     */
    public static void validateNavigationUrl(@Nullable String rawUrl, boolean allowFileScheme) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("Navigation URL must not be blank.");
        }
        String trimmed = rawUrl.trim();
        if ("about:blank".equalsIgnoreCase(trimmed)) {
            return;
        }
        URI uri = parseNavigationUri(trimmed);
        validateNavigationScheme(uri.getScheme(), allowFileScheme);
    }

    private static URI parseNavigationUri(String trimmed) {
        try {
            return URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Malformed navigation URL: " + redactUrlParams(trimmed), ex);
        }
    }

    private static void validateNavigationScheme(@Nullable String rawScheme, boolean allowFileScheme) {
        String scheme = rawScheme == null ? "" : rawScheme.toLowerCase(Locale.ROOT);
        if ("file".equals(scheme)) {
            if (!allowFileScheme) {
                throw new SecurityException("file:// navigation is rejected by default (enable shaft.mcp.allowFileUrls=true to opt in).");
            }
            return;
        }
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new SecurityException("Unsupported navigation URL scheme: " + scheme);
        }
    }

    /**
     * Guards new-tab interception so only {@code http://} or {@code https://} URLs are intercepted
     * (Stagehand #527).
     */
    public static boolean isInterceptableNewTabUrl(@Nullable String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            return "http".equals(scheme) || "https".equals(scheme);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * Redacts sensitive OAuth/session query parameters ({@code access_token}, {@code code},
     * {@code token}, {@code state}, etc.) before returning URLs in MCP responses.
     */
    public static String redactUrlParams(@Nullable String rawUrl) {
        if (rawUrl == null || rawUrl.isEmpty()) {
            return "";
        }
        int qIndex = rawUrl.indexOf('?');
        if (qIndex < 0) {
            return rawUrl;
        }
        int hashIndex = rawUrl.indexOf('#', qIndex);
        String base = rawUrl.substring(0, qIndex);
        String query = hashIndex >= 0 ? rawUrl.substring(qIndex + 1, hashIndex) : rawUrl.substring(qIndex + 1);
        String fragment = hashIndex >= 0 ? rawUrl.substring(hashIndex) : "";
        String[] parts = query.split("&", -1);
        StringBuilder out = new StringBuilder(base).append('?');
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                out.append('&');
            }
            out.append(redactPair(parts[i]));
        }
        return out.append(fragment).toString();
    }

    /**
     * Returns {@code true} for secure loopback cookie hosts ({@code localhost}, {@code *.localhost},
     * {@code 127.0.0.0/8}, {@code ::1}) per RFC 6761 / Stagehand #3469.
     */
    public static boolean isSecureLoopbackCookieHost(@Nullable String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String normalized = stripPort(host.trim().toLowerCase(Locale.ROOT));
        if (LOOPBACK_HOSTS.contains(normalized) || normalized.endsWith(".localhost")) {
            return true;
        }
        return isValidIpv4Loopback(normalized);
    }

    /**
     * Builds CDP {@code /json/version} discovery request headers, forwarding auth headers cleanly
     * (Stagehand #3525).
     */
    public static Map<String, String> cdpVersionHeaders(@Nullable Map<String, String> authHeaders) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        if (authHeaders != null) {
            for (Map.Entry<String, String> entry : authHeaders.entrySet()) {
                String key = entry.getKey();
                String val = entry.getValue();
                if (key != null && !key.isBlank() && val != null && !val.isBlank()) {
                    headers.put(key.trim(), val.trim());
                }
            }
        }
        return Map.copyOf(headers);
    }

    /**
     * Validates HTTP {@code Host} and optional {@code Origin} headers against DNS-rebinding
     * (CVE-2025-9611), requiring loopback or an explicitly allowlisted host.
     */
    public static boolean isAllowedHttpHostAndOrigin(
            @Nullable String hostHeader,
            @Nullable String originHeader,
            @Nullable Set<String> extraAllowedHosts) {
        if (hostHeader == null || hostHeader.isBlank()) {
            return false;
        }
        String host = stripPort(hostHeader.trim().toLowerCase(Locale.ROOT));
        if (!isHostPermitted(host, extraAllowedHosts)) {
            return false;
        }
        return isOriginPermitted(originHeader, extraAllowedHosts);
    }

    private static boolean isOriginPermitted(
            @Nullable String originHeader, @Nullable Set<String> extraAllowedHosts) {
        if (originHeader == null || originHeader.isBlank()) {
            return true;
        }
        try {
            URI origin = URI.create(originHeader.trim());
            String originScheme = origin.getScheme() == null ? "" : origin.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(originScheme) && !"https".equals(originScheme)) {
                return false;
            }
            String originHost = origin.getHost() == null ? "" : origin.getHost().toLowerCase(Locale.ROOT);
            return isHostPermitted(originHost, extraAllowedHosts);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * Returns a MutationObserver JavaScript snippet that resolves once the DOM settles for
     * {@code quietMs} (default 400 ms) or hits {@code maxWaitMs}.
     */
    public static String waitForSettledDomScript(int quietMs, int maxWaitMs) {
        int quiet = quietMs <= 0 ? DEFAULT_SETTLED_DOM_MS : quietMs;
        int cap = Math.max(quiet, maxWaitMs <= 0 ? 5_000 : maxWaitMs);
        return "() => new Promise(resolve => {"
                + "let done = false; let timer = null;"
                + "const finish = (settled) => { if (done) return; done = true; obs.disconnect(); clearTimeout(maxT); clearTimeout(timer); resolve(settled); };"
                + "const bump = () => { clearTimeout(timer); timer = setTimeout(() => finish(true), " + quiet + "); };"
                + "const obs = new MutationObserver(bump);"
                + "obs.observe(document.documentElement || document.body, {subtree:true, childList:true, attributes:true});"
                + "const maxT = setTimeout(() => finish(false), " + cap + ");"
                + "bump();})";
    }

    /**
     * Returns a wheel-scroll fallback JS snippet for role-less scrollable {@code <div>} containers
     * (Stagehand #276).
     */
    public static String rolelessScrollableDivWheelScript(int deltaY) {
        return "(el) => {"
                + "let node = el; while (node && node !== document.body) {"
                + "const st = getComputedStyle(node);"
                + "if ((st.overflowY === 'auto' || st.overflowY === 'scroll') && node.scrollHeight > node.clientHeight) {"
                + "const before = node.scrollTop; node.scrollTop += " + deltaY + ";"
                + "return {scrolled: node.scrollTop !== before, scrollTop: node.scrollTop}; }"
                + "node = node.parentElement; }"
                + "const before = window.scrollY; window.scrollBy(0, " + deltaY + ");"
                + "return {scrolled: window.scrollY !== before, scrollTop: window.scrollY};}";
    }

    private static String redactPair(String pair) {
        int eq = pair.indexOf('=');
        if (eq <= 0) {
            return pair;
        }
        String key = pair.substring(0, eq).trim().toLowerCase(Locale.ROOT);
        return REDACTED_URL_PARAMS.contains(key) ? pair.substring(0, eq) + "=[REDACTED]" : pair;
    }

    private static boolean isHostPermitted(String host, @Nullable Set<String> extraAllowedHosts) {
        if (isSecureLoopbackCookieHost(host)) {
            return true;
        }
        if (extraAllowedHosts == null || extraAllowedHosts.isEmpty()) {
            return false;
        }
        for (String allowed : extraAllowedHosts) {
            if (allowed != null && host.equals(stripPort(allowed.trim().toLowerCase(Locale.ROOT)))) {
                return true;
            }
        }
        return false;
    }

    private static String stripPort(String host) {
        if (host.startsWith("[")) {
            int close = host.indexOf(']');
            return close > 0 ? host.substring(0, close + 1) : host;
        }
        int colon = host.indexOf(':');
        return colon > 0 ? host.substring(0, colon) : host;
    }

    private static boolean isValidIpv4Loopback(String host) {
        if (!IPV4_LOOPBACK.matcher(host).matches()) {
            return false;
        }
        for (String octet : host.split("\\.", -1)) {
            int val = Integer.parseInt(octet);
            if (val < 0 || val > 255) {
                return false;
            }
        }
        return true;
    }
}
