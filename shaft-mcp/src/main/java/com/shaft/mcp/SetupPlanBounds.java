package com.shaft.mcp;

import java.time.Instant;
import java.util.Objects;

/**
 * Time-boxed {@code setup_plan} -&gt; {@code setup_install} approval bounds with TTL and config {@code etag} (#8565).
 */
public record SetupPlanBounds(String approvedDigest, String etag, long expiresAtEpochMs) {
    public SetupPlanBounds {
        if (approvedDigest == null || approvedDigest.isBlank()) {
            throw new IllegalArgumentException("approvedDigest must not be blank");
        }
        if (etag == null || etag.isBlank()) {
            throw new IllegalArgumentException("etag must not be blank");
        }
    }

    /** Creates bounds valid for {@code ttlSeconds} from now. */
    public static SetupPlanBounds issue(String approvedDigest, String etag, long ttlSeconds) {
        long ttlMs = Math.max(1L, ttlSeconds) * 1_000L;
        return new SetupPlanBounds(approvedDigest, etag, Instant.now().toEpochMilli() + ttlMs);
    }

    /** Rejects expired plans or plans whose digest or configuration {@code etag} drifted. */
    public void verify(String currentDigest, String currentEtag, long nowEpochMs) {
        if (nowEpochMs > expiresAtEpochMs) {
            throw new IllegalStateException("setup_plan approval expired; regenerate setup_plan.");
        }
        if (!Objects.equals(approvedDigest, currentDigest)) {
            throw new IllegalStateException("setup_plan digest mismatch; regenerate setup_plan.");
        }
        if (!Objects.equals(etag, currentEtag)) {
            throw new IllegalStateException("setup_plan configuration etag drifted; regenerate setup_plan.");
        }
    }
}
