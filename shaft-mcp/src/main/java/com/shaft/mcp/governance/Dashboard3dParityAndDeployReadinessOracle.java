package com.shaft.mcp.governance;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room pure-JDK 17 Wave UDB oracle verifying 3D WebGL/WCAG dashboard resilience,
 * OKLCH website-to-dashboard brand token parity, and deploy-readiness data honesty.
 *
 * <p>All floating-point checks fail closed on {@code NaN} and non-finite values.
 */
public final class Dashboard3dParityAndDeployReadinessOracle {

    /** Maximum permitted perceptual color distance in OKLab/OKLCH units between website and dashboard tokens. */
    public static final double MAX_DELTA_E_OK = 0.02;

    /** Minimum permitted WCAG 1.4.11 non-text contrast ratio for graphical dashboard indicators. */
    public static final double MIN_NON_TEXT_CONTRAST = 3.0;

    /** Maximum permitted payload size in bytes for hero or dashboard image assets. */
    public static final int MAX_IMAGE_BYTES = 350_000;

    /** Required color token names that must exist as valid six-digit hex values on both surfaces. */
    public static final Set<String> REQUIRED_COLOR_TOKENS =
            Set.of("surface.bg", "surface.card", "text.primary", "accent.primary");

    /** Required non-color style token names that must match exactly across website and dashboard. */
    public static final Set<String> REQUIRED_STYLE_TOKENS = Set.of("radius.card", "font.display");

    private static final int LEGACY_SAPPHIRE_RGB = (0x00 << 16) | (0x55 << 8) | 0x96;
    private static final Set<Integer> PURPLE_SLOP_RGBS =
            Set.of(0x7C3AED, 0x8B5CF6, 0x6366F1, 0xA855F7, 0x9333EA, 0x4F46E5);
    private static final Pattern HEX_COLOR = Pattern.compile("^#[0-9A-Fa-f]{6}$");
    private static final Pattern TAUTOLOGICAL_RLS =
            Pattern.compile("\\bUSING\\s*\\(\\s*true\\s*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SERVICE_ROLE = Pattern.compile("service_role", Pattern.CASE_INSENSITIVE);
    private static final Pattern PLACEHOLDER_KPI = Pattern.compile("\\$45,?231(?:\\.\\d{2})?");

    private Dashboard3dParityAndDeployReadinessOracle() {
    }

    /**
     * Perceptual color represented in cylindrical OKLCH coordinates.
     *
     * @param lightness perceptual lightness component (typically 0.0 to 1.0)
     * @param chroma perceptual chroma magnitude (non-negative)
     * @param hueDegrees hue angle in degrees in {@code [0, 360)}
     */
    public record OklchColor(double lightness, double chroma, double hueDegrees) {
    }

    /**
     * WebGL and WCAG readiness probe captured for a 3D dashboard canvas.
     *
     * @param handlesContextLostAndRestored {@code true} when WebGL context-lost and restore events are handled
     * @param reuploadsShadersNonBlank {@code true} when shaders and buffers re-upload to a non-blank frame after restore
     * @param zeroPerFrameHeadStyleMutation {@code true} when animation frames avoid mutating document head styles
     * @param usesScrollOffsetBoundingBoxRaycast {@code true} when pointer raycasting accounts for scroll-adjusted bounding boxes
     * @param declaresIntrinsicAspectRatio {@code true} when the canvas container declares an intrinsic aspect ratio
     * @param clsScore measured Cumulative Layout Shift score; must be finite and {@code 0.0}
     * @param hasSrOnlyTabularFallback {@code true} when a screen-reader-only tabular data fallback is provided (WCAG 1.1.1)
     * @param nonTextContrastRatio measured WCAG 1.4.11 non-text contrast ratio; must be finite and at least {@link #MIN_NON_TEXT_CONTRAST}
     * @param freezesRotationOnReducedMotion {@code true} when continuous rotation stops under {@code prefers-reduced-motion}
     */
    public record WebGlDashboardProbe(
            boolean handlesContextLostAndRestored,
            boolean reuploadsShadersNonBlank,
            boolean zeroPerFrameHeadStyleMutation,
            boolean usesScrollOffsetBoundingBoxRaycast,
            boolean declaresIntrinsicAspectRatio,
            double clsScore,
            boolean hasSrOnlyTabularFallback,
            double nonTextContrastRatio,
            boolean freezesRotationOnReducedMotion) {
    }

    /**
     * Paired design-token values sampled from the marketing website and the dashboard application.
     *
     * @param tokenName non-null canonical token name
     * @param websiteValue non-null token value rendered on the website
     * @param dashboardValue non-null token value rendered in the dashboard
     */
    public record BrandTokenPair(String tokenName, String websiteValue, String dashboardValue) {

        /**
         * Validates that all token pair fields are non-null.
         *
         * @param tokenName non-null canonical token name
         * @param websiteValue non-null website token value
         * @param dashboardValue non-null dashboard token value
         */
        public BrandTokenPair {
            Objects.requireNonNull(tokenName, "tokenName");
            Objects.requireNonNull(websiteValue, "websiteValue");
            Objects.requireNonNull(dashboardValue, "dashboardValue");
        }
    }

    /**
     * Deployment image, security header, RLS, bundle-env, and empty-state KPI probe.
     *
     * @param hasResponsiveSrcset {@code true} when responsive {@code srcset} variants are emitted
     * @param naturalWidthPx decoded natural image width in pixels
     * @param clientWidthPx rendered client slot width in pixels
     * @param devicePixelRatio viewport device pixel ratio; must be finite and strictly positive
     * @param imageBytes image transfer size in bytes; must be in {@code (0, MAX_IMAGE_BYTES]}
     * @param authCacheControlHeader {@code Cache-Control} header on authenticated responses, may be {@code null}
     * @param rlsPolicyMetadata serialized Row Level Security policy metadata, may be {@code null}
     * @param clientBundleEnvSnippet excerpt of client-exposed environment keys, may be {@code null}
     * @param connectedSourceCount count of live connected data sources
     * @param emptyStateKpiText rendered KPI text shown when {@code connectedSourceCount == 0}, may be {@code null}
     */
    public record DeployReadinessProbe(
            boolean hasResponsiveSrcset,
            int naturalWidthPx,
            int clientWidthPx,
            double devicePixelRatio,
            int imageBytes,
            @Nullable String authCacheControlHeader,
            @Nullable String rlsPolicyMetadata,
            @Nullable String clientBundleEnvSnippet,
            int connectedSourceCount,
            @Nullable String emptyStateKpiText) {
    }

    /**
     * Immutable audit report produced by
     * {@link #evaluate(WebGlDashboardProbe, List, DeployReadinessProbe)}.
     *
     * @param passed {@code true} when no violations were recorded
     * @param maxDeltaEOk maximum OKLCH delta-E measured across valid required color tokens
     * @param violations unmodifiable list of violation codes
     */
    public record AuditReport(boolean passed, double maxDeltaEOk, List<String> violations) {

        /**
         * Creates an audit report with an unmodifiable defensive copy of {@code violations}.
         *
         * @param passed {@code true} when no violations were recorded
         * @param maxDeltaEOk maximum OKLCH delta-E measured across valid required color tokens
         * @param violations non-null list of violation codes
         */
        public AuditReport {
            violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
        }
    }

    /**
     * Evaluates WebGL/WCAG resilience, website-to-dashboard token parity, and deploy readiness.
     *
     * @param webGl non-null WebGL and WCAG probe
     * @param tokens non-null list of brand token pairs
     * @param deploy non-null deploy readiness probe
     * @return immutable {@link AuditReport} summarizing pass status, maximum delta-E OK, and violations
     * @throws NullPointerException if {@code webGl}, {@code tokens}, {@code deploy}, or any token entry is {@code null}
     */
    public static AuditReport evaluate(
            WebGlDashboardProbe webGl, List<BrandTokenPair> tokens, DeployReadinessProbe deploy) {
        Objects.requireNonNull(webGl, "webGl");
        List<BrandTokenPair> safeTokens = List.copyOf(Objects.requireNonNull(tokens, "tokens"));
        Objects.requireNonNull(deploy, "deploy");
        List<String> v = new ArrayList<>();
        auditWebGl(webGl, v);
        double maxDe = auditTokens(safeTokens, v);
        auditDeploy(deploy, v);
        return new AuditReport(v.isEmpty(), maxDe, v);
    }

    private static void auditWebGl(WebGlDashboardProbe p, List<String> v) {
        auditWebGlRendering(p, v);
        auditWebGlAccessibility(p, v);
    }

    private static void auditWebGlRendering(WebGlDashboardProbe p, List<String> v) {
        if (!p.handlesContextLostAndRestored() || !p.reuploadsShadersNonBlank()) {
            v.add("WEBGL_CONTEXT_RECOVERY");
        }
        if (!p.zeroPerFrameHeadStyleMutation()) {
            v.add("WEBGL_HEAD_STYLE_CHURN");
        }
        if (!p.usesScrollOffsetBoundingBoxRaycast()) {
            v.add("WEBGL_RAYCAST_OFFSET");
        }
        if (hasInvalidWebGlCls(p)) {
            v.add("WEBGL_CLS_ZERO");
        }
    }

    private static boolean hasInvalidWebGlCls(WebGlDashboardProbe p) {
        return !p.declaresIntrinsicAspectRatio()
                || !Double.isFinite(p.clsScore())
                || Math.abs(p.clsScore()) > 0.0;
    }

    private static void auditWebGlAccessibility(WebGlDashboardProbe p, List<String> v) {
        if (!p.hasSrOnlyTabularFallback()) {
            v.add("WCAG_1_1_1_FALLBACK");
        }
        if (!Double.isFinite(p.nonTextContrastRatio()) || p.nonTextContrastRatio() < MIN_NON_TEXT_CONTRAST) {
            v.add("WCAG_1_4_11_CONTRAST");
        }
        if (!p.freezesRotationOnReducedMotion()) {
            v.add("WCAG_REDUCED_MOTION");
        }
    }

    private static double auditTokens(List<BrandTokenPair> tokens, List<String> v) {
        Map<String, BrandTokenPair> byName = indexTokens(tokens, v);
        double maxDe = auditColorTokens(byName, v);
        auditStyleTokens(byName, v);
        return maxDe;
    }

    private static Map<String, BrandTokenPair> indexTokens(List<BrandTokenPair> tokens, List<String> v) {
        LinkedHashMap<String, BrandTokenPair> mutable = new LinkedHashMap<>();
        for (BrandTokenPair pair : tokens) {
            String key = pair.tokenName().trim().toLowerCase(Locale.ROOT);
            if (mutable.putIfAbsent(key, pair) != null) {
                v.add("TOKEN_DUPLICATE: " + key);
            }
        }
        return Map.copyOf(mutable);
    }

    private static double auditColorTokens(Map<String, BrandTokenPair> byName, List<String> v) {
        double maxDe = 0.0;
        for (String name : REQUIRED_COLOR_TOKENS) {
            double dE = auditSingleColorToken(name, byName.get(name), v);
            if (dE > maxDe) {
                maxDe = dE;
            }
        }
        return maxDe;
    }

    private static double auditSingleColorToken(String name, @Nullable BrandTokenPair p, List<String> v) {
        if (p == null) {
            v.add("TOKEN_MISSING: " + name);
            return 0.0;
        }
        if (!isHex6(p.websiteValue()) || !isHex6(p.dashboardValue())) {
            v.add("TOKEN_HEX_INVALID: " + name);
            return 0.0;
        }
        checkRgb(name, "web", parseRgb(p.websiteValue()), v);
        checkRgb(name, "dash", parseRgb(p.dashboardValue()), v);
        double dE = deltaEOk(hexToOklch(p.websiteValue()), hexToOklch(p.dashboardValue()));
        if (dE > MAX_DELTA_E_OK) {
            v.add(String.format(Locale.ROOT, "TOKEN_PARITY_DRIFT: %s dE=%.4f > %.2f", name, dE, MAX_DELTA_E_OK));
        }
        return dE;
    }

    private static void auditStyleTokens(Map<String, BrandTokenPair> byName, List<String> v) {
        for (String name : REQUIRED_STYLE_TOKENS) {
            BrandTokenPair p = byName.get(name);
            if (p == null) {
                v.add("TOKEN_MISSING: " + name);
                continue;
            }
            String w = p.websiteValue().trim();
            if (w.isEmpty() || !w.equals(p.dashboardValue().trim())) {
                v.add("TOKEN_STYLE_DRIFT: " + name);
            }
        }
    }

    private static void checkRgb(String name, String side, int rgb, List<String> v) {
        if (rgb == LEGACY_SAPPHIRE_RGB) {
            v.add("TOKEN_LEGACY_HEX: " + side + " " + name);
        }
        if (PURPLE_SLOP_RGBS.contains(rgb)) {
            v.add("TOKEN_PURPLE_SLOP: " + side + " " + name);
        }
    }

    private static void auditDeploy(DeployReadinessProbe d, List<String> v) {
        auditDeployMediaAndCache(d, v);
        auditDeploySecurityAndHonesty(d, v);
    }

    private static void auditDeployMediaAndCache(DeployReadinessProbe d, List<String> v) {
        if (hasInvalidImageBounds(d)) {
            v.add("DEPLOY_IMAGE_BOUNDS");
        }
        String cache = nonNull(d.authCacheControlHeader()).toLowerCase(Locale.ROOT);
        if (!cache.contains("no-store")) {
            v.add("DEPLOY_CACHE_CONTROL");
        }
    }

    private static void auditDeploySecurityAndHonesty(DeployReadinessProbe d, List<String> v) {
        if (TAUTOLOGICAL_RLS.matcher(nonNull(d.rlsPolicyMetadata())).find()) {
            v.add("DEPLOY_RLS_TAUTOLOGY");
        }
        if (SERVICE_ROLE.matcher(nonNull(d.clientBundleEnvSnippet())).find()) {
            v.add("DEPLOY_SERVICE_ROLE_LEAK");
        }
        if (hasDishonestEmptyState(d)) {
            v.add("DATA_STATE_HONESTY");
        }
    }

    private static boolean hasDishonestEmptyState(DeployReadinessProbe d) {
        if (d.connectedSourceCount() != 0) {
            return false;
        }
        String kpi = nonNull(d.emptyStateKpiText()).trim();
        return PLACEHOLDER_KPI.matcher(kpi).find() || !kpi.contains("0.0%");
    }

    private static String nonNull(@Nullable String value) {
        return value == null ? "" : value;
    }

    private static boolean hasInvalidImageBounds(DeployReadinessProbe d) {
        if (!Double.isFinite(d.devicePixelRatio()) || d.devicePixelRatio() <= 0.0) {
            return true;
        }
        if (!d.hasResponsiveSrcset() || d.clientWidthPx() <= 0
                || d.imageBytes() <= 0 || d.imageBytes() > MAX_IMAGE_BYTES) {
            return true;
        }
        double clampedDpr = Math.max(1.0, Math.min(2.0, d.devicePixelRatio()));
        long minNat = Math.round(d.clientWidthPx() * clampedDpr);
        return d.naturalWidthPx() < minNat;
    }

    /**
     * Converts a six-digit {@code #RRGGBB} hexadecimal color string into OKLCH coordinates.
     *
     * @param hex six-digit hexadecimal color string starting with {@code #} (leading/trailing whitespace ignored)
     * @return corresponding {@link OklchColor}
     * @throws IllegalArgumentException if {@code hex} is {@code null} or does not match {@code #RRGGBB}
     */
    public static OklchColor hexToOklch(String hex) {
        if (!isHex6(hex)) {
            throw new IllegalArgumentException("Expected #RRGGBB hex");
        }
        int rgb = parseRgb(hex);
        double r = lin(((rgb >> 16) & 0xFF) / 255.0);
        double g = lin(((rgb >> 8) & 0xFF) / 255.0);
        double b = lin((rgb & 0xFF) / 255.0);
        double l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
        double m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
        double s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
        double okL = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s;
        double okA = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s;
        double okB = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s;
        double h = Math.toDegrees(Math.atan2(okB, okA));
        return new OklchColor(okL, Math.hypot(okA, okB), h < 0.0 ? h + 360.0 : h);
    }

    /**
     * Computes the Euclidean perceptual distance (delta-E OK) between two OKLCH colors.
     *
     * @param c1 non-null first OKLCH color with finite components
     * @param c2 non-null second OKLCH color with finite components
     * @return non-negative Euclidean distance in OKLab space
     * @throws NullPointerException if {@code c1} or {@code c2} is {@code null}
     * @throws IllegalArgumentException if any component of {@code c1} or {@code c2} is non-finite
     */
    public static double deltaEOk(OklchColor c1, OklchColor c2) {
        Objects.requireNonNull(c1, "c1");
        Objects.requireNonNull(c2, "c2");
        validateFiniteOklch(c1, "c1");
        validateFiniteOklch(c2, "c2");
        double h1 = Math.toRadians(c1.hueDegrees());
        double h2 = Math.toRadians(c2.hueDegrees());
        double dL = c1.lightness() - c2.lightness();
        double dA = c1.chroma() * Math.cos(h1) - c2.chroma() * Math.cos(h2);
        double dB = c1.chroma() * Math.sin(h1) - c2.chroma() * Math.sin(h2);
        return Math.hypot(Math.hypot(dL, dA), dB);
    }

    private static void validateFiniteOklch(OklchColor c, String name) {
        if (!Double.isFinite(c.lightness()) || !Double.isFinite(c.chroma()) || !Double.isFinite(c.hueDegrees())) {
            throw new IllegalArgumentException(name + " components must be finite");
        }
    }

    private static boolean isHex6(@Nullable String s) {
        return s != null && HEX_COLOR.matcher(s.trim()).matches();
    }

    private static int parseRgb(String s) {
        return Integer.parseInt(s.trim().substring(1), 16);
    }

    private static double lin(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
