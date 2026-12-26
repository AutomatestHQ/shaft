package com.shaft.mcp.design;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Pure-JDK 17 (+0 Maven deps) design-system contract oracle for shaft-mcp:
 * mechanical kebab theme-target verification, dual-theme light-dark() WCAG 2.2
 * and blank-template hydration gate, 4-edge container bleed, RTL logical props,
 * and WAI-ARIA layer / boolean naming assertions.
 */
public final class AstryxDesignSystemContractOracle {

    private static final Map<String, String> PLURAL_CONTAINERS = Map.of(
            "TabList", "tab",
            "BreadcrumbList", "breadcrumb",
            "RadioGroup", "radio");

    private static final Map<String, String> SHARED_PRIMITIVES = Map.of(
            "Indicator", "checkbox-indicator");

    private static final List<String> REQUIRED_BLEED_VARS = List.of(
            "--container-padding-inline-start",
            "--container-padding-inline-end",
            "--container-padding-block-start",
            "--container-padding-block-end");

    private static final Set<String> NON_OVERLAY_COMPONENTS = Set.of(
            "Button", "Card", "Badge", "Text", "Heading", "ProgressBar");

    private static final Pattern HEX_6_PATTERN = Pattern.compile("^[0-9a-fA-F]{6}$");
    private static final Pattern PX_VALUE_PATTERN = Pattern.compile("^-?\\d+(?:\\.\\d+)?px$");
    private static final Pattern BOOLEAN_PROP_PREFIX_PATTERN = Pattern.compile("^(?:is|has|allow|default)[A-Z].*$");
    private static final Pattern NON_ALNUM_PATTERN = Pattern.compile("[^A-Za-z0-9]");

    private AstryxDesignSystemContractOracle() {
    }

    public record ThemeTargetVerdict(boolean valid, String expectedSelector, String code) {
    }

    public record TemplateHydrationVerdict(
            boolean valid,
            double lightContrast,
            double darkContrast,
            boolean passesAa,
            boolean passesAaa,
            List<String> errors) {
        public TemplateHydrationVerdict {
            errors = List.copyOf(Objects.requireNonNull(errors, "errors"));
        }
    }

    /** Converts a camelCase or mixed identifier to mechanical kebab-case. */
    public static String toMechanicalKebab(String name) {
        String trimmed = Objects.requireNonNull(name, "name").trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Identifier cannot be empty");
        }
        StringBuilder sb = new StringBuilder(trimmed.length() + 8);
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (Character.isUpperCase(ch)) {
                boolean prevLowerOrDigit = i > 0
                        && (Character.isLowerCase(trimmed.charAt(i - 1))
                        || Character.isDigit(trimmed.charAt(i - 1)));
                boolean nextLowerAfterUpper = i > 0
                        && Character.isUpperCase(trimmed.charAt(i - 1))
                        && i + 1 < trimmed.length()
                        && Character.isLowerCase(trimmed.charAt(i + 1));
                if ((prevLowerOrDigit || nextLowerAfterUpper)
                        && sb.length() > 0
                        && sb.charAt(sb.length() - 1) != '-') {
                    sb.append('-');
                }
                sb.append(Character.toLowerCase(ch));
            } else if (Character.isLetterOrDigit(ch)) {
                sb.append(Character.toLowerCase(ch));
            } else if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '-') {
                sb.append('-');
            }
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '-') {
            sb.setLength(sb.length() - 1);
        }
        if (sb.length() == 0) {
            throw new IllegalArgumentException("Identifier has no alphanumeric characters: " + name);
        }
        return sb.toString();
    }

    /** Verifies a theme target selector against mechanical kebab and container-alias rules. */
    public static ThemeTargetVerdict verifyThemeTargetSelector(
            String prefix,
            String componentName,
            @Nullable String partName,
            String candidateTarget) {
        String cleanPrefix = toMechanicalKebab(prefix);
        String comp = Objects.requireNonNull(componentName, "componentName").trim();
        String baseSlug;
        String pluralSlug = PLURAL_CONTAINERS.get(comp);
        String sharedSlug = SHARED_PRIMITIVES.get(comp);
        if (pluralSlug != null) {
            baseSlug = pluralSlug;
        } else if (sharedSlug != null) {
            baseSlug = sharedSlug;
        } else {
            baseSlug = toMechanicalKebab(comp);
        }
        String partSlug;
        String partCompact;
        if (partName == null || partName.isBlank()) {
            partSlug = "";
            partCompact = "";
        } else {
            partSlug = toMechanicalKebab(partName);
            partCompact = NON_ALNUM_PATTERN.matcher(partName.trim()).replaceAll("").toLowerCase(Locale.ROOT);
        }
        String expected = cleanPrefix + "-" + baseSlug + (partSlug.isEmpty() ? "" : "-" + partSlug);
        String candidate = Objects.requireNonNull(candidateTarget, "candidateTarget").trim();
        if (candidate.startsWith(".")) {
            candidate = candidate.substring(1);
        }
        if (candidate.equals(expected)) {
            return new ThemeTargetVerdict(true, expected, "OK");
        }
        boolean aliased = pluralSlug != null || sharedSlug != null;
        String compCompact = aliased
                ? baseSlug
                : NON_ALNUM_PATTERN.matcher(comp).replaceAll("").toLowerCase(Locale.ROOT);
        boolean compIsCompound = !aliased && baseSlug.contains("-");
        boolean partIsCompound = partSlug.contains("-");
        String compOnlyRunTogether = cleanPrefix + "-" + compCompact
                + (partSlug.isEmpty() ? "" : "-" + partSlug);
        String partOnlyRunTogether = cleanPrefix + "-" + baseSlug
                + (partCompact.isEmpty() ? "" : "-" + partCompact);
        String bothRunTogether = cleanPrefix + "-" + compCompact
                + (partCompact.isEmpty() ? "" : "-" + partCompact);
        if ((compIsCompound && candidate.equals(compOnlyRunTogether))
                || (partIsCompound && candidate.equals(partOnlyRunTogether))
                || ((compIsCompound || partIsCompound) && candidate.equals(bothRunTogether))) {
            return new ThemeTargetVerdict(false, expected, "SILENT_RUN_TOGETHER_COMPOUND_TARGET");
        }
        return new ThemeTargetVerdict(false, expected, "THEME_TARGET_MISMATCH");
    }

    private static double channelLuminance(int byteVal) {
        double s = byteVal / 255.0;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    /** Computes WCAG 2.2 relative luminance for a 6-digit sRGB hex color. */
    public static double relativeLuminance(String hexColor) {
        String h = Objects.requireNonNull(hexColor, "hexColor").trim();
        if (h.startsWith("#")) {
            h = h.substring(1);
        }
        if (!HEX_6_PATTERN.matcher(h).matches()) {
            throw new IllegalArgumentException("Expected 6-digit hex color: " + hexColor);
        }
        int r = Integer.parseInt(h.substring(0, 2), 16);
        int g = Integer.parseInt(h.substring(2, 4), 16);
        int b = Integer.parseInt(h.substring(4, 6), 16);
        return 0.2126 * channelLuminance(r) + 0.7152 * channelLuminance(g) + 0.0722 * channelLuminance(b);
    }

    /** Computes WCAG 2.2 contrast ratio between foreground and background hex colors. */
    public static double contrastRatio(String fgHex, String bgHex) {
        double l1 = relativeLuminance(fgHex);
        double l2 = relativeLuminance(bgHex);
        return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
    }

    /** Audits template hydration count, dual-theme token parity, and WCAG 2.2 AA/AAA contrast. */
    public static TemplateHydrationVerdict auditDualThemeAndTemplateHydration(
            String templateId,
            int mountedInteractiveNodes,
            String lightFgHex,
            String lightBgHex,
            String darkFgHex,
            String darkBgHex,
            boolean hasLightTokens,
            boolean hasDarkTokens) {
        Objects.requireNonNull(templateId, "templateId");
        List<String> errs = new ArrayList<>();
        if (mountedInteractiveNodes <= 0) {
            errs.add("BLANK_TEMPLATE_HYDRATION_FAILURE:" + templateId);
        }
        if (!hasLightTokens) {
            errs.add("MISSING_LIGHT_THEME_PARITY");
        }
        if (!hasDarkTokens) {
            errs.add("MISSING_DARK_THEME_PARITY");
        }
        double lc = contrastRatio(lightFgHex, lightBgHex);
        double dc = contrastRatio(darkFgHex, darkBgHex);
        boolean aa = lc >= 4.5 && dc >= 4.5;
        boolean aaa = lc >= 7.0 && dc >= 7.0;
        if (!aa) {
            errs.add("WCAG_22_AA_CONTRAST_FAILURE");
        }
        return new TemplateHydrationVerdict(errs.isEmpty(), lc, dc, aa, aaa, errs);
    }

    /** Audits required 4-edge container bleed pixel vars and rejects physical directional props. */
    public static List<String> auditContainerBleedAndRtlLogicalProps(
            Map<String, String> computedVars,
            List<String> propNames) {
        Map<String, String> safeVars = Map.copyOf(Objects.requireNonNull(computedVars, "computedVars"));
        List<String> safeProps = List.copyOf(Objects.requireNonNull(propNames, "propNames"));
        List<String> errs = new ArrayList<>();
        for (String req : REQUIRED_BLEED_VARS) {
            String val = safeVars.get(req);
            if (val == null || !PX_VALUE_PATTERN.matcher(val.trim()).matches()) {
                errs.add("MISSING_BLEED_VAR:" + req);
            }
        }
        for (String prop : safeProps) {
            if (hasPhysicalDirectionToken(prop)) {
                errs.add("PHYSICAL_DIRECTIONAL_PROP:" + prop);
            }
        }
        return List.copyOf(errs);
    }

    /** Audits boolean prop prefixes, overlay-only onOpenChange usage, and accessible labels. */
    public static List<String> auditComponentApiAndAriaConventions(
            String componentName,
            boolean managesOverlayLayer,
            List<String> booleanProps,
            List<String> callbackProps,
            boolean interactive,
            boolean hasAccessibleLabel) {
        String comp = Objects.requireNonNull(componentName, "componentName").trim();
        List<String> errs = new ArrayList<>();
        for (String bp : List.copyOf(Objects.requireNonNull(booleanProps, "booleanProps"))) {
            if (!BOOLEAN_PROP_PREFIX_PATTERN.matcher(bp).matches()) {
                errs.add("UNPREFIXED_BOOLEAN_PROP:" + bp);
            }
        }
        for (String cb : List.copyOf(Objects.requireNonNull(callbackProps, "callbackProps"))) {
            if ("onOpenChange".equals(cb) && (!managesOverlayLayer || NON_OVERLAY_COMPONENTS.contains(comp))) {
                errs.add("FORBIDDEN_ON_OPEN_CHANGE_ON_NON_LAYER:" + comp);
            }
        }
        if (interactive && !hasAccessibleLabel) {
            errs.add("INTERACTIVE_MISSING_ACCESSIBLE_LABEL:" + comp);
        }
        return List.copyOf(errs);
    }

    private static boolean hasPhysicalDirectionToken(String prop) {
        String trimmed = prop.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        boolean hasAlnum = false;
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isLetterOrDigit(trimmed.charAt(i))) {
                hasAlnum = true;
                break;
            }
        }
        if (!hasAlnum) {
            return false;
        }
        String kebab = toMechanicalKebab(trimmed);
        int start = 0;
        while (start <= kebab.length()) {
            int dash = kebab.indexOf('-', start);
            int end = dash < 0 ? kebab.length() : dash;
            String token = kebab.substring(start, end);
            if ("left".equals(token) || "right".equals(token)) {
                return true;
            }
            if (dash < 0) {
                break;
            }
            start = dash + 1;
        }
        return false;
    }
}
