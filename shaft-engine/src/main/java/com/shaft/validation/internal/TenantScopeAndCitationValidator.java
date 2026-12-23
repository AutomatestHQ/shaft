package com.shaft.validation.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Multi-tenant delimiter-collision fuzz pair generator (CVE-2026-116575) and claim-to-citation
 * referential integrity validator (#8582).
 */
public final class TenantScopeAndCitationValidator {
    /** One pair of distinct tenant tuples crafted to collide under naive {@code &amp;}/{@code =} concatenation. */
    public record CollisionPair(String userA, String agentA, String userB, String agentB) {
    }

    private TenantScopeAndCitationValidator() {
        throw new IllegalStateException("Utility class");
    }

    /** Generates deterministic delimiter-collision pairs for testing tenant scope isolation. */
    public static List<CollisionPair> delimiterCollisionPairs() {
        return List.of(
                new CollisionPair("u1&agent=a2", "a1", "u1", "a2&extra=a1"),
                new CollisionPair("u1:a2", "a3", "u1", "a2:a3"),
                new CollisionPair("u1/a2", "a3", "u1", "a2/a3"));
    }

    /** Verifies every claim key maps to at least one known evidence ID in {@code evidenceIds}. */
    public static List<String> uncitedClaims(Map<String, List<String>> claimCitations, Set<String> evidenceIds) {
        List<String> invalid = new ArrayList<>();
        Set<String> known = evidenceIds == null ? Set.of() : evidenceIds;
        if (claimCitations == null) {
            return List.of();
        }
        for (Map.Entry<String, List<String>> entry : claimCitations.entrySet()) {
            List<String> refs = entry.getValue();
            if (refs == null || refs.isEmpty() || refs.stream().noneMatch(known::contains)) {
                invalid.add(entry.getKey());
            }
        }
        return List.copyOf(invalid);
    }
}
