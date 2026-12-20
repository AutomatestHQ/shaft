package com.shaft.driver;

import io.restassured.http.Cookie;

import javax.annotation.Nullable;
import java.util.Locale;

/**
 * Package-private cookie filtering helpers backing {@link SHAFT.API} cookie export methods.
 */
final class ShaftCookieExportSupport {
    private ShaftCookieExportSupport() {
    }

    static boolean matchesCookieFilter(Cookie cookie, @Nullable String domainFilter, @Nullable String pathFilter) {
        return matchesFilter(cookie.hasDomain() ? cookie.getDomain() : null, domainFilter, true)
                && matchesFilter(cookie.hasPath() ? cookie.getPath() : null, pathFilter, false);
    }

    private static boolean matchesFilter(@Nullable String actual, @Nullable String filter, boolean domain) {
        if (filter == null || filter.isBlank()) {
            return true;
        }
        if (actual == null || actual.isBlank()) {
            return false;
        }
        String normalizedActual = domain ? normalizeDomain(actual) : actual;
        String normalizedFilter = domain ? normalizeDomain(filter) : filter;
        return normalizedActual.equals(normalizedFilter);
    }

    private static String normalizeDomain(String domain) {
        String normalized = domain.toLowerCase(Locale.ROOT);
        while (normalized.startsWith(".")) {
            normalized = normalized.substring(1);
        }
        return normalized;
    }
}
