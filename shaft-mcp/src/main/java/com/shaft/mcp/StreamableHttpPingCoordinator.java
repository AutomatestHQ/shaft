package com.shaft.mcp;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Correlates server-initiated Streamable-HTTP JSON-RPC {@code ping}/elicitation requests so client
 * replies receive HTTP {@code 202 Accepted} (preventing toolhive#5009 reconnect storms) and enforces
 * dual {@code tools/list} + {@code tools/call} stage narrowing (#8571).
 */
public final class StreamableHttpPingCoordinator {
    /** Cache-Control header required on narrowed {@code tools/list} responses. */
    public static final String CACHE_CONTROL_HEADER = "private, no-store";
    /** JSON-RPC method-not-found error code returned for out-of-stage direct {@code tools/call}. */
    public static final int JSON_RPC_METHOD_NOT_FOUND = -32601;

    private final Map<String, Long> pendingRequestIds = new ConcurrentHashMap<>();
    private final long ttlSeconds;

    /** Creates a coordinator evicting pending IDs older than {@code ttlSeconds}. */
    public StreamableHttpPingCoordinator(long ttlSeconds) {
        this.ttlSeconds = Math.max(5L, ttlSeconds);
    }

    /** Registers a server-to-client request ID awaiting a client POST response. */
    public void registerOutgoingRequest(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return;
        }
        long now = Instant.now().getEpochSecond();
        pendingRequestIds.entrySet().removeIf(e -> now - e.getValue() > ttlSeconds);
        pendingRequestIds.put(requestId, now);
    }

    /**
     * Returns HTTP status code for an incoming client reply: {@code 202} when matching a live
     * pending server-initiated request ID, else {@code 400}.
     */
    public int handleClientReply(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return 400;
        }
        Long issued = pendingRequestIds.remove(requestId);
        if (issued == null) {
            return 400;
        }
        return (Instant.now().getEpochSecond() - issued <= ttlSeconds) ? 202 : 400;
    }

    /** Enforces dual stage narrowing for direct {@code tools/call} invocations. */
    public static void requireAllowedStageTool(String toolName, Set<String> exposedStageTools) {
        if (toolName == null || exposedStageTools == null || !exposedStageTools.contains(toolName)) {
            throw new IllegalArgumentException(
                    "JSON-RPC " + JSON_RPC_METHOD_NOT_FOUND + ": tool not exposed in active stage: " + toolName);
        }
    }

    /** Returns count of currently pending correlated IDs. */
    public int pendingCount() {
        return pendingRequestIds.size();
    }
}
