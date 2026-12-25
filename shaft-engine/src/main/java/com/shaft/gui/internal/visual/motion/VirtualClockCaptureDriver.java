package com.shaft.gui.internal.visual.motion;

import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Deterministic browser virtual-clock script injector (freezing {@code performance.now},
 * {@code Date.now}, {@code 60 Hz} {@code requestAnimationFrame}, CSS/WAAPI animations,
 * and seeded {@code Math.random}) plus WebGL/Canvas uniform channel range classifier (#8598).
 */
public final class VirtualClockCaptureDriver {
    /** Default channel range threshold at or below which a GPU uniform track is classified frozen. */
    public static final double FROZEN_CHANNEL_EPSILON = 1e-7d;

    /** Classification of a sampled WebGL/Canvas uniform channel across frames. */
    public enum ChannelState {
        FROZEN,
        ACTIVE
    }

    private VirtualClockCaptureDriver() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Returns the browser preload script installing a monotonic virtual clock, deterministic
     * seeded PRNG ({@code Math.random}), and CSS/WAAPI animation time scrubber.
     *
     * @param prngSeed 32-bit PRNG seed
     * @return JavaScript preload snippet
     */
    public static String installVirtualClockScript(int prngSeed) {
        long seed = Integer.toUnsignedLong(prngSeed == 0 ? 0x6D2B79F5 : prngSeed);
        return "(function(){if(window.__shaftMotionClockInstalled)return;"
                + "window.__shaftMotionClockInstalled=true;"
                + "var tMs=0,baseEpoch=1700000000000,nextId=1,rafQ=new Map(),s=" + seed + ">>>0;"
                + "Math.random=function(){s=(s+0x6D2B79F5)>>>0;"
                + "var t=Math.imul(s^(s>>>15),1|s);t=(t+Math.imul(t^(t>>>7),61|t))^t;"
                + "return ((t^(t>>>14))>>>0)/4294967296;};"
                + "performance.now=function(){return tMs;};"
                + "Date.now=function(){return baseEpoch+tMs;};"
                + "window.requestAnimationFrame=function(cb){var id=nextId++;rafQ.set(id,cb);return id;};"
                + "window.cancelAnimationFrame=function(id){rafQ.delete(id);};"
                + "window.__shaftStepMotionClock=function(nextMs){tMs=Math.max(tMs,Number(nextMs)||0);"
                + "if(document.getAnimations){document.getAnimations().forEach(function(a){try{a.pause();a.currentTime=tMs;}catch(e){}});}"
                + "var run=Array.from(rafQ.values());rafQ.clear();for(var i=0;i<run.length;i++){run[i](tMs);}return tMs;};"
                + "})();";
    }

    /**
     * Builds the step expression advancing the virtual clock monotonically to {@code targetMs}.
     *
     * @param targetMs non-negative monotonic timestamp in milliseconds
     * @return JavaScript expression returning the applied timestamp
     */
    public static String stepToMsScript(double targetMs) {
        if (!Double.isFinite(targetMs) || targetMs < 0.0d) {
            throw new IllegalArgumentException("targetMs must be finite and >= 0");
        }
        return "return window.__shaftStepMotionClock(" + targetMs + ");";
    }

    /**
     * Classifies a WebGL/Canvas uniform track as {@link ChannelState#FROZEN} when
     * {@code max - min <= FROZEN_CHANNEL_EPSILON}, or {@link ChannelState#ACTIVE} otherwise.
     *
     * @param samples sampled uniform channel values across captured frames
     * @return channel motion state
     */
    public static ChannelState classifyUniformChannel(@Nullable List<Double> samples) {
        if (samples == null || samples.size() < 2) {
            return ChannelState.FROZEN;
        }
        double range = finiteRange(samples);
        return range <= FROZEN_CHANNEL_EPSILON ? ChannelState.FROZEN : ChannelState.ACTIVE;
    }

    private static double finiteRange(List<Double> samples) {
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (Double sample : samples) {
            if (sample != null && Double.isFinite(sample)) {
                min = Math.min(min, sample);
                max = Math.max(max, sample);
            }
        }
        return Double.isFinite(min) && Double.isFinite(max) ? max - min : 0.0d;
    }
}
