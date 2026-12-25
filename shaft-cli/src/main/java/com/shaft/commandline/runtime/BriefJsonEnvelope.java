package com.shaft.commandline.runtime;

import com.shaft.commandline.util.Json;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;

/**
 * Compact {@code --json-brief} (&lt;= 600 B on green calls) and structured failure envelopes for
 * {@code shaft-cli}, guaranteeing zero raw Java stack traces on stdout when JSON output is active.
 */
public final class BriefJsonEnvelope {
    /** Maximum byte budget for green {@code --json-brief} responses. */
    public static final int MAX_GREEN_BRIEF_BYTES = 600;
    private static final int MAX_SUMMARY_CHARS = 180;

    private BriefJsonEnvelope() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Computes deterministic {@code {size}:{mtime_ns}} output identity for a regular file,
     * or returns {@code ""} when the path is absent or not a regular file.
     *
     * @param file output artifact path
     * @return {@code size:mtimeNs} identity string or blank
     */
    public static String outputIdentity(@Nullable Path file) {
        if (file == null || Files.isSymbolicLink(file)) {
            return "";
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile()) {
                return "";
            }
            long mtimeNs = attrs.lastModifiedTime().to(java.util.concurrent.TimeUnit.NANOSECONDS);
            return attrs.size() + ":" + mtimeNs;
        } catch (IOException ignored) {
            return "";
        }
    }

    /**
     * Renders a compact single-line {@code --json-brief} envelope.
     *
     * @param ok             true when the command succeeded
     * @param summary        human summary truncated to stay within {@link #MAX_GREEN_BRIEF_BYTES}
     * @param outputIdentity {@code size:mtimeNs} file identity or blank
     * @param failedChecks   failed verification identifiers
     * @param unverified     unverified verification identifiers
     * @return compact single-line JSON string
     */
    public static String okOrFailed(
            boolean ok,
            @Nullable String summary,
            @Nullable String outputIdentity,
            List<String> failedChecks,
            List<String> unverified) {
        ObjectNode root = Json.MAPPER.createObjectNode();
        root.put("status", ok ? "ok" : "failed");
        root.put("summary", trimTo(summary, MAX_SUMMARY_CHARS));
        root.put("outputIdentity", outputIdentity == null ? "" : outputIdentity);
        ArrayNode failedArr = root.putArray("failedChecks");
        for (String item : failedChecks) {
            failedArr.add(item);
        }
        ArrayNode unverifiedArr = root.putArray("unverified");
        for (String item : unverified) {
            unverifiedArr.add(item);
        }
        return Json.MAPPER.writeValueAsString(root);
    }

    /**
     * Renders a structured failure envelope without raw stack traces.
     *
     * @param kind       error category (e.g., {@code validation}, {@code policy}, {@code execution})
     * @param code       machine error code
     * @param reason     short machine reason token
     * @param message    single-line error description
     * @param tryCommand validated {@code shaft-cli} recovery command
     * @param retryable  whether retrying unchanged may succeed
     * @return single-line JSON failure envelope
     */
    public static String errorEnvelope(
            String kind,
            String code,
            String reason,
            @Nullable String message,
            String tryCommand,
            boolean retryable) {
        ObjectNode root = Json.MAPPER.createObjectNode();
        root.put("status", "failed");
        ObjectNode err = root.putObject("error");
        err.put("kind", kind);
        err.put("code", code);
        err.put("reason", reason);
        err.put("message", singleLine(message, 220));
        err.put("tryCommand", tryCommand);
        err.put("retryable", retryable);
        return Json.MAPPER.writeValueAsString(root);
    }

    private static String singleLine(@Nullable String raw, int maxLen) {
        if (raw == null) {
            return "";
        }
        String flat = raw.replace('\r', ' ').replace('\n', ' ').trim();
        return trimTo(flat, maxLen);
    }

    private static String trimTo(@Nullable String raw, int maxLen) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() <= maxLen) {
            return trimmed;
        }
        return trimmed.substring(0, Math.max(0, maxLen - 3)) + "...";
    }
}
