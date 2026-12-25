package com.shaft.gui.internal.visual.a11y;

import org.jspecify.annotations.Nullable;

/**
 * Deterministic scene-stepping helpers for React Three Fiber ({@code frameloop="never"})
 * and sandboxed {@code lottie-web} / {@code dotLottie} animations (#8601).
 */
public final class DeterministicSceneSteppers {
    private DeterministicSceneSteppers() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Security &amp; state verification outcome for a Lottie runtime snapshot.
     *
     * @param safe {@code true} when {@code runExpressions == false} and {@code autoplay == false}
     * @param reason deterministic verification message
     */
    public record LottieSecurityVerdict(boolean safe, String reason) {
    }

    /**
     * Builds the JavaScript step call advancing a React Three Fiber root under
     * {@code frameloop="never"} while verifying Suspense readiness.
     *
     * @param timestampMs non-negative scene timestamp in milliseconds
     * @return JavaScript expression returning {@code true} when advanced cleanly
     */
    public static String stepR3fFrameScript(double timestampMs) {
        if (!Double.isFinite(timestampMs) || timestampMs < 0.0d) {
            throw new IllegalArgumentException("timestampMs must be finite and >= 0");
        }
        return "return (function(){var r=window.__R3F_ROOT__;"
                + "if(!r||typeof r.advance!=='function'||window.__R3F_SUSPENSE_PENDING){return false;}"
                + "r.advance(" + timestampMs + ");return true;})();";
    }

    /**
     * Builds the JavaScript step call seeking a sandboxed {@code lottie-web} animation to
     * {@code timeMs} via {@code goToAndStop(timeMs, false)}, failing closed if untrusted
     * Lottie expression evaluation ({@code runExpressions}) is enabled.
     *
     * @param animRef global JavaScript property name referencing the Lottie instance
     * @param timeMs non-negative seek position in milliseconds
     * @return JavaScript expression returning {@code true} when safely stepped
     */
    public static String stepLottieMsScript(String animRef, double timeMs) {
        if (animRef == null || !animRef.matches("[A-Za-z_$][A-Za-z0-9_$]*")) {
            throw new IllegalArgumentException("animRef must be a valid JS identifier");
        }
        if (!Double.isFinite(timeMs) || timeMs < 0.0d) {
            throw new IllegalArgumentException("timeMs must be finite and >= 0");
        }
        return "return (function(){var a=window['" + animRef + "'];"
                + "if(!a||typeof a.goToAndStop!=='function'){return false;}"
                + "if(a.runExpressions!==false){throw new Error('Lottie runExpressions must be false');}"
                + "a.autoplay=false;a.goToAndStop(" + timeMs + ",false);return true;})();";
    }

    /**
     * Validates Lottie sandbox configuration ({@code runExpressions == false}, {@code autoplay == false}).
     *
     * @param runExpressions whether the Lottie runtime allows arbitrary JS expressions
     * @param autoplay whether autoplay is active
     * @param instanceName optional label for diagnostics
     * @return deterministic {@link LottieSecurityVerdict}
     */
    public static LottieSecurityVerdict verifyLottieSandbox(
            boolean runExpressions, boolean autoplay, @Nullable String instanceName) {
        String label = (instanceName == null || instanceName.isBlank()) ? "lottie" : instanceName;
        if (runExpressions) {
            return new LottieSecurityVerdict(
                    false, label + ": runExpressions=true violates untrusted Lottie JS sandbox");
        }
        if (autoplay) {
            return new LottieSecurityVerdict(
                    false, label + ": autoplay=true breaks deterministic frame seeking");
        }
        return new LottieSecurityVerdict(true, label + ": sandboxed and deterministic");
    }
}
