package com.shaft.validation.internal.webgl;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * WebGL runtime diagnostics and production Studio bundle-inclusion gate.
 *
 * <p>Checks WebGL context-loss flags, shader compilation/link errors, {@code gl.getError()},
 * cross-GPU perceptual similarity tolerance, and accidental inclusion of
 * {@code window.__TheatreJS_StudioBundle} when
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
     * Optional GPU renderer &amp; canvas telemetry attached to Allure 3 reports.
     *
     * @param vendor {@code UNMASKED_VENDOR_WEBGL} string
     * @param renderer {@code UNMASKED_RENDERER_WEBGL} string
     * @param cssWidth canvas CSS width in pixels
     * @param cssHeight canvas CSS height in pixels
     * @param pixelWidth canvas drawing-buffer width in device pixels
     * @param pixelHeight canvas drawing-buffer height in device pixels
     * @param activePrograms number of tracked WebGL shader programs
     * @param glErrorCode {@code gl.getError()} code ({@code 0} means {@code GL_NO_ERROR})
     * @param perceptualScore Oklab/SSIM similarity score in {@code [0.0, 1.0]}
     */
    public record GpuTelemetry(
            @Nullable String vendor,
            @Nullable String renderer,
            int cssWidth,
            int cssHeight,
            int pixelWidth,
            int pixelHeight,
            int activePrograms,
            int glErrorCode,
            double perceptualScore) {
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
     * Returns the browser-side probe JavaScript inspecting WebGL errors, {@code gl.getError()},
     * {@code WEBGL_debug_renderer_info}, canvas dimensions, and studio bundle presence.
     *
     * @return probe JavaScript
     */
    public static String probeScript() {
        return "return (function(){var cs=document.querySelectorAll('canvas');"
                + "for(var i=0;i<cs.length;i++){var ctx=cs[i].getContext('webgl2')||cs[i].getContext('webgl');"
                + "if(ctx&&typeof ctx.__shaftDrainPending==='function'){ctx.__shaftDrainPending();}}"
                + "var c=cs[0]||null;"
                + "var g=c&&(c.getContext('webgl2')||c.getContext('webgl'));"
                + "var dbg=g&&g.getExtension&&g.getExtension('WEBGL_debug_renderer_info');"
                + "var glErr=g&&typeof g.getError==='function'?g.getError():0;"
                + "return {contextLost:Boolean(window.__shaftWebGlContextLost),"
                + "shaderErrors:Array.isArray(window.__shaftWebGlShaderErrors)?window.__shaftWebGlShaderErrors:[],"
                + "copyleftStudioBundleDetected:Boolean(window.__TheatreJS_StudioBundle),"
                + "vendor:dbg?String(g.getParameter(dbg.UNMASKED_VENDOR_WEBGL)||''):'',"
                + "renderer:dbg?String(g.getParameter(dbg.UNMASKED_RENDERER_WEBGL)||''):'',"
                + "cssWidth:c?c.clientWidth:0,cssHeight:c?c.clientHeight:0,"
                + "pixelWidth:c?c.width:0,pixelHeight:c?c.height:0,"
                + "activePrograms:Number(window.__shaftWebGlPrograms||0),"
                + "glErrorCode:Number(glErr||0)};})();";
    }

    /**
     * Evaluates a captured {@link WebGlSnapshot} under the configured compliance flag.
     *
     * @param snapshot collected diagnostics
     * @param failOnCopyleftStudioLeak whether to reject {@code __TheatreJS_StudioBundle}
     * @return gate verdict with concrete violation messages
     */
    public static GateResult evaluate(WebGlSnapshot snapshot, boolean failOnCopyleftStudioLeak) {
        return evaluate(snapshot, failOnCopyleftStudioLeak, null, WebGlFrameClockInjector.DEFAULT_AA_TOLERANCE);
    }

    /**
     * Evaluates a captured {@link WebGlSnapshot} together with optional {@link GpuTelemetry}
     * and anti-aliasing perceptual tolerance.
     *
     * @param snapshot collected diagnostics
     * @param failOnCopyleftStudioLeak whether to reject {@code __TheatreJS_StudioBundle}
     * @param telemetry optional GPU renderer, GL error, and perceptual similarity telemetry
     * @param aaTolerance allowed perceptual tolerance in {@code [0.0, 0.25]}
     * @return gate verdict with concrete violation messages
     */
    public static GateResult evaluate(
            @Nullable WebGlSnapshot snapshot,
            boolean failOnCopyleftStudioLeak,
            @Nullable GpuTelemetry telemetry,
            double aaTolerance) {
        List<String> violations = new ArrayList<>();
        if (snapshot == null) {
            violations.add("WebGL diagnostics snapshot missing");
            return new GateResult(false, List.copyOf(violations));
        }
        collectSnapshotViolations(snapshot, failOnCopyleftStudioLeak, violations);
        if (telemetry != null) {
            collectTelemetryViolations(telemetry, aaTolerance, violations);
        }
        return new GateResult(violations.isEmpty(), List.copyOf(violations));
    }

    private static void collectSnapshotViolations(
            WebGlSnapshot snapshot, boolean failOnCopyleftStudioLeak, List<String> violations) {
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
    }

    private static void collectTelemetryViolations(
            GpuTelemetry telemetry, double aaTolerance, List<String> violations) {
        if (telemetry.glErrorCode() != 0) {
            violations.add("WebGL gl.getError() non-zero: 0x" + Integer.toHexString(telemetry.glErrorCode()));
        }
        double minMatch = 1.0d - WebGlFrameClockInjector.resolveAaTolerance(aaTolerance);
        if (!Double.isFinite(telemetry.perceptualScore()) || telemetry.perceptualScore() < minMatch) {
            violations.add("WebGL perceptual match " + telemetry.perceptualScore() + " < " + minMatch);
        }
    }

    /**
     * Renders a compact deterministic JSON badge suitable for Allure 3 attachment.
     *
     * @param result gate verdict
     * @param telemetry optional GPU telemetry
     * @return JSON string
     */
    public static String toAllureDiagnosticJson(GateResult result, @Nullable GpuTelemetry telemetry) {
        boolean passed = result != null && result.passed();
        List<String> violations = result == null ? List.of() : result.violations();
        StringBuilder sb = new StringBuilder();
        sb.append("{\"schema\":\"shaft.webgl-diagnostics/v1\",\"passed\":").append(passed);
        sb.append(",\"violationCount\":").append(violations.size());
        if (telemetry != null) {
            sb.append(",\"vendor\":\"").append(escapeJson(telemetry.vendor())).append('"');
            sb.append(",\"renderer\":\"").append(escapeJson(telemetry.renderer())).append('"');
            sb.append(",\"cssSize\":\"").append(telemetry.cssWidth()).append('x').append(telemetry.cssHeight()).append('"');
            sb.append(",\"pixelSize\":\"").append(telemetry.pixelWidth()).append('x').append(telemetry.pixelHeight()).append('"');
            sb.append(",\"activePrograms\":").append(telemetry.activePrograms());
            sb.append(",\"glErrorCode\":").append(telemetry.glErrorCode());
            double score = telemetry.perceptualScore();
            sb.append(",\"perceptualScore\":").append(Double.isFinite(score) ? String.valueOf(score) : "null");
        }
        sb.append('}');
        return sb.toString();
    }

    private static String escapeJson(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c >= 0x20) {
                out.append(c);
            }
        }
        return out.toString();
    }
}
