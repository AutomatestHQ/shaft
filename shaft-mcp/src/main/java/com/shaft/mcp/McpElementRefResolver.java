package com.shaft.mcp;

import org.jspecify.annotations.Nullable;
import org.openqa.selenium.By;

/**
 * Resolves explicit {@code (strategy, value)} locators, compact {@code @eN} refs, or
 * generation-fenced composite {@code g<gen>:f<frameOrd>-e<nodeSeq>} refs cached in the active
 * {@link McpSessionContext}.
 */
final class McpElementRefResolver {
    private McpElementRefResolver() {
    }

    static ResolvedLocator resolve(@Nullable locatorStrategy strategy, @Nullable String value) {
        String trimmed = value == null ? "" : value.trim();
        if (McpAriaSnapshotFencer.isCompositeRef(trimmed)) {
            return resolveCompositeRef(trimmed);
        }
        if (trimmed.matches("@e\\d+")) {
            return resolveCachedEntry(trimmed);
        }
        if (strategy == null) {
            if (McpAriaSnapshotFencer.isLikelyUnprefixedRef(trimmed)) {
                throw new IllegalArgumentException(
                        McpAriaSnapshotFencer.MALFORMED_REF_ERROR + ": bare ref '" + trimmed
                                + "' dropped the required g<gen>:f<frameOrd>-e<nodeSeq> prefix.");
            }
            throw new IllegalArgumentException(
                    "locatorStrategy is required unless locatorValue is an @eN or g<gen>:f<ord>-e<id> element ref.");
        }
        if (value == null) {
            throw new IllegalArgumentException(
                    "locatorValue is required unless an @eN or g<gen>:f<ord>-e<id> element ref is provided.");
        }
        return new ResolvedLocator(strategy, value, McpEngineSessionState.getLocator(strategy, value));
    }

    private static ResolvedLocator resolveCompositeRef(String compositeRef) {
        McpSessionContext session = McpSessionRegistry.currentSession();
        McpAriaSnapshotFencer.requireCurrentRef(compositeRef, session.snapshotGeneration());
        return resolveCachedEntry(compositeRef);
    }

    private static ResolvedLocator resolveCachedEntry(String refToken) {
        McpSessionContext.ElementRefEntry entry = McpSessionRegistry.currentSession().elementRef(refToken);
        if (entry == null) {
            throw new IllegalArgumentException(
                    "Element ref " + refToken + " is not cached in the active session; "
                            + "capture a fresh browser_aria_snapshot or desktop_inspect_tree first.");
        }
        if (entry.xpath() != null && !entry.xpath().isBlank()) {
            return new ResolvedLocator(locatorStrategy.XPATH, entry.xpath(), By.xpath(entry.xpath()));
        }
        if (entry.cssSelector() != null && !entry.cssSelector().isBlank()) {
            return new ResolvedLocator(locatorStrategy.CSSSELECTOR, entry.cssSelector(), By.cssSelector(entry.cssSelector()));
        }
        if (entry.strategy() != null && !entry.strategy().isBlank() && entry.value() != null) {
            locatorStrategy parsed = locatorStrategy.valueOf(entry.strategy());
            return new ResolvedLocator(parsed, entry.value(), McpEngineSessionState.getLocator(parsed, entry.value()));
        }
        throw new IllegalArgumentException("Cached element ref " + refToken + " has no resolvable locator.");
    }

    record ResolvedLocator(locatorStrategy strategy, String value, By by) {
    }
}
