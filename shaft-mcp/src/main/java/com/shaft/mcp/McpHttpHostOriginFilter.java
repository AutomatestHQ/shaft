package com.shaft.mcp;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * High-precedence HTTP/SSE servlet filter rejecting DNS-rebinding {@code Host} and {@code Origin}
 * mismatches as well as duplicate {@code Host}/{@code Origin} headers (CVE-2025-9611) unless
 * explicitly permitted via {@code shaft.mcp.allowed-hosts} / {@code SHAFT_MCP_ALLOWED_HOSTS}.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
final class McpHttpHostOriginFilter extends OncePerRequestFilter {
    private final Set<String> extraAllowedHosts;

    McpHttpHostOriginFilter(@Value("${shaft.mcp.allowed-hosts:}") @Nullable String allowedHostsCsv) {
        this.extraAllowedHosts = parseAllowedHosts(allowedHostsCsv);
    }

    static Set<String> parseAllowedHosts(@Nullable String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }
        Set<String> hosts = new LinkedHashSet<>();
        for (String token : csv.split(",", -1)) {
            String trimmed = token.trim();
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
        String host = request.getHeader("Host");
        String origin = request.getHeader("Origin");
        if (!McpBrowserSecurityGuard.isAllowedHttpHostAndOrigin(host, origin, extraAllowedHosts)) {
            rejectForbidden(response);
            return;
        }
        filterChain.doFilter(request, response);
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
}
