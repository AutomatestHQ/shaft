package com.shaft.commandline.mcp;

/**
 * Extracts the JSON payload from a Server-Sent Events response body. shaft-mcp returns
 * {@code tools/list} and {@code tools/call} results over HTTP as a single SSE {@code message} event:
 *
 * <pre>
 * id:&lt;session-id&gt;
 * event:message
 * data:{"jsonrpc":"2.0",...}
 * </pre>
 *
 * Per the SSE spec, multiple {@code data:} lines within one event are joined with newlines.
 */
public final class SseParser {
    /** ChaosHub AG-UI 1.0 run stream path used by SHAFT Pulse live cards. */
    public static final String CHAOSHUB_AGUI_STREAM_PATH = "/api/v1/agui/runs/%s/stream";

    private SseParser() {
        throw new IllegalStateException("Utility class");
    }

    /** Returns the ChaosHub AG-UI stream path for {@code runId}. */
    public static String chaosHubAguiStreamPath(String runId) {
        return CHAOSHUB_AGUI_STREAM_PATH.formatted(runId == null ? "" : runId);
    }

    /**
     * Concatenates the {@code data:} lines of an SSE body into their raw payload.
     *
     * @param body the raw SSE response body
     * @return the concatenated {@code data} payload (typically a JSON string)
     */
    public static String extractData(String body) {
        StringBuilder data = new StringBuilder();
        for (String line : body.split("\n", -1)) {
            String trimmed = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            if (trimmed.startsWith("data:")) {
                String value = trimmed.substring("data:".length());
                if (value.startsWith(" ")) {
                    value = value.substring(1);
                }
                if (data.length() > 0) {
                    data.append('\n');
                }
                data.append(value);
            }
        }
        return data.toString();
    }

    private static final int MAX_STREAM_CHARS = 4 * 1024 * 1024;
    private static final int MAX_AGUI_EVENTS = 10_000;

    /**
     * Splits a multi-event ChaosHub AG-UI SSE stream ({@code /api/v1/agui/runs/{runId}/stream})
     * into individual JSON event payloads separated by blank lines.
     *
     * @param body raw SSE stream body (bounded to 4 MiB and 10,000 events)
     * @return ordered list of non-blank event payloads
     */
    public static java.util.List<String> parseAguiEvents(String body) {
        if (body == null || body.isBlank()) {
            return java.util.List.of();
        }
        if (body.length() > MAX_STREAM_CHARS) {
            throw new IllegalArgumentException("AG-UI SSE stream exceeds maximum size of " + MAX_STREAM_CHARS + " chars.");
        }
        java.util.List<String> events = new java.util.ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : body.split("\n", -1)) {
            String trimmed = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            if (trimmed.isEmpty()) {
                flushEvent(current, events);
            } else if (trimmed.startsWith("data:")) {
                appendDataLine(current, trimmed);
            }
        }
        flushEvent(current, events);
        return java.util.List.copyOf(events);
    }

    private static void appendDataLine(StringBuilder current, String trimmed) {
        String payload = trimmed.substring("data:".length());
        if (payload.startsWith(" ")) {
            payload = payload.substring(1);
        }
        if (!current.isEmpty()) {
            current.append('\n');
        }
        current.append(payload);
    }

    private static void flushEvent(StringBuilder current, java.util.List<String> events) {
        if (!current.isEmpty()) {
            if (events.size() >= MAX_AGUI_EVENTS) {
                throw new IllegalArgumentException("AG-UI SSE stream exceeds maximum event count of " + MAX_AGUI_EVENTS + ".");
            }
            events.add(current.toString());
            current.setLength(0);
        }
    }
}
