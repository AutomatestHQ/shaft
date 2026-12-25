package com.shaft.mcp;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * High-precedence HTTP/SSE servlet filter rejecting DNS-rebinding {@code Host} and {@code Origin}
 * mismatches as well as duplicate {@code Host}/{@code Origin} headers (CVE-2025-9611), optionally
 * verifying RFC 9449 DPoP proofs ({@link McpHttpDpopVerifier}), emitting
 * {@code Cache-Control: private, no-store}, and correlating Streamable-HTTP client {@code ping}
 * replies to HTTP {@code 202 Accepted} ({@link StreamableHttpPingCoordinator}, #8541/#8571).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
final class McpHttpHostOriginFilter extends OncePerRequestFilter {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_INSPECTABLE_PING_BYTES = 16 * 1024;

    private final Set<String> extraAllowedHosts;
    private final @Nullable PublicKey dpopPublicKey;
    private final McpHttpDpopVerifier dpopVerifier;
    private final StreamableHttpPingCoordinator pingCoordinator;

    McpHttpHostOriginFilter(@Nullable String allowedHostsCsv) {
        this(allowedHostsCsv, null, 60L);
    }

    @Autowired
    McpHttpHostOriginFilter(
            @Value("${shaft.mcp.allowed-hosts:}") @Nullable String allowedHostsCsv,
            @Value("${shaft.mcp.http.dpop.public-key-pem:}") @Nullable String dpopPublicKeyPem,
            @Value("${shaft.mcp.http.dpop.max-skew-seconds:60}") long dpopMaxSkewSeconds) {
        this(allowedHostsCsv, parseEcPublicKeyPem(dpopPublicKeyPem), new McpHttpDpopVerifier(dpopMaxSkewSeconds),
                new StreamableHttpPingCoordinator(120L));
    }

    McpHttpHostOriginFilter(
            @Nullable String allowedHostsCsv,
            @Nullable PublicKey dpopPublicKey,
            McpHttpDpopVerifier dpopVerifier,
            StreamableHttpPingCoordinator pingCoordinator) {
        this.extraAllowedHosts = parseAllowedHosts(allowedHostsCsv);
        this.dpopPublicKey = dpopPublicKey;
        this.dpopVerifier = dpopVerifier;
        this.pingCoordinator = pingCoordinator;
    }

    StreamableHttpPingCoordinator pingCoordinator() {
        return pingCoordinator;
    }

    static Set<String> parseAllowedHosts(@Nullable String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }
        Set<String> hosts = new LinkedHashSet<>();
        for (String item : csv.split(",", -1)) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                hosts.add(trimmed);
            }
        }
        return Set.copyOf(hosts);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        if (hasMultipleHeaderValues(request, "Host") || hasMultipleHeaderValues(request, "Origin")) {
            rejectForbidden(response);
            return;
        }
        if (!McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin(
                request.getHeader("Host"), request.getHeader("Origin"), extraAllowedHosts)) {
            rejectForbidden(response);
            return;
        }
        if (dpopPublicKey != null && !verifyDpop(request, dpopPublicKey)) {
            rejectUnauthorized(response);
            return;
        }
        response.setHeader("Cache-Control", StreamableHttpPingCoordinator.CACHE_CONTROL_HEADER);
        HttpServletRequest downstream = maybeHandlePingReply(request, response);
        if (downstream == null) {
            return;
        }
        filterChain.doFilter(downstream, response);
    }

    private boolean verifyDpop(HttpServletRequest request, PublicKey key) {
        if (hasMultipleHeaderValues(request, "DPoP") || hasMultipleHeaderValues(request, "Authorization")) {
            return false;
        }
        String proof = request.getHeader("DPoP");
        if (proof == null || proof.isBlank()) {
            return false;
        }
        String authHeader = request.getHeader("Authorization");
        String expectedAth = null;
        if (authHeader != null) {
            expectedAth = extractDpopAth(authHeader);
            if (expectedAth == null) {
                return false;
            }
        }
        return dpopVerifier.verifyCompactProof(
                key, proof.trim(), request.getMethod(), request.getRequestURL().toString(), expectedAth);
    }

    private static @Nullable String extractDpopAth(String authHeader) {
        String trimmed = authHeader.trim();
        int space = trimmed.indexOf(' ');
        if (space <= 0) {
            return null;
        }
        String scheme = trimmed.substring(0, space).toLowerCase(Locale.ROOT);
        if (!"dpop".equals(scheme)) {
            return null;
        }
        String rawValue = trimmed.substring(space + 1).trim();
        if (rawValue.isEmpty() || rawValue.chars().anyMatch(c -> c <= 0x20 || c == ',' || c >= 0x7F)) {
            return null;
        }
        return sha256Base64Url(rawValue);
    }

    private static String sha256Base64Url(String rawValue) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(md.digest(rawValue.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private @Nullable HttpServletRequest maybeHandlePingReply(
            HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (pingCoordinator.pendingCount() == 0 || !"POST".equalsIgnoreCase(request.getMethod())) {
            return request;
        }
        ServletInputStream source = request.getInputStream();
        byte[] prefix = source.readNBytes(MAX_INSPECTABLE_PING_BYTES + 1);
        if (prefix.length > MAX_INSPECTABLE_PING_BYTES) {
            return new CachedBodyRequest(request, prefix, source);
        }
        String sessionId = request.getHeader("Mcp-Session-Id");
        String correlatedId = extractClientReplyId(prefix);
        if (correlatedId != null && pingCoordinator.handleClientReply(sessionId, correlatedId) == 202) {
            response.setStatus(HttpServletResponse.SC_ACCEPTED);
            return null;
        }
        return new CachedBodyRequest(request, prefix, null);
    }

    private static @Nullable String extractClientReplyId(byte[] body) {
        if (body.length == 0) {
            return null;
        }
        try {
            JsonNode node = MAPPER.readTree(body);
            if (node == null || !node.isObject() || node.has("method") || !node.has("id")) {
                return null;
            }
            if (!node.has("result") && !node.has("error")) {
                return null;
            }
            String id = node.path("id").asText("");
            return id.isBlank() ? null : id;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static @Nullable PublicKey parseEcPublicKeyPem(@Nullable String pem) {
        if (pem == null || pem.isBlank()) {
            return null;
        }
        String stripped = pem
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s+", "");
        try {
            byte[] der = Base64.getDecoder().decode(stripped);
            return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(der));
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid shaft.mcp.http.dpop.public-key-pem configuration.", ex);
        }
    }

    private static boolean hasMultipleHeaderValues(HttpServletRequest request, String name) {
        Enumeration<String> headers = request.getHeaders(name);
        if (headers == null || !headers.hasMoreElements()) {
            return false;
        }
        headers.nextElement();
        return headers.hasMoreElements();
    }

    private static void rejectForbidden(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"SHAFT_MCP_FORBIDDEN_HOST_OR_ORIGIN\"}");
    }

    private static void rejectUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"SHAFT_MCP_INVALID_DPOP\"}");
    }

    private static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] prefix;
        private final @Nullable ServletInputStream remainder;

        private CachedBodyRequest(
                HttpServletRequest request, byte[] prefix, @Nullable ServletInputStream remainder) {
            super(request);
            this.prefix = prefix;
            this.remainder = remainder;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream bais = new ByteArrayInputStream(prefix);
            return new SplicedServletInputStream(bais, remainder);
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }

    private static final class SplicedServletInputStream extends ServletInputStream {
        private final ByteArrayInputStream prefix;
        private final @Nullable ServletInputStream remainder;
        private boolean remainderEof;

        private SplicedServletInputStream(
                ByteArrayInputStream prefix, @Nullable ServletInputStream remainder) {
            this.prefix = prefix;
            this.remainder = remainder;
            this.remainderEof = remainder == null;
        }

        @Override
        public boolean isFinished() {
            return prefix.available() == 0 && (remainderEof || (remainder != null && remainder.isFinished()));
        }

        @Override
        public boolean isReady() {
            return prefix.available() > 0 || remainder == null || remainder.isReady();
        }

        @Override
        public void setReadListener(ReadListener readListener) {
            if (remainder != null && readListener != null) {
                remainder.setReadListener(readListener);
            }
        }

        @Override
        public int read() throws IOException {
            int next = prefix.read();
            if (next != -1 || remainder == null) {
                return next;
            }
            int tail = remainder.read();
            if (tail == -1) {
                remainderEof = true;
            }
            return tail;
        }

        @Override
        public int available() throws IOException {
            int headAvail = prefix.available();
            int tailAvail = (remainder == null || remainderEof) ? 0 : Math.max(0, remainder.available());
            return (int) Math.min(Integer.MAX_VALUE, (long) headAvail + tailAvail);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            Objects.checkFromIndexSize(off, len, b.length);
            if (len == 0) {
                return 0;
            }
            if (prefix.available() > 0) {
                return prefix.read(b, off, len);
            }
            if (remainder == null) {
                return -1;
            }
            int read = remainder.read(b, off, len);
            if (read == -1) {
                remainderEof = true;
            }
            return read;
        }
    }
}
