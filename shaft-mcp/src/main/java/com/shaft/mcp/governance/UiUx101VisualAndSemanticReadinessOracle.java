package com.shaft.mcp.governance;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room pure-JDK 17 SHAFT MCP and OculiX verification oracle for all 10 UI/UX 101
 * visual-semantic readiness primitives ({@code OG01..ST10}, +0 Maven dependencies).
 */
public final class UiUx101VisualAndSemanticReadinessOracle {

    private static final String BASE83 =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~";
    private static final Set<String> VAGUE_CTAS =
            Set.of("submit", "click here", "more", "learn more", "ok", "yes", "invalid input", "error");
    private static final List<String> BOILERPLATE_PREFIXES =
            List.of("welcome to ", "are you sure you want to ", "please note that ", "in order to ");
    private static final Pattern RAW_COLOR_LEAK = Pattern.compile(
            "(?:[:\\s,(]#[0-9a-fA-F]{3}(?:[0-9a-fA-F]|[0-9a-fA-F]{3}(?:[0-9a-fA-F]{2})?)?(?![0-9a-fA-F-])"
                    + "|\\b(?:rgba?|hsla?|oklch|oklab|hwb|lch|lab|color)\\s*\\("
                    + "|var\\(\\s*--primitive-)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HEX_6_PATTERN = Pattern.compile("^[0-9A-Fa-f]{6}$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Set<String> NON_PUBLIC_HOSTS =
            Set.of("localhost", "127.0.0.1", "0.0.0.0", "::1", "[::1]", "169.254.169.254");

    private UiUx101VisualAndSemanticReadinessOracle() {
    }

    /**
     * Single-pass UI/UX 101 surface observation across primitives {@code OG01..ST10}.
     *
     * @param ogImageUrl Open Graph image URL (must be HTTPS)
     * @param ogWidth Open Graph image width in pixels (expected {@code 1200})
     * @param ogHeight Open Graph image height in pixels (expected {@code 630})
     * @param ogTitle Open Graph title (non-blank, &lt;= 60 characters)
     * @param twitterCard Twitter card type (expected {@code summary_large_image})
     * @param gazeConvergesOnCta whether portrait/directional gaze converges on the primary CTA
     * @param rtlLogicalMirrored whether directional layout mirrors cleanly under RTL
     * @param hasResponsiveSrcsetAndSizes whether responsive {@code srcset} and {@code sizes} are declared
     * @param naturalWidthPx decoded image intrinsic width in pixels
     * @param clientWidthPx rendered CSS width in pixels
     * @param devicePixelRatio display device pixel ratio
     * @param primaryCtaLabel primary CTA text (verb + object, non-vague)
     * @param errorMicrocopy error recovery text (cause + remedy, &gt;= 4 words)
     * @param iconCentroidResidualPx optical centroid residual in pixels (expected {@code [0.0, 0.5]})
     * @param interactiveStatesCovered count of interactive states covered (expected &gt;= 8)
     * @param minHitTargetPx minimum interactive hit-target size in CSS pixels (expected &gt;= 40.0)
     * @param focusRingContrast WCAG 2.2 SC 1.4.11 focus-ring contrast ratio (expected &gt;= 3.0)
     * @param heroHeading primary hero heading (front-loaded, no boilerplate prefix)
     * @param blurHashPlaceholder Base83 BlurHash LQIP token
     * @param aspectRatioLocked whether media container declares intrinsic aspect ratio
     * @param cumulativeLayoutShift observed CLS score (expected {@code [0.0, 0.0001]})
     * @param tabularNumsEnabled whether live counters/timers use {@code tabular-nums}
     * @param componentCssRule component CSS rule checked for raw color or {@code --primitive-*} leaks
     * @param fgHex foreground 6-digit hex color
     * @param bgHex background 6-digit hex color
     */
    public record SurfaceProbe(
            @Nullable String ogImageUrl,
            int ogWidth,
            int ogHeight,
            @Nullable String ogTitle,
            @Nullable String twitterCard,
            boolean gazeConvergesOnCta,
            boolean rtlLogicalMirrored,
            boolean hasResponsiveSrcsetAndSizes,
            int naturalWidthPx,
            int clientWidthPx,
            double devicePixelRatio,
            @Nullable String primaryCtaLabel,
            @Nullable String errorMicrocopy,
            double iconCentroidResidualPx,
            int interactiveStatesCovered,
            double minHitTargetPx,
            double focusRingContrast,
            @Nullable String heroHeading,
            @Nullable String blurHashPlaceholder,
            boolean aspectRatioLocked,
            double cumulativeLayoutShift,
            boolean tabularNumsEnabled,
            @Nullable String componentCssRule,
            String fgHex,
            String bgHex) {
    }

    /**
     * Immutable UI/UX 101 readiness audit verdict.
     *
     * @param passed {@code true} when all 10 primitives pass
     * @param passedPrimitives count of passing primitives in {@code [0, 10]}
     * @param contrastRatio computed sRGB WCAG 2.2 contrast ratio for {@code fgHex/bgHex}
     * @param failedCodes immutable list of failing primitive codes ({@code OG01..ST10})
     */
    public record AuditReport(boolean passed, int passedPrimitives, double contrastRatio, List<String> failedCodes) {

        /** Defensively copies {@code failedCodes} into an unmodifiable list. */
        public AuditReport {
            failedCodes = List.copyOf(Objects.requireNonNull(failedCodes, "failedCodes"));
        }
    }

    /**
     * Computes exact sRGB WCAG 2.2 relative luminance for a 6-digit hex color.
     *
     * @param hex 6-digit sRGB hex color (with or without leading {@code #})
     * @return relative luminance in {@code [0.0, 1.0]}
     */
    public static double srgbRelativeLuminance(String hex) {
        String clean = Objects.requireNonNull(hex, "hex").trim();
        if (clean.startsWith("#")) {
            clean = clean.substring(1);
        }
        if (!HEX_6_PATTERN.matcher(clean).matches()) {
            throw new IllegalArgumentException("Expected 6-digit hex color, got: " + hex);
        }
        int r = Integer.parseInt(clean.substring(0, 2), 16);
        int g = Integer.parseInt(clean.substring(2, 4), 16);
        int b = Integer.parseInt(clean.substring(4, 6), 16);
        return 0.2126 * channelToLinear(r) + 0.7152 * channelToLinear(g) + 0.0722 * channelToLinear(b);
    }

    private static double channelToLinear(int channel) {
        double v = channel / 255.0;
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    /**
     * Computes the sRGB WCAG 2.2 contrast ratio between foreground and background hex colors.
     *
     * @param fgHex foreground 6-digit hex color
     * @param bgHex background 6-digit hex color
     * @return contrast ratio in {@code [1.0, 21.0]}
     */
    public static double wcagContrastRatio(String fgHex, String bgHex) {
        double l1 = srgbRelativeLuminance(fgHex);
        double l2 = srgbRelativeLuminance(bgHex);
        return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
    }

    /**
     * Computes the Shoelace area-moment optical centroid nudge {@code +W_tri / 6} for a play triangle
     * centered inside a circular button ({@code +D / 12} when {@code triangleWidthRatio == 0.5}).
     *
     * @param buttonDiameterPx button diameter in CSS pixels (must be finite and positive)
     * @param triangleWidthRatio ratio of triangle width to button diameter (must be finite and positive)
     * @return rightward optical offset in pixels
     */
    public static double playTriangleOpticalNudgePx(double buttonDiameterPx, double triangleWidthRatio) {
        if (!Double.isFinite(buttonDiameterPx) || !Double.isFinite(triangleWidthRatio)
                || buttonDiameterPx <= 0.0 || triangleWidthRatio <= 0.0) {
            throw new IllegalArgumentException("Button diameter and ratio must be positive");
        }
        double nudge = (buttonDiameterPx / 6.0) * triangleWidthRatio;
        if (!Double.isFinite(nudge)) {
            throw new IllegalArgumentException("Computed optical nudge overflows finite double range");
        }
        return nudge;
    }

    /**
     * Validates a Base83 BlurHash token's alphabet, component grid header, and exact payload length.
     *
     * @param token candidate BlurHash string
     * @return {@code true} when {@code token} is a syntactically valid Base83 BlurHash
     */
    public static boolean isValidBase83BlurHash(@Nullable String token) {
        if (token == null || token.length() < 6) {
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            if (BASE83.indexOf(token.charAt(i)) < 0) {
                return false;
            }
        }
        int flag = BASE83.indexOf(token.charAt(0));
        int nx = (flag % 9) + 1;
        int ny = (flag / 9) + 1;
        return ny <= 9 && token.length() == 4 + 2 * nx * ny;
    }

    /**
     * Evaluates all 10 UI/UX 101 visual-semantic readiness primitives ({@code OG01..ST10}) in a single pass.
     *
     * @param probe surface telemetry snapshot
     * @return immutable {@link AuditReport}
     */
    public static AuditReport evaluate(SurfaceProbe probe) {
        Objects.requireNonNull(probe, "probe");
        List<String> failed = new ArrayList<>();
        recordIfFailed(failed, "OG01", passesOg01(probe));
        recordIfFailed(failed, "GZ02", probe.gazeConvergesOnCta() && probe.rtlLogicalMirrored());
        recordIfFailed(failed, "HD03", passesHd03(probe));
        recordIfFailed(failed, "MC04", passesMc04(probe));
        recordIfFailed(failed, "OC05", passesOc05(probe));
        recordIfFailed(failed, "AF06", passesAf06(probe));
        recordIfFailed(failed, "FL07", passesFl07(probe));
        recordIfFailed(failed, "BH08",
                isValidBase83BlurHash(probe.blurHashPlaceholder()) && probe.aspectRatioLocked());
        recordIfFailed(failed, "LS09", passesLs09(probe));
        double ratio = wcagContrastRatio(probe.fgHex(), probe.bgHex());
        recordIfFailed(failed, "ST10", passesSt10(probe, ratio));
        return new AuditReport(failed.isEmpty(), 10 - failed.size(), ratio, failed);
    }

    private static void recordIfFailed(List<String> failed, String code, boolean passed) {
        if (!passed) {
            failed.add(code);
        }
    }

    private static boolean passesOg01(SurfaceProbe p) {
        String title = p.ogTitle();
        return isValidPublicHttpsUrl(p.ogImageUrl())
                && p.ogWidth() == 1200
                && p.ogHeight() == 630
                && title != null
                && !title.isBlank()
                && title.length() <= 60
                && "summary_large_image".equals(p.twitterCard());
    }

    private static boolean isValidPublicHttpsUrl(@Nullable String url) {
        if (url == null || url.isBlank() || WHITESPACE.matcher(url).find()) {
            return false;
        }
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            return "https".equalsIgnoreCase(uri.getScheme())
                    && host != null
                    && !host.isBlank()
                    && !NON_PUBLIC_HOSTS.contains(host.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean passesHd03(SurfaceProbe p) {
        if (!p.hasResponsiveSrcsetAndSizes()
                || p.clientWidthPx() <= 0
                || !Double.isFinite(p.devicePixelRatio())
                || p.devicePixelRatio() <= 0.0) {
            return false;
        }
        double targetDpr = Math.min(2.0, Math.max(1.0, p.devicePixelRatio()));
        return p.naturalWidthPx() >= Math.round(p.clientWidthPx() * targetDpr);
    }

    private static boolean passesMc04(SurfaceProbe p) {
        String rawCta = p.primaryCtaLabel();
        String rawErr = p.errorMicrocopy();
        if (rawCta == null || rawErr == null) {
            return false;
        }
        String ctaNorm = normalizeWhitespaceLower(rawCta);
        if (ctaNorm.isEmpty() || VAGUE_CTAS.contains(ctaNorm) || WHITESPACE.split(ctaNorm, -1).length < 2) {
            return false;
        }
        String errTrimmed = rawErr.trim();
        return !errTrimmed.isEmpty() && WHITESPACE.split(errTrimmed, -1).length >= 4;
    }

    private static boolean passesOc05(SurfaceProbe p) {
        double residual = p.iconCentroidResidualPx();
        return Double.isFinite(residual) && residual >= 0.0 && residual <= 0.5;
    }

    private static boolean passesAf06(SurfaceProbe p) {
        return p.interactiveStatesCovered() >= 8
                && Double.isFinite(p.minHitTargetPx()) && p.minHitTargetPx() >= 40.0
                && Double.isFinite(p.focusRingContrast()) && p.focusRingContrast() >= 3.0;
    }

    private static boolean passesFl07(SurfaceProbe p) {
        String rawHeading = p.heroHeading();
        if (rawHeading == null) {
            return false;
        }
        String headNorm = normalizeWhitespaceLower(rawHeading);
        if (headNorm.isEmpty()) {
            return false;
        }
        for (String pref : BOILERPLATE_PREFIXES) {
            if (headNorm.startsWith(pref) || headNorm.equals(pref.trim())) {
                return false;
            }
        }
        return true;
    }

    private static String normalizeWhitespaceLower(String value) {
        return WHITESPACE.matcher(value.trim()).replaceAll(" ").toLowerCase(Locale.ROOT);
    }

    private static boolean passesLs09(SurfaceProbe p) {
        double cls = p.cumulativeLayoutShift();
        return Double.isFinite(cls) && cls >= 0.0 && cls <= 0.0001 && p.tabularNumsEnabled();
    }

    private static boolean passesSt10(SurfaceProbe p, double ratio) {
        String css = p.componentCssRule();
        return css != null && !css.isBlank() && !RAW_COLOR_LEAK.matcher(css).find() && ratio >= 4.5;
    }
}
