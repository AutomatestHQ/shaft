package com.shaft.mcp.governance;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room pure-JDK 17 governance oracle auditing Felix-Bravo primitives FB01..FB08
 * across motion layout stability, WCAG 2.2 pointer/target rules, reduced-motion settling,
 * Arabic grapheme safety, SVG chart accessibility, registry SHA-256 pinning, and
 * hard-firewalled proprietary dependencies.
 */
public final class MotionComponentChartAndAgentUiOracle {

    private static final Pattern HEX_64 = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern ARABIC_RANGE = Pattern.compile("[\\u0600-\\u06FF]");
    private static final Pattern PER_CHAR_SPAN = Pattern.compile("(?i)<span\\b[^<>]*>[^<>]</span>");
    private static final List<String> HARD_FIREWALLED = List.of(
            "motion+",
            "motion-plus",
            "kokonut ui pro",
            "kokonutui.pro",
            "manus.im");

    private MotionComponentChartAndAgentUiOracle() {
    }

    /**
     * Input snapshot audited against primitives FB01..FB08.
     *
     * @param clsScore cumulative layout shift score (must be finite and {@code 0.0})
     * @param hasDragKeyboardFallback {@code true} when drag actions provide a keyboard fallback
     * @param targetSizePx interactive pointer target dimension in pixels (must be finite and &gt;= 24.0)
     * @param reducedMotionSettleMs reduced-motion settle time in milliseconds (0.0..120.0)
     * @param captionText plain caption text inspected for Arabic graphemes, may be {@code null}
     * @param captionMarkup caption HTML markup checked for banned per-character spans, may be {@code null}
     * @param hasSvgAccessibleTable {@code true} when SVG charts expose an accessible data table
     * @param usesTabularNums {@code true} when numeric readouts enable tabular numerals
     * @param registrySha256Pin expected 64-character hexadecimal SHA-256 registry pin, may be {@code null}
     * @param dependencies optional list of dependency identifiers; defensively copied via {@link List#copyOf}
     * @param unleasedMutation {@code true} when an unleased agent UI mutation occurred
     */
    public record AuditInput(
            double clsScore,
            boolean hasDragKeyboardFallback,
            double targetSizePx,
            double reducedMotionSettleMs,
            @Nullable String captionText,
            @Nullable String captionMarkup,
            boolean hasSvgAccessibleTable,
            boolean usesTabularNums,
            @Nullable String registrySha256Pin,
            @Nullable List<String> dependencies,
            boolean unleasedMutation) {

        /**
         * Defensively copies {@code dependencies} when non-null to prevent external mutation.
         *
         * @param clsScore cumulative layout shift score
         * @param hasDragKeyboardFallback {@code true} when drag actions provide a keyboard fallback
         * @param targetSizePx interactive pointer target dimension in pixels
         * @param reducedMotionSettleMs reduced-motion settle time in milliseconds
         * @param captionText plain caption text, may be {@code null}
         * @param captionMarkup caption HTML markup, may be {@code null}
         * @param hasSvgAccessibleTable {@code true} when SVG charts expose an accessible data table
         * @param usesTabularNums {@code true} when numeric readouts enable tabular numerals
         * @param registrySha256Pin 64-character hexadecimal SHA-256 registry pin, may be {@code null}
         * @param dependencies optional dependency list, may be {@code null}
         * @param unleasedMutation {@code true} when an unleased mutation occurred
         */
        public AuditInput {
            dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
        }
    }

    /**
     * Immutable audit verdict returned by {@link #audit(AuditInput)}.
     *
     * @param passed {@code true} when no governance findings were emitted
     * @param findings unmodifiable list of FB01..FB08 finding codes
     */
    public record AuditVerdict(boolean passed, List<String> findings) {

        /**
         * Creates an immutable verdict with a defensive copy of {@code findings}.
         *
         * @param passed {@code true} when no governance findings were emitted
         * @param findings non-null list of finding codes
         */
        public AuditVerdict {
            findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
        }
    }

    /**
     * Audits the given snapshot against all FB01..FB08 governance invariants.
     *
     * <p>All floating-point threshold checks fail closed on {@code NaN} and non-finite values.
     *
     * @param input non-null snapshot to audit
     * @return immutable {@link AuditVerdict} containing pass status and finding codes
     * @throws NullPointerException if {@code input} is {@code null}
     */
    public static AuditVerdict audit(AuditInput input) {
        Objects.requireNonNull(input, "input");
        List<String> findings = new ArrayList<>();
        auditMotionAndTargets(input, findings);
        auditCaptionAndCharts(input, findings);
        auditSupplyChain(input, findings);
        return new AuditVerdict(findings.isEmpty(), findings);
    }

    private static void auditMotionAndTargets(AuditInput input, List<String> findings) {
        if (!Double.isFinite(input.clsScore()) || input.clsScore() != 0.0) {
            findings.add("FB03_CLS_MUST_BE_ZERO");
        }
        if (!input.hasDragKeyboardFallback()) {
            findings.add("FB02_SC257_KEYBOARD_FALLBACK_REQUIRED");
        }
        if (!Double.isFinite(input.targetSizePx()) || input.targetSizePx() < 24.0) {
            findings.add("FB02_SC258_TARGET_BELOW_24PX");
        }
        double settleMs = input.reducedMotionSettleMs();
        if (!Double.isFinite(settleMs) || settleMs < 0.0 || settleMs > 120.0) {
            findings.add("FB03_REDUCED_MOTION_SETTLE_EXCEEDS_120MS");
        }
    }

    private static void auditCaptionAndCharts(AuditInput input, List<String> findings) {
        String text = Objects.requireNonNullElse(input.captionText(), "");
        String markup = Objects.requireNonNullElse(input.captionMarkup(), "");
        boolean hasArabic = ARABIC_RANGE.matcher(text).find() || ARABIC_RANGE.matcher(markup).find();
        if (hasArabic && PER_CHAR_SPAN.matcher(markup).find()) {
            findings.add("FB04_ARABIC_PER_CHAR_SPLIT_BANNED");
        }
        if (!input.hasSvgAccessibleTable()) {
            findings.add("FB07_SVG_CHART_ACCESSIBLE_TABLE_REQUIRED");
        }
        if (!input.usesTabularNums()) {
            findings.add("FB07_TABULAR_NUMS_REQUIRED");
        }
    }

    private static void auditSupplyChain(AuditInput input, List<String> findings) {
        String pin = Objects.requireNonNullElse(input.registrySha256Pin(), "")
                .trim()
                .toLowerCase(Locale.ROOT);
        if (!HEX_64.matcher(pin).matches()) {
            findings.add("FB05_REGISTRY_SHA256_PIN_REQUIRED");
        }
        for (String dep : Objects.requireNonNullElse(input.dependencies(), List.<String>of())) {
            recordFirewalledMatches(dep, findings);
        }
        if (input.unleasedMutation()) {
            findings.add("FB08_UNLEASED_MUTATION_FORBIDDEN");
        }
    }

    private static void recordFirewalledMatches(String dep, List<String> findings) {
        String lower = dep.toLowerCase(Locale.ROOT);
        for (String blocked : HARD_FIREWALLED) {
            if (lower.contains(blocked)) {
                findings.add("FB08_HARD_FIREWALLED:" + blocked);
            }
        }
    }
}
