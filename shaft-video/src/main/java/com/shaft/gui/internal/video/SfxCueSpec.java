package com.shaft.gui.internal.video;

import java.util.Objects;
import java.util.Set;

/**
 * Immutable {@code ce-sfx-manifest/v1} cue specification separating perceptual {@code sync.at}
 * from acoustic peak timing.
 *
 * @param id non-blank cue identifier
 * @param sha256 expected SHA-256 hex digest of the WAV asset
 * @param spdxLicense SPDX license identifier (e.g., {@code "CC0-1.0"})
 * @param syncAtSec perceptual sync offset in seconds from asset start ({@code >= 0.0})
 * @param meets sync semantics token (one of {@link #VALID_MEETS})
 * @param playbackRate positive playback speed multiplier ({@code > 0.0})
 * @param firstTransientOffsetSec finite transient calibration offset in seconds
 * @param underVoiceoverDb target ducking gain under narration in {@code [-8.0, -1.0]} dB
 * @param maxDriftMs positive maximum allowable AV drift tolerance in milliseconds
 */
public record SfxCueSpec(
        String id,
        String sha256,
        String spdxLicense,
        double syncAtSec,
        String meets,
        double playbackRate,
        double firstTransientOffsetSec,
        double underVoiceoverDb,
        double maxDriftMs) {

    /** Default maximum allowable AV sync drift in milliseconds (~1 frame at 30 fps). */
    public static final double DEFAULT_MAX_DRIFT_MS = 33.4;
    /** Supported perceptual sync alignment tokens for {@code ce-sfx-manifest/v1}. */
    public static final Set<String> VALID_MEETS =
            Set.of("instant", "action-start", "move-peak", "arrival", "release");

    /** Validates required cue fields and numeric bounds. */
    public SfxCueSpec {
        requireNonBlank(id, "id");
        requireNonBlank(sha256, "sha256");
        requireNonBlank(spdxLicense, "spdxLicense");
        Objects.requireNonNull(meets, "meets");
        if (!VALID_MEETS.contains(meets)) {
            throw new IllegalArgumentException("Unsupported sync.meets: " + meets);
        }
        requireFiniteMin(syncAtSec, 0.0, false, "syncAtSec");
        requireFiniteMin(playbackRate, 0.0, true, "playbackRate");
        requireFinite(firstTransientOffsetSec, "firstTransientOffsetSec");
        requireFiniteInRange(underVoiceoverDb, -8.0, -1.0, "underVoiceoverDb");
        requireFiniteMin(maxDriftMs, 0.0, true, "maxDriftMs");
    }

    private static void requireNonBlank(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static void requireFinite(double value, String name) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException(name + " invalid");
        }
    }

    private static void requireFiniteMin(double value, double min, boolean strict, String name) {
        boolean below = strict ? value <= min : value < min;
        if (!Double.isFinite(value) || below) {
            throw new IllegalArgumentException(name + " invalid");
        }
    }

    private static void requireFiniteInRange(double value, double min, double max, String name) {
        if (!Double.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException(name + " must be in [" + min + ", " + max + "] dB");
        }
    }
}
