package com.shaft.mcp;

import java.util.Locale;
import java.util.Objects;

/**
 * Pure-JDK coordinate, Retina backing-scale, Dynamic Island safe-area, and Simulator keyboard
 * readiness oracle for iOS, iPadOS, and macOS automation across SHAFT and ChaosControl.
 */
public final class AppleSimulatorAndRetinaCoordinateOracle {

    /** Maximum wait budget in milliseconds for iOS 18.5 Simulator kbd cold-boot readiness. */
    public static final int SIMULATOR_KBD_MAX_WAIT_MS = 35_000;

    /** Minimum swipe distance in logical points required for non-accidental iOS scroll gestures. */
    public static final int MIN_IOS_SWIPE_DISTANCE_PT = 120;

    /** Minimum swipe duration in milliseconds required for deterministic XCUITest inertia control. */
    public static final int MIN_IOS_SWIPE_DURATION_MS = 180;

    private AppleSimulatorAndRetinaCoordinateOracle() {
    }

    /**
     * Immutable logical-point and physical-pixel coordinate mapping result.
     *
     * @param pointX logical X coordinate in Apple UIKit/AppKit points
     * @param pointY logical Y coordinate in Apple UIKit/AppKit points
     * @param pixelX physical framebuffer top-left X pixel origin ({@code pointX * backingScaleFactor})
     * @param pixelY physical framebuffer top-left Y pixel origin ({@code pointY * backingScaleFactor})
     * @param insideSafeArea whether the target point avoids horizontal and vertical safe-area insets
     */
    public record MappedApplePoint(
            int pointX,
            int pointY,
            int pixelX,
            int pixelY,
            boolean insideSafeArea) {
    }

    /**
     * Maps normalized [0.0..1.0] coordinates onto Apple logical points and Retina physical pixels
     * ({@code @1x/@2x/@3x}) while checking vertical (portrait) Dynamic Island top inset and Home
     * Indicator bottom inset safety. Physical pixels use the top-left origin of the mapped logical
     * point ({@code point * backingScaleFactor}).
     *
     * @param normX normalized X coordinate in [0.0, 1.0]
     * @param normY normalized Y coordinate in [0.0, 1.0]
     * @param logicalWidthPt logical viewport width in points
     * @param logicalHeightPt logical viewport height in points
     * @param backingScaleFactor Retina scale factor (1, 2, or 3)
     * @param topSafeInsetPt top vertical safe-area inset in points
     * @param bottomSafeInsetPt bottom vertical safe-area inset in points
     * @return mapped logical/physical point and vertical safe-area verdict
     * @throws IllegalArgumentException if coordinates, dimensions, scale factor, or insets are invalid
     */
    public static MappedApplePoint mapNormalizedToAppleRetina(
            double normX,
            double normY,
            int logicalWidthPt,
            int logicalHeightPt,
            int backingScaleFactor,
            int topSafeInsetPt,
            int bottomSafeInsetPt) {
        return mapNormalizedToAppleRetina(
                normX, normY, logicalWidthPt, logicalHeightPt,
                backingScaleFactor, topSafeInsetPt, bottomSafeInsetPt, 0, 0);
    }

    /**
     * Maps normalized [0.0..1.0] coordinates onto Apple logical points and Retina physical pixels
     * ({@code @1x/@2x/@3x}) while checking both vertical (top/bottom) and horizontal (left/right)
     * safe-area insets for portrait and landscape Dynamic Island or notch viewports. Physical
     * pixels use the top-left origin of the mapped logical point ({@code point * backingScaleFactor}).
     *
     * @param normX normalized X coordinate in [0.0, 1.0]
     * @param normY normalized Y coordinate in [0.0, 1.0]
     * @param logicalWidthPt logical viewport width in points
     * @param logicalHeightPt logical viewport height in points
     * @param backingScaleFactor Retina scale factor (1, 2, or 3)
     * @param topSafeInsetPt top vertical safe-area inset in points
     * @param bottomSafeInsetPt bottom vertical safe-area inset in points
     * @param leftSafeInsetPt left horizontal safe-area inset in points
     * @param rightSafeInsetPt right horizontal safe-area inset in points
     * @return mapped logical/physical point and combined safe-area verdict
     * @throws IllegalArgumentException if coordinates, dimensions, scale factor, or insets are invalid
     */
    public static MappedApplePoint mapNormalizedToAppleRetina(
            double normX,
            double normY,
            int logicalWidthPt,
            int logicalHeightPt,
            int backingScaleFactor,
            int topSafeInsetPt,
            int bottomSafeInsetPt,
            int leftSafeInsetPt,
            int rightSafeInsetPt) {
        requireUnitCoordinate(normX);
        requireUnitCoordinate(normY);
        requireValidScale(backingScaleFactor);
        requirePositiveScaledDimension(logicalWidthPt, backingScaleFactor);
        requirePositiveScaledDimension(logicalHeightPt, backingScaleFactor);
        requireValidInsets(topSafeInsetPt, bottomSafeInsetPt, logicalHeightPt, "height");
        requireValidInsets(leftSafeInsetPt, rightSafeInsetPt, logicalWidthPt, "width");
        int ptX = toLogicalPoint(normX, logicalWidthPt);
        int ptY = toLogicalPoint(normY, logicalHeightPt);
        boolean safe = isWithinSafeArea(ptX, logicalWidthPt, leftSafeInsetPt, rightSafeInsetPt)
                && isWithinSafeArea(ptY, logicalHeightPt, topSafeInsetPt, bottomSafeInsetPt);
        return new MappedApplePoint(ptX, ptY, ptX * backingScaleFactor, ptY * backingScaleFactor, safe);
    }

    private static int toLogicalPoint(double normalized, int logicalDimensionPt) {
        long maxIndex = (long) logicalDimensionPt - 1L;
        long rounded = Math.round(normalized * maxIndex);
        return (int) Math.max(0L, Math.min(maxIndex, rounded));
    }

    private static void requireUnitCoordinate(double value) {
        if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
            throw new IllegalArgumentException("Normalized coordinates must be finite within [0.0, 1.0]");
        }
    }

    private static void requirePositiveScaledDimension(int dim, int scale) {
        if (dim <= 0) {
            throw new IllegalArgumentException("Logical dimensions must be positive");
        }
        if ((long) dim * scale > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Scaled framebuffer dimensions exceed integer range");
        }
    }

    private static void requireValidScale(int scale) {
        if (scale < 1 || scale > 3) {
            throw new IllegalArgumentException("Retina backingScaleFactor must be 1, 2, or 3");
        }
    }

    private static void requireValidInsets(int leadingInset, int trailingInset, int dimensionPt, String axis) {
        if (leadingInset < 0 || trailingInset < 0) {
            throw new IllegalArgumentException("Safe-area insets must be non-negative");
        }
        if ((long) leadingInset + (long) trailingInset >= dimensionPt) {
            throw new IllegalArgumentException("Safe-area insets leave no safe viewport " + axis);
        }
    }

    private static boolean isWithinSafeArea(int pt, int dimensionPt, int leadingInset, int trailingInset) {
        return pt >= leadingInset && pt <= (dimensionPt - 1 - trailingInset);
    }

    /**
     * Evaluates whether a headless iOS 18.5+ Simulator on hosted macos-15 CI is ready for text
     * typing assertions without hitting the {@code com.apple.keyboard.services} cold-boot race.
     *
     * @param bootStatusFinished whether {@code simctl bootstatus -b} exited 0
     * @param kbdServiceLoaded whether {@code com.apple.keyboard.services} is running
     * @param elapsedWaitMs elapsed post-boot wait time in milliseconds
     * @param platformName target platform name; only {@code "ios-simulator"} (trimmed via
     *     {@link String#strip()}, case-insensitive via {@link Locale#ROOT}) is accepted as ready
     * @return {@code true} when typing assertions may proceed deterministically
     * @throws NullPointerException if {@code platformName} is null
     */
    public static boolean isSimulatorKeyboardReady(
            boolean bootStatusFinished,
            boolean kbdServiceLoaded,
            int elapsedWaitMs,
            String platformName) {
        Objects.requireNonNull(platformName, "platformName");
        if (elapsedWaitMs < 0 || elapsedWaitMs > SIMULATOR_KBD_MAX_WAIT_MS) {
            return false;
        }
        if (!"ios-simulator".equals(platformName.strip().toLowerCase(Locale.ROOT))) {
            return false;
        }
        return bootStatusFinished && kbdServiceLoaded;
    }
}
