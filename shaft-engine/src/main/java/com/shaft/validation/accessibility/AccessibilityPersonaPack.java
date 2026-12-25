package com.shaft.validation.accessibility;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Loads the packaged 8-persona exploratory accessibility pack and {@code D1}-{@code D6} drift
 * definitions, and evaluates combined WCAG 2.2 AA, focus-occlusion, and {@code ar-EG} RTL oracles.
 */
public final class AccessibilityPersonaPack {
    private static final String PERSONAS_RESOURCE =
            "/META-INF/shaft-engine/accessibility/personas-8.json";
    private static final String DRIFT_RESOURCE =
            "/META-INF/shaft-engine/accessibility/d1-d6-drift.json";
    private static final ObjectMapper JSON = new ObjectMapper();

    private AccessibilityPersonaPack() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * One exploratory testing persona.
     *
     * @param id stable persona identifier ({@code p1}..{@code p8})
     * @param name short persona slug
     * @param locale BCP 47 locale tag
     * @param focusChecks checks emphasized by this persona
     */
    public record Persona(String id, String name, String locale, List<String> focusChecks) {
        /**
         * Normalizes nullable fields into immutable copies.
         */
        public Persona {
            id = id == null ? "" : id;
            name = name == null ? "" : name;
            locale = locale == null ? "en-US" : locale;
            focusChecks = focusChecks == null ? List.of() : List.copyOf(focusChecks);
        }
    }

    /**
     * One AutomatestBench drift-track task definition ({@code D1}..{@code D6}).
     *
     * @param id drift identifier
     * @param kind mutation category
     * @param negativeOracle whether the task represents a real product bug that must not heal
     */
    public record DriftTask(String id, String kind, boolean negativeOracle) {
        /**
         * Normalizes nullable fields.
         */
        public DriftTask {
            id = id == null ? "" : id;
            kind = kind == null ? "" : kind;
        }
    }

    /**
     * Combined deterministic oracle evaluation summary.
     *
     * @param contrastRatio computed WCAG luminance contrast ratio
     * @param contrastMeetsAa whether WCAG 2.2 AA contrast threshold passed
     * @param focusOccluded whether a sticky header covers the focused element
     * @param rtlValid whether locale direction and inline bidi isolation hold
     * @param rtlLogicalOrderValid whether logical RTL x-ordering holds
     * @param violations deterministic violation codes
     */
    public record OracleReport(
            double contrastRatio,
            boolean contrastMeetsAa,
            boolean focusOccluded,
            boolean rtlValid,
            boolean rtlLogicalOrderValid,
            List<String> violations) {
        /**
         * Copies violations into an immutable list.
         */
        public OracleReport {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }

        /**
         * Reports whether every evaluated deterministic oracle passed.
         *
         * @return {@code true} when {@link #violations()} is empty
         */
        public boolean passed() {
            return violations.isEmpty();
        }
    }

    /**
     * Loads the bundled 8-persona exploratory pack.
     *
     * @return immutable list of 8 personas
     */
    public static List<Persona> loadPersonas() {
        JsonNode rootNode = readResource(PERSONAS_RESOURCE);
        List<Persona> personas = new ArrayList<>();
        for (JsonNode entry : rootNode.path("personas")) {
            List<String> checks = new ArrayList<>();
            for (JsonNode check : entry.path("focusChecks")) {
                checks.add(check.asText(""));
            }
            personas.add(new Persona(
                    entry.path("id").asText(""),
                    entry.path("name").asText(""),
                    entry.path("locale").asText("en-US"),
                    checks));
        }
        return List.copyOf(personas);
    }

    /**
     * Loads the bundled {@code D1}-{@code D6} drift mutation corpus definitions.
     *
     * @return immutable list of drift tasks
     */
    public static List<DriftTask> loadDriftTasks() {
        JsonNode rootNode = readResource(DRIFT_RESOURCE);
        List<DriftTask> tasks = new ArrayList<>();
        for (JsonNode entry : rootNode.path("tasks")) {
            tasks.add(new DriftTask(
                    entry.path("id").asText(""),
                    entry.path("kind").asText(""),
                    entry.path("negative_oracle").asBoolean(false)));
        }
        return List.copyOf(tasks);
    }

    /**
     * Evaluates deterministic WCAG 2.2 AA contrast, sticky-header focus occlusion, and {@code ar-EG}
     * RTL layout checks in one call.
     *
     * @param foregroundRgb packed {@code 0xRRGGBB} foreground color
     * @param backgroundRgb packed {@code 0xRRGGBB} background color
     * @param largeText whether large-text 3:1 contrast applies
     * @param focusedBox focused control bounding box, or {@code null} to skip occlusion
     * @param stickyHeaderBox sticky header bounding box, or {@code null} to skip occlusion
     * @param localeTag BCP 47 locale tag, for example {@code ar-EG}
     * @param direction computed CSS direction ({@code rtl} or {@code ltr})
     * @param inlineLtrWrapped whether inline Latin tokens are isolated in {@code bdi}/{@code dir=ltr}
     * @param firstLogicalX first logical item x-coordinate (used for Arabic locales)
     * @param lastLogicalX last logical item x-coordinate (used for Arabic locales)
     * @return deterministic oracle report
     */
    public static OracleReport evaluateOracles(
            int foregroundRgb,
            int backgroundRgb,
            boolean largeText,
            FocusOcclusionOracle.Box focusedBox,
            FocusOcclusionOracle.Box stickyHeaderBox,
            String localeTag,
            String direction,
            boolean inlineLtrWrapped,
            double firstLogicalX,
            double lastLogicalX) {
        double ratio = WcagContrastOracle.contrastRatio(foregroundRgb, backgroundRgb);
        boolean contrastOk = WcagContrastOracle.meetsAa(foregroundRgb, backgroundRgb, largeText);
        boolean occluded = FocusOcclusionOracle.isOccluded(focusedBox, stickyHeaderBox);
        boolean rtlOk = RtlBidiOracle.isRtlLayoutValid(localeTag, direction, inlineLtrWrapped);
        boolean arabic = localeTag != null && localeTag.toLowerCase(Locale.ROOT).startsWith("ar");
        boolean orderOk = !arabic || RtlBidiOracle.logicalStartIsOnTheRight(firstLogicalX, lastLogicalX);

        List<String> violations = new ArrayList<>();
        if (!contrastOk) {
            violations.add("WCAG_2_2_AA_CONTRAST_FAIL");
        }
        if (occluded) {
            violations.add("STICKY_HEADER_FOCUS_OCCLUSION");
        }
        if (!rtlOk) {
            violations.add("RTL_BIDI_LAYOUT_FAIL");
        }
        if (!orderOk) {
            violations.add("RTL_LOGICAL_ORDER_FAIL");
        }
        return new OracleReport(ratio, contrastOk, occluded, rtlOk, orderOk, violations);
    }

    private static JsonNode readResource(String resourcePath) {
        try (InputStream stream = AccessibilityPersonaPack.class.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                throw new IllegalStateException("Missing accessibility resource: " + resourcePath);
            }
            return JSON.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to read accessibility resource: " + resourcePath, exception);
        }
    }
}
