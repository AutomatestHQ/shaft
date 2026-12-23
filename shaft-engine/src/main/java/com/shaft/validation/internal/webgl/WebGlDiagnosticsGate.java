package com.shaft.validation.internal.webgl;

import java.util.ArrayList;
import java.util.List;

/**
 * WebGL runtime diagnostics and production Studio bundle-inclusion gate.
 *
 * <p>Checks WebGL context-loss flags, shader compilation errors, and accidental inclusion
 * of {@code window.__TheatreJS_StudioBundle} when
 * {@code shaft.oculix.webgl.failOnCopyleftStudioLeak} is enabled.</p>
 */
public final class WebGlDiagnosticsGate {
    /** System property enabling hard failure on production studio bundle inclusion. */
    public static final String STUDIO_LEAK_PROPERTY = "shaft.oculix.webgl.failOnCopyleftStudioLeak";

    private WebGlDiagnosticsGate() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Captured WebGL diagnostic snapshot from a browser session.
     *
     * @param contextLost whether any WebGL context reported loss
     * @param shaderErrors collected shader compile/link errors
     * @param copyleftStudioBundleDetected whether {@code window.__TheatreJS_StudioBundle} was present
     */
    public record WebGlSnapshot(
            boolean contextLost,
            List<String> shaderErrors,
            boolean copyleftStudioBundleDetected) {
        /** Normalizes nullable shader error lists. */
        public WebGlSnapshot {
            shaderErrors = shaderErrors == null ? List.of() : List.copyOf(shaderErrors);
        }
    }

    /**
     * Gate evaluation result ready for Allure 3 attachment or assertion failure.
     *
     * @param passed {@code true} when no blocking violations occurred
     * @param violations ordered diagnostic messages
     */
    public record GateResult(boolean passed, List<String> violations) {
        /** Normalizes violation lists to immutable copies. */
        public GateResult {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    /**
     * Returns the browser-side probe JavaScript inspecting WebGL errors and studio bundle presence.
     *
     * @return probe JavaScript
     */
    public static String probeScript() {
        return "return {contextLost:Boolean(window.__shaftWebGlContextLost),"
                + "shaderErrors:Array.isArray(window.__shaftWebGlShaderErrors)?window.__shaftWebGlShaderErrors:[],"
                + "copyleftStudioBundleDetected:Boolean(window.__TheatreJS_StudioBundle)};";
    }

    /**
     * Evaluates a captured {@link WebGlSnapshot} under the configured compliance flag.
     *
     * @param snapshot collected diagnostics
     * @param failOnCopyleftStudioLeak whether to reject {@code __TheatreJS_StudioBundle}
     * @return gate verdict with concrete violation messages
     */
    public static GateResult evaluate(WebGlSnapshot snapshot, boolean failOnCopyleftStudioLeak) {
        List<String> violations = new ArrayList<>();
        if (snapshot == null) {
            violations.add("WebGL diagnostics snapshot missing");
            return new GateResult(false, List.copyOf(violations));
        }
        if (snapshot.contextLost()) {
            violations.add("WebGL context lost during capture");
        }
        for (String err : snapshot.shaderErrors()) {
            if (err != null && !err.isBlank()) {
                violations.add("WebGL shader error: " + err);
            }
        }
        if (failOnCopyleftStudioLeak && snapshot.copyleftStudioBundleDetected()) {
            violations.add("Copyleft studio bundle detected: window.__TheatreJS_StudioBundle present in production build");
        }
        return new GateResult(violations.isEmpty(), List.copyOf(violations));
    }
}
