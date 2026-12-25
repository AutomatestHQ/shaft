package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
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
    private static final Pattern IPV4_LOOPBACK = Pattern.compile("^127(?:\\.\\d{1,3}){3}$");
    private static final Pattern PORT_DIGITS = Pattern.compile("^[1-9]\\d{0,4}$");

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

        /** Clears all queued modals without executing their callbacks (used on session close). */
        public synchronized void clear() {
            queue.clear();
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
        validateConfiguredDomainAllowlist(trimmed, uri.getScheme());
    }

    private static void validateConfiguredDomainAllowlist(String trimmedUrl, @Nullable String rawScheme) {
        if (!"http".equalsIgnoreCase(rawScheme) && !"https".equalsIgnoreCase(rawScheme)) {
            return;
        }
        List<String> patterns = configuredAllowedDomains();
        if (patterns.isEmpty()) {
            return;
        }
        McpBrowserUrlPolicy.validateAllowlist(patterns);
        if (!McpBrowserUrlPolicy.isAllowed(trimmedUrl, Set.copyOf(patterns))) {
            throw new SecurityException("Navigation URL blocked by allowedDomains / anti-bounce policy: "
                    + redactUrlParams(trimmedUrl));
        }
    }

    private static List<String> configuredAllowedDomains() {
        String csv = System.getProperty("shaft.mcp.allowedDomains");
        if (csv == null || csv.isBlank()) {
            csv = System.getenv("SHAFT_MCP_ALLOWED_DOMAINS");
        }
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        List<String> patterns = new ArrayList<>();
        for (String token : csv.split(",", -1)) {
            if (!token.isBlank()) {
                patterns.add(token.trim());
            }
        }
        return patterns;
    }

    /** Convenience helper enforcing default {@code shaft.mcp.allowFileUrls} system property. */
    public static void validateNavigationUrl(@Nullable String rawUrl) {
        validateNavigationUrl(rawUrl, Boolean.getBoolean("shaft.mcp.allowFileUrls"));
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
     * Redacts sensitive OAuth/session parameters in both {@code ?query} and {@code #fragment} and
     * masks embedded {@code userinfo@} credentials unless {@code -Dshaft.mcp.redactUrlParams=false}.
     */
    public static String redactUrlIfEnabled(@Nullable String rawUrl) {
        if ("false".equalsIgnoreCase(System.getProperty("shaft.mcp.redactUrlParams"))) {
            return rawUrl == null ? "" : rawUrl;
        }
        return redactUrlParams(rawUrl);
    }

    /**
     * Redacts sensitive OAuth/session parameters ({@code access_token}, {@code code}, {@code token},
     * {@code state}, etc.) in both query and fragment sections and masks embedded {@code userinfo@}.
     */
    public static String redactUrlParams(@Nullable String rawUrl) {
        if (rawUrl == null || rawUrl.isEmpty()) {
            return "";
        }
        String masked = maskUserInfo(rawUrl);
        int hashIndex = masked.indexOf('#');
        String beforeHash = hashIndex >= 0 ? masked.substring(0, hashIndex) : masked;
        String fragment = hashIndex >= 0 ? masked.substring(hashIndex + 1) : null;

        int qIndex = beforeHash.indexOf('?');
        String result = qIndex >= 0
                ? beforeHash.substring(0, qIndex) + "?" + redactKeyValuePairs(beforeHash.substring(qIndex + 1))
                : beforeHash;
        if (fragment == null) {
            return result;
        }
        return result + "#" + redactFragment(fragment);
    }

    /**
     * Returns {@code true} for valid RFC 3986 loopback authorities ({@code localhost},
     * {@code <label>.localhost}, {@code 127.0.0.0/8}, {@code [::1]}, {@code ::1}) with optional valid port.
     */
    public static boolean isSecureLoopbackCookieHost(@Nullable String host) {
        String hostOnly = parseStrictAuthorityHost(host);
        if (hostOnly == null) {
            return false;
        }
        if ("localhost".equals(hostOnly) || "[::1]".equals(hostOnly) || "::1".equals(hostOnly)) {
            return true;
        }
        if (hostOnly.endsWith(".localhost")) {
            return hostOnly.length() > ".localhost".length();
        }
        return isValidIpv4Loopback(hostOnly);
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
     * (CVE-2025-9611), enforcing strict RFC 3986 authority grammar and rejecting userinfo, path,
     * query, or fragment injection on {@code Origin}.
     */
    public static boolean isAllowedHttpHostAndOrigin(
            @Nullable String hostHeader,
            @Nullable String originHeader,
            @Nullable Set<String> extraAllowedHosts) {
        String host = parseStrictAuthorityHost(hostHeader);
        if (host == null || !isHostPermitted(host, extraAllowedHosts)) {
            return false;
        }
        return isOriginPermitted(originHeader, extraAllowedHosts);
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

    private static boolean isOriginPermitted(
            @Nullable String originHeader, @Nullable Set<String> extraAllowedHosts) {
        if (originHeader == null || originHeader.isBlank()) {
            return true;
        }
        try {
            URI origin = URI.create(originHeader.trim());
            if (!isPureHttpOrigin(origin)) {
                return false;
            }
            String authority = origin.getRawAuthority();
            String originHost = parseStrictAuthorityHost(authority);
            return originHost != null && isHostPermitted(originHost, extraAllowedHosts);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean isPureHttpOrigin(URI origin) {
        String scheme = origin.getScheme() == null ? "" : origin.getScheme().toLowerCase(Locale.ROOT);
        boolean httpScheme = "http".equals(scheme) || "https".equals(scheme);
        boolean noExtras = origin.getRawUserInfo() == null
                && (origin.getRawPath() == null || origin.getRawPath().isEmpty())
                && origin.getRawQuery() == null
                && origin.getRawFragment() == null;
        return httpScheme && noExtras;
    }

    static @Nullable String parseStrictAuthorityHost(@Nullable String rawAuthority) {
        if (rawAuthority == null || rawAuthority.isBlank() || rawAuthority.length() > 260) {
            return null;
        }
        String normalized = rawAuthority.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") || "::1".equals(normalized)) {
            return parseIpv6LoopbackAuthority(normalized);
        }
        return parseDnsOrIpv4Authority(normalized);
    }

    private static @Nullable String parseIpv6LoopbackAuthority(String normalized) {
        if ("::1".equals(normalized) || "[::1]".equals(normalized)) {
            return normalized;
        }
        if (normalized.startsWith("[::1]:") && isValidPort(normalized.substring("[::1]:".length()))) {
            return "[::1]";
        }
        return null;
    }

    private static @Nullable String parseDnsOrIpv4Authority(String normalized) {
        int colon = normalized.indexOf(':');
        String host = normalized;
        if (colon >= 0) {
            boolean singleColon = normalized.indexOf(':', colon + 1) < 0;
            if (!singleColon || !isValidPort(normalized.substring(colon + 1))) {
                return null;
            }
            host = normalized.substring(0, colon);
        }
        return isValidDnsHostname(host) ? host : null;
    }

    private static boolean isValidPort(String portStr) {
        if (!PORT_DIGITS.matcher(portStr).matches()) {
            return false;
        }
        int port = Integer.parseInt(portStr);
        return port >= 1 && port <= 65535;
    }

    private static boolean isValidDnsHostname(String host) {
        if (host.isEmpty() || host.length() > 253) {
            return false;
        }
        String[] labels = host.split("\\.", -1);
        for (String label : labels) {
            if (!isValidDnsLabel(label)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidDnsLabel(String label) {
        int len = label.length();
        if (len == 0 || len > 63 || label.charAt(0) == '-' || label.charAt(len - 1) == '-') {
            return false;
        }
        for (int i = 0; i < len; i++) {
            char c = label.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static String maskUserInfo(String rawUrl) {
        int schemeSep = rawUrl.indexOf("://");
        if (schemeSep <= 0) {
            return rawUrl;
        }
        int authorityStart = schemeSep + 3;
        int authorityEnd = findAuthorityEnd(rawUrl, authorityStart);
        int at = rawUrl.lastIndexOf('@', authorityEnd - 1);
        if (at < authorityStart) {
            return rawUrl;
        }
        return rawUrl.substring(0, authorityStart) + "[REDACTED]@" + rawUrl.substring(at + 1);
    }

    private static int findAuthorityEnd(String rawUrl, int start) {
        for (int i = start; i < rawUrl.length(); i++) {
            char c = rawUrl.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                return i;
            }
        }
        return rawUrl.length();
    }

    private static String redactFragment(String fragment) {
        int qIndex = fragment.indexOf('?');
        if (qIndex >= 0) {
            return fragment.substring(0, qIndex + 1) + redactKeyValuePairs(fragment.substring(qIndex + 1));
        }
        return fragment.contains("=") ? redactKeyValuePairs(fragment) : fragment;
    }

    private static String redactKeyValuePairs(String pairs) {
        String[] parts = pairs.split("&", -1);
        StringBuilder out = new StringBuilder(pairs.length());
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                out.append('&');
            }
            out.append(redactPair(parts[i]));
        }
        return out.toString();
    }

    private static String redactPair(String pair) {
        int eq = pair.indexOf('=');
        if (eq <= 0) {
            return pair;
        }
        String rawKey = pair.substring(0, eq);
        String decodedKey = safePercentDecode(rawKey).trim().toLowerCase(Locale.ROOT);
        return REDACTED_URL_PARAMS.contains(decodedKey) ? rawKey + "=[REDACTED]" : pair;
    }

    private static String safePercentDecode(String value) {
        if (value.indexOf('%') < 0) {
            return value;
        }
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            return value;
        }
    }

    private static boolean isHostPermitted(String host, @Nullable Set<String> extraAllowedHosts) {
        if (isSecureLoopbackCookieHost(host)) {
            return true;
        }
        if (extraAllowedHosts == null || extraAllowedHosts.isEmpty()) {
            return false;
        }
        for (String allowed : extraAllowedHosts) {
            String parsed = parseStrictAuthorityHost(allowed);
            if (parsed != null && host.equals(parsed)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isValidIpv4Loopback(String host) {
        if (!IPV4_LOOPBACK.matcher(host).matches()) {
            return false;
        }
        for (String octet : host.split("\\.", -1)) {
            if (octet.length() > 1 && octet.charAt(0) == '0') {
                return false;
            }
            int val = Integer.parseInt(octet);
            if (val < 0 || val > 255) {
                return false;
            }
        }
        return true;
    }
}
