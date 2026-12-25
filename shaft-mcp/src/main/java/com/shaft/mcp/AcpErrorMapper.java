package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.util.Locale;

/**
 * Maps SHAFT MCP / AI provider failures to Agent Client Protocol ({@code schema-v1.39.1})
 * JSON-RPC error codes, including {@code -32003} for LLM/provider quota &amp; rate-limit
 * exhaustion (OpenCode v2.6.7 {@code #73743}, #8611 / #8613).
 */
public final class AcpErrorMapper {
    /** ACP JSON-RPC code for policy / authorization refusal. */
    public static final int CODE_POLICY_DENIED = -32001;
    /** ACP {@code schema-v1.39.1} JSON-RPC code for LLM/provider quota or rate-limit exhaustion. */
    public static final int CODE_QUOTA_EXHAUSTED = -32003;
    /** Standard JSON-RPC invalid-params error code. */
    public static final int CODE_INVALID_PARAMS = -32602;
    /** Standard JSON-RPC internal error code. */
    public static final int CODE_INTERNAL_ERROR = -32603;

    private AcpErrorMapper() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Structured ACP JSON-RPC error descriptor.
     *
     * @param code      ACP / JSON-RPC numeric error code
     * @param category  machine-readable category
     * @param retryable true when backing off and retrying may recover
     * @param message   sanitized single-line message
     */
    public record AcpError(int code, String category, boolean retryable, String message) {
    }

    /**
     * Classifies an HTTP status and/or exception/provider message into an ACP {@link AcpError}.
     *
     * @param httpStatus HTTP status code (or {@code 0} when unavailable)
     * @param rawMessage exception or provider diagnostic message
     * @return mapped ACP JSON-RPC error
     */
    public static AcpError map(int httpStatus, @Nullable String rawMessage) {
        String msg = sanitize(rawMessage);
        String lower = msg.toLowerCase(Locale.ROOT);
        if (httpStatus == 429 || isQuotaSignal(lower)) {
            return new AcpError(CODE_QUOTA_EXHAUSTED, "quota_exhausted", true,
                    msg.isEmpty() ? "Provider quota or rate limit exhausted." : msg);
        }
        if (httpStatus == 401 || httpStatus == 403 || isPolicySignal(lower)) {
            return new AcpError(CODE_POLICY_DENIED, "policy_denied", false,
                    msg.isEmpty() ? "Operation refused by MCP policy." : msg);
        }
        if (httpStatus == 400 || lower.contains("invalid param") || lower.contains("unknown parameter")) {
            return new AcpError(CODE_INVALID_PARAMS, "invalid_params", false,
                    msg.isEmpty() ? "Invalid tool parameters." : msg);
        }
        return new AcpError(CODE_INTERNAL_ERROR, "internal_error", false,
                msg.isEmpty() ? "Internal MCP execution error." : msg);
    }

    /**
     * Maps a Java {@link Throwable} to an ACP {@link AcpError}.
     *
     * @param throwable failure cause
     * @return mapped ACP JSON-RPC error
     */
    public static AcpError fromThrowable(@Nullable Throwable throwable) {
        if (throwable == null) {
            return map(0, "");
        }
        if (throwable instanceof SecurityException) {
            return new AcpError(CODE_POLICY_DENIED, "policy_denied", false, sanitize(throwable.getMessage()));
        }
        if (throwable instanceof IllegalArgumentException) {
            return new AcpError(CODE_INVALID_PARAMS, "invalid_params", false, sanitize(throwable.getMessage()));
        }
        return map(0, throwable.getMessage());
    }

    private static boolean isQuotaSignal(String lower) {
        return lower.contains("resource_exhausted")
                || lower.contains("insufficient_quota")
                || lower.contains("quota exceeded")
                || lower.contains("rate limit")
                || lower.contains("rate_limit")
                || lower.contains("too many requests");
    }

    private static boolean isPolicySignal(String lower) {
        return lower.contains("unleased_mutation_forbidden")
                || lower.contains("read_only_mutation_refused")
                || lower.contains("forbidden");
    }

    private static String sanitize(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        String flat = raw.replace('\r', ' ').replace('\n', ' ').trim();
        return flat.length() <= 240 ? flat : flat.substring(0, 237) + "...";
    }
}
