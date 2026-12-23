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

    /** Creates bounds valid for {@code ttlSeconds} from now (overflow-safe). */
    public static SetupPlanBounds issue(String approvedDigest, String etag, long ttlSeconds) {
        if (ttlSeconds <= 0L) {
            throw new IllegalArgumentException("ttlSeconds must be > 0");
        }
        try {
            long ttlMs = Math.multiplyExact(ttlSeconds, 1_000L);
            long expires = Math.addExact(Instant.now().toEpochMilli(), ttlMs);
            return new SetupPlanBounds(approvedDigest, etag, expires);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("ttlSeconds overflows epoch milliseconds: " + ttlSeconds, ex);
        }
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
