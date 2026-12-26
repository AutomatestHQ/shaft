package com.shaft.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic Motion Studio, Caliber SVG and WebGL Frame-Timing Visual QA Validator (MDS-SH-E1).
 * Pure JDK utility (+0 Maven dependencies) enforcing zero-CLS SVG invariants, Lottie expression
 * quarantine (CWE-95), WebGL/R3F frame-time and GPU context budgets, and media track sync drift.
 */
public final class MotionStudioVisualQaValidator {

    private static final Pattern VIEWBOX_SEP = Pattern.compile("[\\s,]+");
    private static final Pattern STYLE_BLOCK = Pattern.compile("<style\\b[^>]*>([\\s\\S]*?)</style>", Pattern.CASE_INSENSITIVE);
    private static final Pattern NON_ROOT_TEXT_BLOCK = Pattern.compile(
            "<(?:style|title|desc|text)\\b[^>]*>[\\s\\S]*?</(?:style|title|desc|text)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern MEDIA_DUAL_THEME = Pattern.compile(
            "@media[^{]*prefers-color-scheme", Pattern.CASE_INSENSITIVE);
    private static final Pattern DANGEROUS_TAG = Pattern.compile("<(?:script|foreignobject)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern EVENT_HANDLER_ATTR = Pattern.compile("<[^>]*?\\son[a-z]+\\s*=", Pattern.CASE_INSENSITIVE);
    private static final Pattern DANGEROUS_URI = Pattern.compile("javascript\\s*:|data\\s*:\\s*image/svg\\+xml", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_ENTITY = Pattern.compile("&#(x[0-9a-fA-F]+|\\d+);?");
    private static final Pattern LEGACY_RGB_BRAND = Pattern.compile(
            "rgba?\\s*\\(\\s*0(?:\\s*,\\s*|\\s+)85(?:\\s*,\\s*|\\s+)150(?:\\s*[,/]\\s*[0-9.]+%?)?\\s*\\)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LOTTIE_EXPRESSION_FIELD = Pattern.compile("\"x\"\\s*:\\s*\"[^\"]+\"");
    private static final Pattern LOTTIE_STR_CONCAT = Pattern.compile("\"([^\"]*)\"\\s*\\+\\s*\"([^\"]*)\"");
    private static final Pattern LOTTIE_DYNAMIC_CALL = Pattern.compile(
            "\\b(?:function|settimeout|setinterval|import)\\s*\\(|\\beval\\s*(?:\\?\\.\\s*)?[(]|\\$bm_rt"
                    + "|\\bconstructor\\s*(?:\\.\\s*constructor|\\[\\s*[\"']constructor[\"']\\s*])"
                    + "|\\[\\s*[\"']eval[\"']\\s*]");
    private static final String FORBIDDEN_LEGACY_BRAND_HEX = "#005596";

    private MotionStudioVisualQaValidator() {
    }

    /** Caliber Design System v2.0 brand scope governing {@code #005596} Krypton Sapphire usage. */
    public enum BrandScope {
        /** SHAFT Engine surfaces: {@code #005596} Krypton Sapphire is permitted. */
        SHAFT,
        /** Automatest corporate/docs surfaces: {@code #005596} Krypton Sapphire is permitted. */
        AUTOMATEST,
        /** Chaos* product surfaces: {@code #005596} Krypton Sapphire is forbidden. */
        CHAOS
    }

    public record ValidationResult(boolean passed, List<String> violations) {
        public ValidationResult {
            violations = List.copyOf(violations);
        }
    }

    /** Validates Caliber v2.0 SVG invariants using the strict {@link BrandScope#CHAOS} palette rule. */
    public static ValidationResult validateCaliberSvg(String svgMarkup) {
        return validateCaliberSvg(svgMarkup, BrandScope.CHAOS);
    }

    /**
     * Validates Caliber v2.0 SVG zero-CLS root {@code viewBox}, dual-theme style, palette, and script safety.
     * Under Caliber v2.0, {@code #005596} (Krypton Sapphire) is permitted for {@link BrandScope#SHAFT}
     * and {@link BrandScope#AUTOMATEST}, and rejected for {@link BrandScope#CHAOS} (and {@code null}).
     */
    public static ValidationResult validateCaliberSvg(String svgMarkup, BrandScope brandScope) {
        List<String> issues = new ArrayList<>();
        String stripped = stripXmlComments(svgMarkup == null ? "" : svgMarkup);
        BrandScope scope = brandScope == null ? BrandScope.CHAOS : brandScope;
        if (scope == BrandScope.CHAOS) {
            String low = stripped.toLowerCase(Locale.ROOT);
            if (low.contains(FORBIDDEN_LEGACY_BRAND_HEX) || LEGACY_RGB_BRAND.matcher(stripped).find()) {
                issues.add("LEGACY_HEX_FORBIDDEN: #005596 is banned on Chaos surfaces under Caliber v2.0");
            }
        }
        checkViewBox(stripped, issues);
        if (!hasDualThemeStyle(stripped)) {
            issues.add("SVG_DUAL_THEME_MISSING: prefers-color-scheme media query required");
        }
        if (hasSvgScriptRisk(stripped)) {
            issues.add("SVG_INLINE_SCRIPT_FORBIDDEN: executable <script>, handlers, or foreignObject prohibited");
        }
        return new ValidationResult(issues.isEmpty(), issues);
    }

    /** Validates Lottie JSON payloads against CWE-95 expression and dynamic script execution tokens. */
    public static ValidationResult validateLottiePayload(String lottieJson) {
        List<String> issues = new ArrayList<>();
        String raw = lottieJson == null ? "" : lottieJson;
        String decoded = decodeJsonUnicodeEscapes(raw);
        if (LOTTIE_EXPRESSION_FIELD.matcher(raw).find() || LOTTIE_EXPRESSION_FIELD.matcher(decoded).find()) {
            issues.add("LOTTIE_EXPRESSION_FORBIDDEN: non-empty 'x' expression triggers CWE-95 eval risk (#2927/#3196)");
        }
        if (hasDynamicCode(raw) || hasDynamicCode(decoded)) {
            issues.add("LOTTIE_DYNAMIC_CODE_FORBIDDEN: dynamic script tokens detected");
        }
        return new ValidationResult(issues.isEmpty(), issues);
    }

    /** Validates WebGL frame-time, active context count, GPU disposal, and A/V sync drift budgets. */
    public static ValidationResult validateWebGlAndMediaTelemetry(
            double p95FrameTimeMs,
            double maxFrameBudgetMs,
            int activeWebGlContexts,
            int unfreedGpuResources,
            double audioVideoDriftMs,
            double maxAllowedDriftMs) {
        List<String> issues = new ArrayList<>();
        if (exceedsBudget(p95FrameTimeMs, maxFrameBudgetMs)) {
            issues.add("WEBGL_FRAME_BUDGET_INVALID: p95=" + p95FrameTimeMs + "ms, budget=" + maxFrameBudgetMs + "ms");
        }
        if (activeWebGlContexts > 4 || activeWebGlContexts < 0) {
            issues.add("WEBGL_CONTEXT_CAP_INVALID: activeWebGlContexts=" + activeWebGlContexts);
        }
        if (unfreedGpuResources != 0) {
            issues.add("THREE_DISPOSAL_LEAK: unfreedGpuResources=" + unfreedGpuResources);
        }
        if (exceedsDrift(audioVideoDriftMs, maxAllowedDriftMs)) {
            issues.add("MEDIA_AV_SYNC_DRIFT: driftMs=" + audioVideoDriftMs + " exceeds +/-" + maxAllowedDriftMs + "ms");
        }
        return new ValidationResult(issues.isEmpty(), issues);
    }

    private static boolean hasDualThemeStyle(String stripped) {
        Matcher m = STYLE_BLOCK.matcher(stripped);
        while (m.find()) {
            if (MEDIA_DUAL_THEME.matcher(m.group(1)).find()) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasSvgScriptRisk(String stripped) {
        if (DANGEROUS_TAG.matcher(stripped).find() || EVENT_HANDLER_ATTR.matcher(stripped).find()) {
            return true;
        }
        String decoded = decodeNumericEntities(stripped).replace("\t", "").replace("\n", "").replace("\r", "");
        return DANGEROUS_URI.matcher(decoded).find();
    }

    private static String decodeNumericEntities(String src) {
        if (src.indexOf("&#") < 0) {
            return src;
        }
        Matcher m = HTML_ENTITY.matcher(src);
        StringBuilder out = new StringBuilder(src.length());
        while (m.find()) {
            int cp = parseEntityCodePoint(m.group(1));
            String repl = cp >= 0 && Character.isValidCodePoint(cp) ? new String(Character.toChars(cp)) : "";
            m.appendReplacement(out, Matcher.quoteReplacement(repl));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static int parseEntityCodePoint(String num) {
        try {
            return num.startsWith("x") || num.startsWith("X")
                    ? Integer.parseInt(num.substring(1), 16) : Integer.parseInt(num, 10);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static boolean hasDynamicCode(String json) {
        String collapsed = LOTTIE_STR_CONCAT.matcher(json.replace("\\\"", "\"")).replaceAll("\"$1$2\"");
        String low = collapsed.toLowerCase(Locale.ROOT);
        return LOTTIE_DYNAMIC_CALL.matcher(low).find() || low.contains("eval`");
    }

    private static void checkViewBox(String strippedSvg, List<String> issues) {
        String rootTag = findRootSvgOpenTag(strippedSvg);
        String viewBox = rootTag.isEmpty() ? "" : extractAttribute(rootTag, "viewbox").trim();
        if (viewBox.isEmpty()) {
            issues.add("SVG_ZERO_CLS_VIEWBOX_MISSING: root <svg> element with positive numeric viewBox required");
            return;
        }
        String[] parts = VIEWBOX_SEP.split(viewBox, -1);
        if (parts.length != 4 || !areSvgNumbers(parts)) {
            issues.add("SVG_ZERO_CLS_VIEWBOX_MISSING: explicit positive numeric viewBox required");
            return;
        }
        double minX = parseDimension(parts[0]);
        double minY = parseDimension(parts[1]);
        double w = parseDimension(parts[2]);
        double h = parseDimension(parts[3]);
        if (!Double.isFinite(minX) || !Double.isFinite(minY)) {
            issues.add("SVG_ZERO_CLS_VIEWBOX_MISSING: explicit positive numeric viewBox required");
            return;
        }
        if (!Double.isFinite(w) || !Double.isFinite(h) || w <= 0.0 || h <= 0.0) {
            issues.add("SVG_VIEWBOX_NON_POSITIVE: viewBox width and height must be finite and exceed 0");
        }
    }

    private static boolean areSvgNumbers(String[] parts) {
        for (String part : parts) {
            if (!isSvgNumber(part)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSvgNumber(String raw) {
        int n = raw.length();
        int i = skipSign(raw, 0);
        int intDigits = countDigits(raw, i);
        i += intDigits;
        int fracDigits = (i < n && raw.charAt(i) == '.') ? countDigits(raw, i + 1) : -1;
        if (fracDigits >= 0) {
            i += 1 + fracDigits;
        }
        if (intDigits == 0 && fracDigits <= 0) {
            return false;
        }
        return readExponentEnd(raw, i) == n;
    }

    private static int skipSign(String s, int i) {
        return (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) ? i + 1 : i;
    }

    private static int readExponentEnd(String raw, int i) {
        if (i >= raw.length() || (raw.charAt(i) != 'e' && raw.charAt(i) != 'E')) {
            return i;
        }
        int start = skipSign(raw, i + 1);
        int digits = countDigits(raw, start);
        return digits > 0 ? start + digits : -1;
    }

    private static int countDigits(String s, int start) {
        int i = start;
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
            i++;
        }
        return i - start;
    }

    private static double parseDimension(String raw) {
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException ignored) {
            return Double.NaN;
        }
    }

    private static String findRootSvgOpenTag(String stripped) {
        String outsideBlocks = NON_ROOT_TEXT_BLOCK.matcher(stripped).replaceAll(" ");
        int idx = 0;
        while (idx < outsideBlocks.length()) {
            int lt = outsideBlocks.indexOf('<', idx);
            if (lt < 0) return "";
            int gt = findTagEnd(outsideBlocks, lt + 1);
            if (gt < 0) return "";
            String tag = outsideBlocks.substring(lt, gt + 1);
            if (isSvgOpenTag(tag)) return tag;
            idx = gt + 1;
        }
        return "";
    }

    private static boolean isSvgOpenTag(String tag) {
        if (tag.length() < 5 || !tag.regionMatches(true, 0, "<svg", 0, 4)) return false;
        char next = tag.charAt(4);
        return Character.isWhitespace(next) || next == '>' || next == '/';
    }

    private static int findTagEnd(String s, int start) {
        char quote = 0;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i;
            }
        }
        return -1;
    }

    private static String extractAttribute(String openTag, String lowerName) {
        int i = 4;
        int n = openTag.length() - 1;
        while (i < n) {
            int nameStart = skipSpaces(openTag, i, n);
            int nameEnd = readAttrNameEnd(openTag, nameStart, n);
            String name = openTag.substring(nameStart, nameEnd).toLowerCase(Locale.ROOT);
            i = skipSpaces(openTag, nameEnd, n);
            if (i >= n || openTag.charAt(i) != '=') { i = Math.max(i, nameStart + 1); continue; }
            int[] span = readAttrValueSpan(openTag, skipSpaces(openTag, i + 1, n), n);
            if (name.equals(lowerName)) return openTag.substring(span[0], span[1]);
            i = span[2];
        }
        return "";
    }

    private static int skipSpaces(String s, int i, int n) {
        while (i < n && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    private static int readAttrNameEnd(String s, int i, int n) {
        while (i < n && isAttrNameChar(s.charAt(i))) i++;
        return i;
    }

    private static boolean isAttrNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == ':' || c == '.';
    }

    private static int[] readAttrValueSpan(String s, int i, int n) {
        if (i < n && (s.charAt(i) == '"' || s.charAt(i) == '\'')) {
            char q = s.charAt(i++);
            int end = s.indexOf(q, i);
            int valEnd = (end < 0 || end > n) ? n : end;
            return new int[]{i, valEnd, Math.min(n, valEnd + 1)};
        }
        int end = i;
        while (end < n && !Character.isWhitespace(s.charAt(end))) end++;
        return new int[]{i, end, end};
    }

    private static String stripXmlComments(String src) {
        StringBuilder out = new StringBuilder(src.length());
        char quote = 0;
        boolean inTag = false;
        int i = 0;
        while (i < src.length()) {
            char c = src.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                out.append(c);
                i++;
            } else if (!inTag && src.startsWith("<!--", i)) {
                int end = src.indexOf("-->", i + 4);
                out.append(' ');
                if (end < 0) break;
                i = end + 3;
            } else {
                if (c == '<') inTag = true;
                else if (c == '>') inTag = false;
                else if (inTag && (c == '"' || c == '\'')) quote = c;
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static String decodeJsonUnicodeEscapes(String src) {
        if (src.indexOf("\\u") < 0) return src;
        StringBuilder out = new StringBuilder(src.length());
        int backslashes = 0;
        int i = 0;
        while (i < src.length()) {
            char c = src.charAt(i);
            if (backslashes % 2 == 0 && isStrictUnicodeEscape(src, i)) {
                int cp = parseHexEscape(src.substring(i + 2, i + 6));
                if (cp >= 0) {
                    out.append((char) cp);
                    backslashes = 0;
                    i += 6;
                    continue;
                }
            }
            out.append(c);
            backslashes = (c == '\\') ? backslashes + 1 : 0;
            i++;
        }
        return out.toString();
    }

    private static int parseHexEscape(String hex) {
        try {
            return Integer.parseInt(hex, 16);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static boolean isStrictUnicodeEscape(String src, int index) {
        if (index + 6 > src.length() || src.charAt(index) != '\\' || src.charAt(index + 1) != 'u') {
            return false;
        }
        for (int k = index + 2; k < index + 6; k++) {
            if (Character.digit(src.charAt(k), 16) < 0) return false;
        }
        return true;
    }

    private static boolean exceedsBudget(double value, double budget) {
        return !Double.isFinite(value) || !Double.isFinite(budget) || value < 0.0 || budget <= 0.0 || value > budget;
    }

    private static boolean exceedsDrift(double driftMs, double maxAllowedDriftMs) {
        return !Double.isFinite(driftMs) || !Double.isFinite(maxAllowedDriftMs)
                || maxAllowedDriftMs < 0.0 || Math.abs(driftMs) > maxAllowedDriftMs;
    }
}
