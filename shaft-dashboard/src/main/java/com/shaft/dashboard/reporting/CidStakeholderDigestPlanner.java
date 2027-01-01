package com.shaft.dashboard.reporting;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * CWE-93 MIME filename sanitizer, inline CID HTML image builder,
 * and deterministic attachment budget trimmer for stakeholder email digests.
 */
public final class CidStakeholderDigestPlanner {
    /** Hard raw attachment payload ceiling above which email delivery is skipped (90 MB). */
    public static final long HARD_SKIP_BYTES = 90L * 1024L * 1024L;
    /** Gmail-safe target attachment budget (20 MB). */
    public static final long TARGET_BUDGET_BYTES = 20L * 1024L * 1024L;

    /** Candidate attachment entry with raw filename, MIME type, and size in bytes. */
    public record AttachmentItem(String filename, String contentType, long sizeBytes) {
    }

    /** Deterministic budget planning result indicating skip status, kept attachments, and dropped names. */
    public record DigestPlan(boolean skipEmail, List<AttachmentItem> kept, List<String> dropped, long totalBytes) {
    }

    private CidStakeholderDigestPlanner() {
    }

    /**
     * Sanitizes MIME filenames against CWE-93 CRLF injection, control chars, quotes, and backslashes.
     */
    public static String sanitizeMimeFilename(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "attachment.bin";
        }
        String stripped = raw
                .replace("\r", "")
                .replace("\n", "")
                .replace("\"", "")
                .replace("\\", "")
                .replace("/", "_");
        StringBuilder sb = new StringBuilder(stripped.length());
        for (int i = 0; i < stripped.length(); i++) {
            char ch = stripped.charAt(i);
            if (ch >= 0x20 && ch <= 0x7E) {
                sb.append(ch);
            }
        }
        String cleaned = sb.toString().trim();
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            return "attachment.bin";
        }
        return cleaned;
    }

    /** Builds Gmail-safe inline {@code cid:} HTML figure markup (zero {@code data:} URIs). */
    public static String buildCidHtmlImages(@Nullable List<String> failureTitles) {
        if (failureTitles == null || failureTitles.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < failureTitles.size(); i++) {
            String rawTitle = failureTitles.get(i);
            String title = rawTitle == null ? ("Failure " + i) : rawTitle;
            String escaped = title
                    .replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
                    .replace("\"", "&quot;");
            sb.append("<figure><figcaption>").append(escaped).append("</figcaption>")
                    .append("<img alt=\"").append(escaped).append("\" src=\"cid:failure-")
                    .append(i).append("@shaft.local\"/></figure>\n");
        }
        return sb.toString();
    }

    /**
     * Deterministic budget trimmer:
     * - Raw payload {@code > 90 MB} skips email delivery
     * - Iteratively drops {@code allure-report.zip}, then {@code failed-screenshots.zip}, then tail until {@code <= 20 MB}.
     */
    public static DigestPlan planAttachments(@Nullable List<AttachmentItem> items) {
        List<AttachmentItem> kept = new ArrayList<>();
        if (items != null) {
            for (AttachmentItem it : items) {
                kept.add(new AttachmentItem(sanitizeMimeFilename(it.filename()), it.contentType(),
                        Math.max(0L, it.sizeBytes())));
            }
        }
        long rawTotal = sum(kept);
        if (rawTotal > HARD_SKIP_BYTES) {
            return new DigestPlan(true, List.of(), namesOf(kept), rawTotal);
        }

        List<String> dropped = new ArrayList<>();
        long total = rawTotal;
        if (total > TARGET_BUDGET_BYTES) {
            total = dropByName(kept, dropped, "allure-report.zip");
        }
        if (total > TARGET_BUDGET_BYTES) {
            total = dropByName(kept, dropped, "failed-screenshots.zip");
        }
        while (total > TARGET_BUDGET_BYTES && !kept.isEmpty()) {
            AttachmentItem removed = kept.remove(kept.size() - 1);
            dropped.add(removed.filename());
            total -= removed.sizeBytes();
        }
        return new DigestPlan(false, List.copyOf(kept), List.copyOf(dropped), total);
    }

    private static long dropByName(List<AttachmentItem> kept, List<String> dropped, String target) {
        for (int i = 0; i < kept.size(); i++) {
            if (kept.get(i).filename().equalsIgnoreCase(target)) {
                dropped.add(kept.remove(i).filename());
                break;
            }
        }
        return sum(kept);
    }

    private static long sum(List<AttachmentItem> items) {
        long s = 0L;
        for (AttachmentItem it : items) {
            s += it.sizeBytes();
        }
        return s;
    }

    private static List<String> namesOf(List<AttachmentItem> items) {
        List<String> names = new ArrayList<>(items.size());
        for (AttachmentItem it : items) {
            names.add(it.filename());
        }
        return names;
    }
}
