package com.shaft.validation.internal.webgl;

/**
 * Zero-dependency WebGL/Canvas frame-clock and drawing-buffer determinism injector
 * supporting both WebDriver BiDi preload scripts and non-BiDi {@code JavascriptExecutor}
 * fallback (for example SafariDriver on macOS), including keyframe-pose stepping hooks.
 */
public final class WebGlFrameClockInjector {
    private WebGlFrameClockInjector() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Returns the preload JavaScript that shims {@code getContext('webgl'|'webgl2')} with
     * {@code preserveDrawingBuffer: true} and exposes deterministic frame-clock hooks
     * ({@code window.__shaftSetFrameTime(tMs)} and {@code window.__shaftRenderAtFrame(idx, fps)}).
     *
     * @return preload shim script
     */
    public static String preloadShimScript() {
        return "(function(){if(window.__shaftWebGlClockInstalled)return;"
                + "window.__shaftWebGlClockInstalled=true;"
                + "var orig=HTMLCanvasElement.prototype.getContext;"
                + "HTMLCanvasElement.prototype.getContext=function(t,o){"
                + "if(t==='webgl'||t==='webgl2'||t==='experimental-webgl'){"
                + "o=Object.assign({},o,{preserveDrawingBuffer:true});}"
                + "return orig.call(this,t,o);};"
                + "var nowMs=0,q=[];"
                + "performance.now=function(){return nowMs;};"
                + "window.requestAnimationFrame=function(cb){q.push(cb);return q.length;};"
                + "window.__shaftSetFrameTime=function(tMs){nowMs=Number(tMs)||0;"
                + "var run=q;q=[];for(var i=0;i<run.length;i++){run[i](nowMs);}"
                + "if(window.rafDriver&&typeof window.rafDriver.tick==='function'){window.rafDriver.tick(nowMs);}"
                + "return nowMs;};"
                + "window.__shaftRenderAtFrame=function(idx,fps){"
                + "var rate=(Number(fps)>0)?Number(fps):60;"
                + "var t=(Number(idx)||0)*(1000/rate);"
                + "if(typeof window.__renderAtFrame==='function'){window.__renderAtFrame(idx,rate);}"
                + "return window.__shaftSetFrameTime(t);};"
                + "})();";
    }

    /**
     * Builds the per-frame step command for advancing a WebGL scene or keyframe track
     * to {@code frameIndex} at {@code fps}, flushing GL draw calls before screenshot capture.
     *
     * @param frameIndex non-negative frame index
     * @param fps positive frame rate
     * @return JavaScript expression returning the stepped timestamp in milliseconds
     */
    public static String stepToFrameScript(int frameIndex, double fps) {
        if (frameIndex < 0) {
            throw new IllegalArgumentException("frameIndex must be >= 0");
        }
        double safeFps = (Double.isFinite(fps) && fps > 0.0) ? fps : 60.0;
        return "return (function(){var t=window.__shaftRenderAtFrame(" + frameIndex + "," + safeFps + ");"
                + "var cs=document.querySelectorAll('canvas');"
                + "for(var i=0;i<cs.length;i++){var g=cs[i].getContext('webgl2')||cs[i].getContext('webgl');"
                + "if(g&&typeof g.finish==='function'){g.finish();}}return t;})();";
    }

    /**
     * Builds a classic non-BiDi {@code JavascriptExecutor} script that installs the shim if
     * missing and immediately steps to {@code frameIndex}.
     *
     * @param frameIndex non-negative frame index
     * @param fps positive frame rate
     * @return self-contained fallback JavaScript
     */
    public static String nonBidiFallbackStepScript(int frameIndex, double fps) {
        return preloadShimScript() + stepToFrameScript(frameIndex, fps);
    }
}
