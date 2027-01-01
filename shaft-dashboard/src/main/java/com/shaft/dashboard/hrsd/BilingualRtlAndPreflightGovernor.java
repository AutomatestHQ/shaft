package com.shaft.dashboard.hrsd;

import org.jspecify.annotations.Nullable;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Clean-room HRSD bilingual EN/AR RTL governor, Arabic-Indic digit normalizer,
 * Mobile Doctor occlusion/ANR detector, OS-to-artifact preflight validator,
 * InfraStop circuit breaker, SHA-256 passed-store evaluator, and staging write-intercept guard.
 */
public final class BilingualRtlAndPreflightGovernor {
    /** Maximum allowed RTL animation spring bounce factor. */
    public static final double MAX_RTL_BOUNCE = 0.08;
    /** Canonical write-intercept staging safety badge mode. */
    public static final String WRITE_INTERCEPT_BADGE = "NEVER_FORWARD_WRITES";

    private static final Pattern LANG_TAG = Pattern.compile("\\[(EN|AR)\\]");
    private static final Pattern DIGITS = Pattern.compile("\\d+");

    /** Parsed bilingual execution cohort metadata. */
    public record Cohort(String lang, String os, String location, String normalizedName) {
    }

    /** OS-to-artifact preflight seat guard verdict. */
    public record PreflightResult(boolean valid, String code, String message) {
    }

    /** Mobile Doctor Arabic IME occlusion and system ANR dialog diagnostic hints. */
    public record MobileHint(boolean imeOcclusion, boolean anrDialog, String summary) {
    }

    /** Artifact-digest passed-store skip evaluation result. */
    public record PassedStoreDecision(boolean skip, String reason, String sha256) {
    }

    /** Staging write-intercept guard status badge. */
    public record WriteInterceptBadge(String mode, boolean stagingSafe, String label) {
    }

    private BilingualRtlAndPreflightGovernor() {
    }

    /** Extracts language ({@code EN}/{@code AR}), normalized OS, location, and clean test name. */
    public static Cohort extractCohort(@Nullable String displayName, @Nullable String os, @Nullable String location) {
        String name = displayName == null ? "" : displayName;
        Matcher m = LANG_TAG.matcher(name);
        String lang = m.find() ? m.group(1) : "EN";
        String safeOs = (os == null || os.isBlank()) ? "UNKNOWN" : os.trim().toUpperCase(Locale.ROOT);
        String safeLoc = (location == null || location.isBlank()) ? "DEFAULT" : location.trim().toUpperCase(Locale.ROOT);
        String cleaned = name.replaceAll("\\[(EN|AR)\\]\\s*", "").trim();
        return new Cohort(lang, safeOs, safeLoc, cleaned);
    }

    /** Clamps RTL spring bounce to {@link #MAX_RTL_BOUNCE} for Arabic ({@code AR}) layouts. */
    public static double clampRtlBounce(@Nullable String lang, double requestedBounce) {
        if (!Double.isFinite(requestedBounce)) {
            return 0.0;
        }
        double safe = Math.max(0.0, requestedBounce);
        if ("AR".equalsIgnoreCase(lang)) {
            return Math.min(safe, MAX_RTL_BOUNCE);
        }
        return safe;
    }

    /** Normalizes Arabic-Indic ({@code U+0660..U+0669}) and Extended Arabic ({@code U+06F0..U+06F9}) digits to ASCII. */
    public static String normalizeArabicDigits(@Nullable String input) {
        if (input == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c >= '\u0660' && c <= '\u0669') {
                sb.append((char) ('0' + (c - '\u0660')));
            } else if (c >= '\u06F0' && c <= '\u06F9') {
                sb.append((char) ('0' + (c - '\u06F0')));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Extracts a plural count from localized labels; returns {@code -1} (never {@code 0}) when unparseable.
     */
    public static int parsePluralCount(@Nullable String label) {
        if (label == null || label.isBlank()) {
            return -1;
        }
        String norm = normalizeArabicDigits(label);
        Matcher m = DIGITS.matcher(norm);
        if (!m.find()) {
            return -1;
        }
        try {
            return Integer.parseInt(m.group());
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    /** Detects bottom-45% Arabic IME element occlusion and Android ANR dialogs from page source. */
    public static MobileHint analyzeMobileDoctorHints(
            @Nullable String pageSource,
            double elementBottomRatio,
            boolean arabicImeOpen
    ) {
        boolean imeOcclusion = arabicImeOpen && elementBottomRatio >= 0.55;
        boolean anrDialog = pageSource != null && pageSource.contains("android:id/aerr_close");
        String summary;
        if (anrDialog) {
            summary = "SYSTEM_ANR_DIALOG_DETECTED";
        } else if (imeOcclusion) {
            summary = "ARABIC_IME_BOTTOM_45PCT_OCCLUSION";
        } else {
            summary = "OK";
        }
        return new MobileHint(imeOcclusion, anrDialog, summary);
    }

    /** Validates OS-to-artifact compatibility ({@code TOOL-001} fail-fast seat guard). */
    public static PreflightResult validateOsArtifact(@Nullable String os, @Nullable String artifactPath) {
        if (os == null || artifactPath == null || artifactPath.isBlank()) {
            return new PreflightResult(false, "TOOL-001", "Missing OS or artifact path");
        }
        String uOs = os.trim().toUpperCase(Locale.ROOT);
        String low = artifactPath.trim().toLowerCase(Locale.ROOT);
        if ("ANDROID".equals(uOs) && (low.endsWith(".apk") || low.endsWith(".aab"))) {
            return new PreflightResult(true, "OK", "Android artifact matches OS");
        }
        if ("IOS".equals(uOs) && (low.endsWith(".ipa") || low.endsWith(".app"))) {
            return new PreflightResult(true, "OK", "iOS artifact matches OS");
        }
        return new PreflightResult(false, "TOOL-001",
                "OS/artifact mismatch: os=" + uOs + " artifact=" + artifactPath);
    }

    /** Returns {@code true} when an exception cause chain indicates infrastructure outage (DNS/connect/socket hang up). */
    public static boolean shouldTripInfraStop(@Nullable Throwable error) {
        Throwable cur = error;
        int depth = 0;
        while (cur != null && depth < 8) {
            if (cur instanceof UnknownHostException || cur instanceof ConnectException) {
                return true;
            }
            String msg = cur.getMessage();
            if (msg != null && msg.toLowerCase(Locale.ROOT).contains("socket hang up")) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    /** Computes lowercase SHA-256 hex digest of {@code data}. */
    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /** Decides whether {@code testId} may skip based on an artifact SHA-256 match in {@code passedStoreHashes}. */
    public static PassedStoreDecision evaluatePassedStoreSkip(
            @Nullable String testId,
            byte @Nullable [] artifactBytes,
            @Nullable Map<String, String> passedStoreHashes
    ) {
        if (testId == null || testId.isBlank() || artifactBytes == null || artifactBytes.length == 0) {
            return new PassedStoreDecision(false, "MISSING_ARTIFACT", "");
        }
        String digest = sha256Hex(artifactBytes);
        String stored = passedStoreHashes == null ? null : passedStoreHashes.get(testId);
        if (stored != null && stored.equalsIgnoreCase(digest)) {
            return new PassedStoreDecision(true, "ARTIFACT_HASH_MATCH", digest);
        }
        return new PassedStoreDecision(false, "HASH_MISMATCH_OR_NEW", digest);
    }

    /** Builds the staging write-intercept safety badge. */
    public static WriteInterceptBadge buildWriteInterceptBadge(boolean interceptEnabled) {
        if (interceptEnabled) {
            return new WriteInterceptBadge(WRITE_INTERCEPT_BADGE, true, "STAGING SAFE: NEVER_FORWARD_WRITES");
        }
        return new WriteInterceptBadge("PASSTHROUGH", false, "WARN: WRITES UNGUARDED");
    }

    /** Computes lowercase SHA-256 hex digest of a UTF-8 string. */
    public static String digestUtf8(@Nullable String value) {
        return sha256Hex((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
    }
}
