package com.shaft.gui.internal.dom;

import java.util.ArrayList;
import java.util.List;

/**
 * Case-preserving interactive DOM extractor and structured HTTP-200 scroll/search response
 * contract (avoids lossy lowercasing of labels, identifiers, and mixed-case test data).
 */
public final class CasePreservingDomExtractor {
    private CasePreservingDomExtractor() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * One extracted interactive DOM control preserving original text casing.
     *
     * @param tag HTML tag name
     * @param id element id attribute (case preserved)
     * @param text visible label or value (case preserved)
     * @param role semantic ARIA role
     */
    public record InteractiveNode(String tag, String id, String text, String role) {
    }

    /**
     * Structured HTTP-200 contract for scroll and search interactions.
     *
     * @param statusCode HTTP-style status code ({@code 200} on successful bounded query)
     * @param query exact case-preserved query string
     * @param matchCount total matching controls
     * @param hasMore whether additional results remain beyond {@code matches}
     * @param matches case-preserved matching interactive nodes
     */
    public record SearchResponse(
            int statusCode,
            String query,
            int matchCount,
            boolean hasMore,
            List<InteractiveNode> matches) {
        /** Normalizes match lists to immutable copies. */
        public SearchResponse {
            matches = matches == null ? List.of() : List.copyOf(matches);
        }
    }

    /**
     * Filters interactive nodes using exact case-sensitive matching first, returning a
     * structured {@code 200}-OK envelope capped at {@code limit}.
     *
     * @param nodes extracted interactive controls
     * @param query exact substring query (case preserved)
     * @param limit maximum items to return ({@code >= 1})
     * @return structured search response
     */
    public static SearchResponse searchCasePreserving(List<InteractiveNode> nodes, String query, int limit) {
        int cap = Math.max(1, limit);
        String needle = query == null ? "" : query;
        List<InteractiveNode> hits = new ArrayList<>();
        int total = 0;
        for (InteractiveNode node : nodes == null ? List.<InteractiveNode>of() : nodes) {
            if (node == null) {
                continue;
            }
            String text = node.text() == null ? "" : node.text();
            String id = node.id() == null ? "" : node.id();
            if (needle.isEmpty() || text.contains(needle) || id.contains(needle)) {
                total++;
                if (hits.size() < cap) {
                    hits.add(node);
                }
            }
        }
        return new SearchResponse(200, needle, total, total > hits.size(), List.copyOf(hits));
    }

    /**
     * Produces the browser-side JavaScript snippet that extracts interactive controls
     * without mutating text casing or leaking password/hidden/sensitive input values.
     *
     * @return read-only DOM extraction script
     */
    public static String extractorScript() {
        return "return Array.from(document.querySelectorAll('a,button,input:not([type=hidden]),select,textarea,[role]')).map(el=>({"
                + "tag:el.tagName,id:el.id||'',"
                + "text:((el.type==='password'||/pass|token|secret|cvv|otp/i.test((el.autocomplete||'')+' '+(el.name||'')+' '+(el.id||'')))?'':"
                + "(el.innerText||el.value||el.getAttribute('aria-label')||'')).trim(),"
                + "role:el.getAttribute('role')||''}));";
    }
}
