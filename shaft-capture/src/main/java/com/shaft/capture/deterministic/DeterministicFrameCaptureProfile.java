package com.shaft.capture.deterministic;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Clean-room 3-layer deterministic HTML/CSS/Canvas/video frame-capture profile (+0 Maven runtime deps).
 *
 * <p>Distills verified browser determinism and security invariants:
 * <ul>
 *   <li>Exact rational frame-clock {@code frameIndex * fpsDen / fpsNum} preserving NTSC fractional
 *       rates ({@code 30000/1001}, {@code 24000/1001}, {@code 60000/1001}) without integer FPS drift.</li>
 *   <li>Deterministic {@code mulberry32(seed ^ frameIndex)} virtual PRNG bootstrap snippet so lazy
 *       tween evaluations stay bit-reproducible under out-of-order frame seeks.</li>
 *   <li>Cross-OS headless Chromium launch flags (Linux {@code BeginFrame} vs macOS/Windows
 *       {@code --disable-partial-raster} fallback + low-core {@code --shaft-render-concurrency=1} clamp).</li>
 *   <li>CSS custom-property identifier injection guard and loopback {@code Host}-header DNS-rebinding gate.</li>
 * </ul>
 */
public final class DeterministicFrameCaptureProfile {
    private static final Pattern SAFE_CSS_VAR_ID = Pattern.compile("^--?[A-Za-z_][A-Za-z0-9_-]{0,63}$");
    private static final int MAX_CSS_VAR_LENGTH = 66;
    private static final int MAX_PORT = 65_535;
    private static final int LOW_CORE_THRESHOLD = 2;

    private DeterministicFrameCaptureProfile() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Computes the exact rational timestamp in seconds for {@code frameIndex} without rounding
     * {@code fpsNum / fpsDen} to an integer frame rate first.
     *
     * @param frameIndex zero-based frame index (must be {@code >= 0})
     * @param fpsNum positive rational frame-rate numerator (e.g., {@code 30000})
     * @param fpsDen positive rational frame-rate denominator (e.g., {@code 1001})
     * @return exact timestamp in seconds
     */
    public static double frameTimeSeconds(long frameIndex, int fpsNum, int fpsDen) {
        if (frameIndex < 0L) {
            throw new IllegalArgumentException("frameIndex must be >= 0");
        }
        if (fpsNum <= 0 || fpsDen <= 0) {
            throw new IllegalArgumentException("fpsNum and fpsDen must be > 0");
        }
        return ((double) frameIndex * (double) fpsDen) / (double) fpsNum;
    }

    /**
     * Pure-Java mirror of the browser-injected {@code mulberry32(seed ^ frame)} PRNG step in {@code [0.0, 1.0)}.
     *
     * @param baseSeed 32-bit base PRNG seed
     * @param frameIndex sought frame index folded into the seed
     * @return deterministic pseudo-random double in {@code [0.0, 1.0)}
     */
    public static double mulberry32Sample(int baseSeed, long frameIndex) {
        int a = (baseSeed ^ (int) (frameIndex ^ (frameIndex >>> 32))) + 0x6D2B79F5;
        int t = a;
        t = (t ^ (t >>> 15)) * (t | 1);
        t ^= t + ((t ^ (t >>> 7)) * (t | 61));
        long unsigned = Integer.toUnsignedLong(t ^ (t >>> 14));
        return (double) unsigned / 4_294_967_296.0d;
    }

    /**
     * Generates a self-contained preload JavaScript snippet pinning virtual time and PRNG state for a sought frame.
     *
     * @param baseSeed 32-bit base PRNG seed
     * @param fpsNum positive rational frame-rate numerator
     * @param fpsDen positive rational frame-rate denominator
     * @return self-contained JavaScript IIFE exposing {@code window.__shaftSeekFrame(f)}
     */
    public static String buildVirtualFrameClockPreloadJs(int baseSeed, int fpsNum, int fpsDen) {
        if (fpsNum <= 0 || fpsDen <= 0) {
            throw new IllegalArgumentException("fpsNum and fpsDen must be > 0");
        }
        return "(function(){const S=" + baseSeed + ",N=" + fpsNum + ",D=" + fpsDen + ";"
                + "function mb32(a){return function(){a|=0;a=a+0x6D2B79F5|0;"
                + "let t=Math.imul(a^a>>>15,1|a);t=t+Math.imul(t^t>>>7,61|t)^t;"
                + "return((t^t>>>14)>>>0)/4294967296;};}"
                + "window.__shaftSeekFrame=function(f){const idx=Number.isFinite(f)?Math.max(0,Math.floor(f)):0;"
                + "const sec=(idx*D)/N;window.__SHAFT_VIRTUAL_TIME_MS__=sec*1000.0;"
                + "Math.random=mb32(S^idx);return sec;};})();";
    }

    /**
     * Builds deterministic Chromium raster and compositor launch flags across Linux, macOS, and Windows.
     *
     * @param osName operating system name (may be {@code null})
     * @param availableCpuCores available logical CPU core count
     * @return immutable list of Chromium CLI flags
     */
    public static List<String> chromiumDeterministicFlags(@Nullable String osName, int availableCpuCores) {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        List<String> flags = new ArrayList<>();
        flags.add("--font-render-hinting=none");
        flags.add("--disable-lcd-text");
        flags.add("--force-color-profile=srgb");
        flags.add("--force-device-scale-factor=1");
        flags.add("--run-all-compositor-stages-before-draw");
        flags.add("--disable-threaded-animation");
        flags.add("--disable-checker-imaging");
        flags.add("--disable-image-animation-resync");
        if (os.contains("linux")) {
            flags.add("--deterministic-mode");
            flags.add("--enable-begin-frame-control");
        } else {
            flags.add("--disable-partial-raster");
        }
        if (availableCpuCores <= LOW_CORE_THRESHOLD) {
            flags.add("--shaft-render-concurrency=1");
        }
        return List.copyOf(flags);
    }

    /**
     * Rejects CSS custom-property identifiers containing {@code :}, {@code ;}, braces, whitespace,
     * control characters, or characters outside {@code ^--?[A-Za-z_][A-Za-z0-9_-]{0,63}$}.
     *
     * @param variableId candidate CSS variable identifier
     * @return {@code true} when {@code variableId} is safe to emit into a CSS declaration
     */
    public static boolean isSafeCssVariableId(@Nullable String variableId) {
        if (variableId == null || variableId.isEmpty() || variableId.length() > MAX_CSS_VAR_LENGTH) {
            return false;
        }
        if (containsControlOrCssDelimiter(variableId)) {
            return false;
        }
        return SAFE_CSS_VAR_ID.matcher(variableId).matches();
    }

    /**
     * Enforces strict loopback {@code Host}-header validation ({@code 127.0.0.1:<port>},
     * {@code localhost:<port>}, or {@code [::1]:<port>}) to block DNS rebinding, IPv6 zone-ID
     * smuggling, and CRLF header injection against local preview and capture listeners.
     *
     * @param hostHeader HTTP {@code Host} header value
     * @param expectedPort bound local listener TCP port ({@code 1..65535})
     * @return {@code true} only when the header matches an exact loopback host and expected port
     */
    public static boolean isTrustedLoopbackHostHeader(@Nullable String hostHeader, int expectedPort) {
        if (hostHeader == null || hostHeader.isEmpty() || expectedPort <= 0 || expectedPort > MAX_PORT) {
            return false;
        }
        if (containsControlOrSpaceSmuggling(hostHeader)) {
            return false;
        }
        String normalized = hostHeader.strip().toLowerCase(Locale.ROOT);
        return normalized.equals("127.0.0.1:" + expectedPort)
                || normalized.equals("localhost:" + expectedPort)
                || normalized.equals("[::1]:" + expectedPort);
    }

    private static boolean containsControlOrCssDelimiter(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c == 0x7F || c == ':' || c == ';' || c == '{' || c == '}' || Character.isWhitespace(c)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsControlOrSpaceSmuggling(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '%') {
                return true;
            }
        }
        return false;
    }
}
