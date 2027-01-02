package com.shaft.mcp.motion;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Clean-room pure-JDK 17 WebShot determinism and semantic override anchor oracle for SHAFT MCP.
 *
 * <p>Provides deterministic frame-index snapping, SHA-256 hex digesting, two-pass digest drift
 * checks, DOM override anchor drift detection, and 9:16 vertical safe-zone bounds validation.
 */
public final class WebShotDeterminismAndOverrideOracle {

    /** Minimum WCAG 2.1 AA contrast ratio for normal-sized text. */
    public static final double WCAG_AA_MIN_CONTRAST = 4.5;

    /** Inclusive minimum horizontal coordinate of the 1080x1920 vertical safe zone in pixels. */
    public static final double SAFE_X_MIN = 72.0;

    /** Inclusive maximum horizontal coordinate of the 1080x1920 vertical safe zone in pixels. */
    public static final double SAFE_X_MAX = 1008.0;

    /** Inclusive minimum vertical coordinate of the 1080x1920 vertical safe zone in pixels. */
    public static final double SAFE_Y_MIN = 339.0;

    /** Inclusive maximum vertical coordinate of the 1080x1920 vertical safe zone in pixels. */
    public static final double SAFE_Y_MAX = 1581.0;

    private WebShotDeterminismAndOverrideOracle() {
    }

    /**
     * Snaps a timestamp in seconds to the nearest integer frame index at the given frame rate.
     *
     * @param timeSeconds non-negative finite timestamp in seconds
     * @param fps positive frame rate in frames per second
     * @return nearest integer frame index
     * @throws IllegalArgumentException if {@code fps <= 0}, {@code timeSeconds} is non-finite or
     *     negative, or the resulting frame index overflows {@code int}
     */
    public static int snapFrameIndex(double timeSeconds, int fps) {
        if (!Double.isFinite(timeSeconds) || timeSeconds < 0.0 || fps <= 0) {
            throw new IllegalArgumentException("fps must be > 0 and timeSeconds must be finite and >= 0");
        }
        double scaled = timeSeconds * fps;
        if (!Double.isFinite(scaled)) {
            throw new IllegalArgumentException("timeSeconds * fps must be finite");
        }
        long frame = Math.round(scaled);
        if (frame > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("frame index overflows int");
        }
        return (int) frame;
    }

    /**
     * Computes the lowercase hexadecimal SHA-256 digest of a UTF-8 string.
     *
     * @param text non-null input text to hash
     * @return 64-character lowercase hexadecimal SHA-256 digest
     * @throws NullPointerException if {@code text} is {@code null}
     * @throws IllegalStateException if the SHA-256 algorithm is unavailable in the runtime
     */
    public static String sha256Hex(String text) {
        Objects.requireNonNull(text, "text");
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * Compares two frame-digest passes element by element using null-safe equality.
     *
     * @param pass1 non-null list of frame digests from the first capture pass
     * @param pass2 non-null list of frame digests from the second capture pass
     * @return unmodifiable list of mismatch identifiers formatted as {@code frame:<index>}
     * @throws NullPointerException if {@code pass1} or {@code pass2} is {@code null}
     * @throws IllegalArgumentException if {@code pass1} and {@code pass2} differ in size
     */
    public static List<String> verifyTwoPassDigests(List<String> pass1, List<String> pass2) {
        Objects.requireNonNull(pass1, "pass1");
        Objects.requireNonNull(pass2, "pass2");
        if (pass1.size() != pass2.size()) {
            throw new IllegalArgumentException("pass sizes must match");
        }
        List<String> mismatches = new ArrayList<>();
        for (int i = 0; i < pass1.size(); i++) {
            if (!Objects.equals(pass1.get(i), pass2.get(i))) {
                mismatches.add("frame:" + i);
            }
        }
        return List.copyOf(mismatches);
    }

    /**
     * Identifies semantic override anchors whose current DOM text digest differs from expectation
     * or is absent from {@code domTexts}.
     *
     * @param domTexts non-null map of anchor identifiers to current DOM text values
     * @param expectedHashes non-null map of anchor identifiers to expected lowercase SHA-256 hex digests
     * @return unmodifiable list of anchor identifiers that drifted or are missing
     * @throws NullPointerException if {@code domTexts} or {@code expectedHashes} is {@code null}
     */
    public static List<String> findDriftedAnchors(
            Map<String, String> domTexts, Map<String, String> expectedHashes) {
        Objects.requireNonNull(domTexts, "domTexts");
        Objects.requireNonNull(expectedHashes, "expectedHashes");
        List<String> drifted = new ArrayList<>();
        for (Map.Entry<String, String> entry : expectedHashes.entrySet()) {
            String key = entry.getKey();
            String actual = domTexts.get(key);
            if (actual == null || !Objects.equals(sha256Hex(actual), entry.getValue())) {
                drifted.add(key);
            }
        }
        return List.copyOf(drifted);
    }

    /**
     * Checks whether a bounding box lies completely within the configured vertical safe zone.
     *
     * <p>Returns {@code false} if any coordinate is non-finite or the box is inverted
     * ({@code x0 > x1} or {@code y0 > y1}).
     *
     * @param x0 left edge coordinate in pixels
     * @param y0 top edge coordinate in pixels
     * @param x1 right edge coordinate in pixels
     * @param y1 bottom edge coordinate in pixels
     * @return {@code true} if the bounding box is finite, non-inverted, and inside the safe zone
     */
    public static boolean isWithinSafeZone(double x0, double y0, double x1, double y1) {
        return Double.isFinite(x0) && Double.isFinite(y0) && Double.isFinite(x1) && Double.isFinite(y1)
                && x0 <= x1 && y0 <= y1
                && x0 >= SAFE_X_MIN && x1 <= SAFE_X_MAX && y0 >= SAFE_Y_MIN && y1 <= SAFE_Y_MAX;
    }
}
