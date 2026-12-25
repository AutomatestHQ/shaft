package com.shaft.gui.internal.mobile;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Android 14-16 VirtualDisplay preflight doctor parsing {@code dumpsys display} and
 * {@code dumpsys window} to reap orphan virtual displays, negotiate API 34-36 safe flags,
 * and classify {@code FLAG_SECURE} black frames.
 */
public final class AndroidVirtualDisplayDoctor {
    private static final Pattern VIRTUAL_DISPLAY_ID = Pattern.compile(
            "mDisplayId=(\\d+)[^\\n]*?(?:VIRTUAL|virtual|shaft-vd)");
    private static final Pattern WINDOW_SECURE_FLAG = Pattern.compile("FLAG_SECURE");

    private AndroidVirtualDisplayDoctor() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Negotiated virtual-display flag recommendation for an Android API level.
     *
     * @param apiLevel Android SDK level
     * @param usePublicFlag whether {@code VIRTUAL_DISPLAY_FLAG_PUBLIC} is safe
     * @param requireTrustedDisplay whether API 34-36 trusted display fallback applies
     * @param recommendedFlags flag expression string
     */
    public record DisplayFlagPlan(
            int apiLevel, boolean usePublicFlag, boolean requireTrustedDisplay, String recommendedFlags) {
    }

    /**
     * Parses {@code dumpsys display} output to locate orphaned SHAFT/virtual display ids.
     *
     * @param dumpsysDisplay raw {@code adb shell dumpsys display} text
     * @return ordered list of virtual display ids
     */
    public static List<Integer> findOrphanVirtualDisplays(String dumpsysDisplay) {
        if (dumpsysDisplay == null || dumpsysDisplay.isBlank()) {
            return List.of();
        }
        List<Integer> ids = new ArrayList<>();
        Matcher matcher = VIRTUAL_DISPLAY_ID.matcher(dumpsysDisplay);
        while (matcher.find()) {
            ids.add(Integer.parseInt(matcher.group(1)));
        }
        return List.copyOf(ids);
    }

    /**
     * Negotiates API 34-36 safe VirtualDisplay flags avoiding {@code SecurityException}.
     *
     * @param apiLevel Android SDK integer (for example {@code 34}, {@code 35}, {@code 36})
     * @return safe flag plan
     */
    public static DisplayFlagPlan negotiateFlags(int apiLevel) {
        if (apiLevel >= 34) {
            return new DisplayFlagPlan(apiLevel, false, true,
                    "VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY|VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR");
        }
        return new DisplayFlagPlan(apiLevel, true, false,
                "VIRTUAL_DISPLAY_FLAG_PUBLIC|VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR");
    }

    /**
     * Classifies whether a captured frame is likely blanked by {@code FLAG_SECURE}.
     *
     * @param frame captured frame
     * @param dumpsysWindow raw {@code adb shell dumpsys window} text
     * @return {@code true} when window declares {@code FLAG_SECURE} and frame is uniformly black
     */
    public static boolean isFlagSecureBlackFrame(BufferedImage frame, String dumpsysWindow) {
        if (frame == null || dumpsysWindow == null || !WINDOW_SECURE_FLAG.matcher(dumpsysWindow).find()) {
            return false;
        }
        int stepX = Math.max(1, frame.getWidth() / 16);
        int stepY = Math.max(1, frame.getHeight() / 16);
        for (int y = 0; y < frame.getHeight(); y += stepY) {
            for (int x = 0; x < frame.getWidth(); x += stepX) {
                int rgb = frame.getRGB(x, y) & 0x00FFFFFF;
                if (rgb != 0) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Throws {@link FlagSecureSurfaceException} when {@code frame} is blanked by Android
     * {@code FLAG_SECURE} according to {@code dumpsysWindow}.
     *
     * @param frame captured frame
     * @param dumpsysWindow raw {@code adb shell dumpsys window} text
     * @throws FlagSecureSurfaceException when {@code FLAG_SECURE} blanked the captured surface
     */
    public static void assertNotFlagSecure(BufferedImage frame, String dumpsysWindow) {
        if (isFlagSecureBlackFrame(frame, dumpsysWindow)) {
            throw new FlagSecureSurfaceException(
                    "Android surface capture blanked by WindowManager.LayoutParams.FLAG_SECURE");
        }
    }
}
