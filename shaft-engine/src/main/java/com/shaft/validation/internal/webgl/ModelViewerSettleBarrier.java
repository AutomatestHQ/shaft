package com.shaft.validation.internal.webgl;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Zero-sleep quiescence barrier for {@code <model-viewer>} and Three.js WebGL scenes.
 * Waits for asset readiness (including open Shadow DOM elements and
 * {@code KHR_parallel_shader_compile} completion) plus two consecutive idle frames
 * before signaling capture readiness.
 */
public final class ModelViewerSettleBarrier {
    private static final long MAX_SAFE_TIMEOUT_MS = Long.MAX_VALUE / 1_000_000L;

    private ModelViewerSettleBarrier() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Outcome of waiting for WebGL scene quiescence.
     *
     * @param settled {@code true} when ready and idle for two consecutive checks
     * @param checks number of probe invocations
     * @param elapsedMs elapsed wall time in milliseconds
     */
    public record SettleStatus(boolean settled, int checks, long elapsedMs) {
    }

    /**
     * Returns the browser-side JavaScript probe returning {@code true} when all
     * {@code <model-viewer>} elements (including open Shadow DOM) report truthy {@code loaded}
     * and {@code modelIsVisible}, {@code KHR_parallel_shader_compile} completes, and
     * {@code gl.finish()} flushes pending draw calls.
     *
     * @return boolean probe JavaScript
     */
    public static String browserReadyProbeScript() {
        return "(function(){function collect(root,tag,out){"
                + "root.querySelectorAll(tag).forEach(function(e){out.push(e);});"
                + "root.querySelectorAll('*').forEach(function(e){if(e.shadowRoot){collect(e.shadowRoot,tag,out);}});}"
                + "var mvs=[];collect(document,'model-viewer',mvs);"
                + "if(mvs.some(function(el){return !el.loaded||!el.modelIsVisible;}))return false;"
                + "var cs=[];collect(document,'canvas',cs);"
                + "for(var i=0;i<cs.length;i++){var g=cs[i].getContext('webgl2')||cs[i].getContext('webgl');"
                + "if(g){if(typeof g.__shaftDrainPending==='function'&&!g.__shaftDrainPending()){return false;}"
                + "var ext=g.getExtension&&g.getExtension('KHR_parallel_shader_compile');"
                + "if(ext&&g.__shaftLastProgram&&g.getProgramParameter(g.__shaftLastProgram,ext.COMPLETION_STATUS_KHR)===false){return false;}"
                + "if(typeof g.finish==='function'){g.finish();}}}"
                + "return true;})();";
    }

    /**
     * Polls {@code readyProbe} until two consecutive {@code true} observations occur or timeout elapses.
     *
     * @param readyProbe probe returning {@code true} when scene assets are loaded and idle
     * @param timeoutMs maximum wait budget in milliseconds
     * @param pollIntervalMs wait interval between checks in milliseconds
     * @return structured settle outcome
     */
    public static SettleStatus awaitSettle(BooleanSupplier readyProbe, long timeoutMs, long pollIntervalMs) {
        Objects.requireNonNull(readyProbe, "readyProbe");
        long clampedTimeoutMs = Math.min(Math.max(1L, timeoutMs), MAX_SAFE_TIMEOUT_MS);
        long startNs = System.nanoTime();
        long budgetNs = clampedTimeoutMs * 1_000_000L;
        int consecutiveIdle = 0;
        int checks = 0;
        while (true) {
            checks++;
            if (readyProbe.getAsBoolean()) {
                consecutiveIdle++;
                if (consecutiveIdle >= 2) {
                    return new SettleStatus(true, checks, (System.nanoTime() - startNs) / 1_000_000L);
                }
            } else {
                consecutiveIdle = 0;
            }
            long elapsedNs = System.nanoTime() - startNs;
            if (elapsedNs >= budgetNs) {
                return new SettleStatus(false, checks, elapsedNs / 1_000_000L);
            }
            if (pollIntervalMs > 0) {
                long remainingMs = Math.max(1L, (budgetNs - elapsedNs) / 1_000_000L);
                try {
                    Thread.sleep(Math.min(pollIntervalMs, remainingMs));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return new SettleStatus(false, checks, (System.nanoTime() - startNs) / 1_000_000L);
                }
            }
        }
    }
}
