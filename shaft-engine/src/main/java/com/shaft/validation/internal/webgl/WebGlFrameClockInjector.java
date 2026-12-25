package com.shaft.validation.internal.webgl;

/**
 * Zero-dependency WebGL/Canvas frame-clock and drawing-buffer determinism injector
 * supporting both WebDriver BiDi preload scripts and non-BiDi {@code JavascriptExecutor}
 * fallback (for example SafariDriver on macOS), including keyframe-pose stepping hooks.
 */
public final class WebGlFrameClockInjector {
    /** Opt-in property enabling deterministic WebGL frame-clock &amp; drawing-buffer preservation. */
    public static final String DETERMINISTIC_PROPERTY = "shaft.oculix.webgl.deterministic";
    /** Property configuring cross-GPU anti-aliasing perceptual tolerance (default {@code 0.005}). */
    public static final String AA_TOLERANCE_PROPERTY = "shaft.oculix.webgl.aaTolerance";
    /** Default Oklab/SSIM perceptual tolerance ({@code 1.0 - 0.005 = 0.995} minimum match). */
    public static final double DEFAULT_AA_TOLERANCE = 0.005d;

    private WebGlFrameClockInjector() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Resolves configured cross-GPU anti-aliasing tolerance, defaulting to {@link #DEFAULT_AA_TOLERANCE}.
     *
     * @param configured optional raw tolerance value
     * @return clamped tolerance in {@code [0.0, 0.25]}
     */
    public static double resolveAaTolerance(double configured) {
        if (!Double.isFinite(configured) || configured < 0.0d || configured > 0.25d) {
            return DEFAULT_AA_TOLERANCE;
        }
        return configured;
    }

    /**
     * Returns the preload JavaScript that shims {@code getContext('webgl'|'webgl2')} with
     * {@code preserveDrawingBuffer: true}, hooks {@code webglcontextlost} and status-based shader
     * compile/link diagnostics (deferring when {@code KHR_parallel_shader_compile} is pending),
     * freezes {@code performance.now}/{@code Date.now}/{@code requestAnimationFrame}/
     * {@code cancelAnimationFrame}, and exposes {@code window.__shaftSetFrameTime(tMs)},
     * {@code window.__shaftRenderAtFrame(idx, fps)}, and {@code window.__shaftStepWebGlFrame(idx, fps)}.
     *
     * @return preload shim script
     */
    public static String preloadShimScript() {
        return "(function(){if(window.__shaftWebGlClockInstalled)return;"
                + "window.__shaftWebGlClockInstalled=true;"
                + "window.__shaftWebGlContextLost=false;"
                + "window.__shaftWebGlShaderErrors=[];"
                + "window.__shaftWebGlPrograms=0;"
                + "var orig=HTMLCanvasElement.prototype.getContext;"
                + "HTMLCanvasElement.prototype.getContext=function(t,o){"
                + "if(t==='webgl'||t==='webgl2'||t==='experimental-webgl'){"
                + "o=Object.assign({},o,{preserveDrawingBuffer:true});"
                + "this.addEventListener('webglcontextlost',function(){window.__shaftWebGlContextLost=true;},false);}"
                + "var ctx=orig.call(this,t,o);"
                + "if(ctx&&(t==='webgl'||t==='webgl2'||t==='experimental-webgl')&&!ctx.__shaftWrapped){"
                + "ctx.__shaftWrapped=true;ctx.__shaftPendingShaders=[];ctx.__shaftPendingPrograms=[];"
                + "var kExt=ctx.getExtension&&ctx.getExtension('KHR_parallel_shader_compile');"
                + "ctx.__shaftDrainPending=function(){"
                + "var ps=[];for(var i=0;i<ctx.__shaftPendingShaders.length;i++){var sh=ctx.__shaftPendingShaders[i];"
                + "if(kExt&&ctx.getShaderParameter(sh,kExt.COMPLETION_STATUS_KHR)===false){ps.push(sh);}else if(ctx.getShaderParameter(sh,ctx.COMPILE_STATUS)===false){"
                + "window.__shaftWebGlShaderErrors.push(ctx.getShaderInfoLog(sh)||'Shader compile failed');}}ctx.__shaftPendingShaders=ps;"
                + "var pp=[];for(var j=0;j<ctx.__shaftPendingPrograms.length;j++){var pr=ctx.__shaftPendingPrograms[j];"
                + "if(kExt&&ctx.getProgramParameter(pr,kExt.COMPLETION_STATUS_KHR)===false){pp.push(pr);}else if(ctx.getProgramParameter(pr,ctx.LINK_STATUS)===false){"
                + "window.__shaftWebGlShaderErrors.push(ctx.getProgramInfoLog(pr)||'Program link failed');}}ctx.__shaftPendingPrograms=pp;"
                + "return ps.length===0&&pp.length===0;};"
                + "var origCreate=ctx.createProgram;"
                + "if(typeof origCreate==='function'){ctx.createProgram=function(){window.__shaftWebGlPrograms++;return origCreate.apply(this,arguments);};}"
                + "var origCompile=ctx.compileShader;"
                + "if(typeof origCompile==='function'){ctx.compileShader=function(s){var r=origCompile.apply(this,arguments);"
                + "if(kExt&&ctx.getShaderParameter(s,kExt.COMPLETION_STATUS_KHR)===false){ctx.__shaftPendingShaders.push(s);}"
                + "else if(ctx.getShaderParameter(s,ctx.COMPILE_STATUS)===false){window.__shaftWebGlShaderErrors.push(ctx.getShaderInfoLog(s)||'Shader compile failed');}return r;};}"
                + "var origLink=ctx.linkProgram;"
                + "if(typeof origLink==='function'){ctx.linkProgram=function(p){ctx.__shaftLastProgram=p;var r=origLink.apply(this,arguments);"
                + "if(kExt&&ctx.getProgramParameter(p,kExt.COMPLETION_STATUS_KHR)===false){ctx.__shaftPendingPrograms.push(p);}"
                + "else if(ctx.getProgramParameter(p,ctx.LINK_STATUS)===false){window.__shaftWebGlShaderErrors.push(ctx.getProgramInfoLog(p)||'Program link failed');}return r;};}}"
                + "return ctx;};"
                + "var baseEpoch=Date.now(),nowMs=0,nextId=1,q=new Map();"
                + "performance.now=function(){return nowMs;};"
                + "Date.now=function(){return baseEpoch+nowMs;};"
                + "window.requestAnimationFrame=function(cb){var id=nextId++;q.set(id,cb);return id;};"
                + "window.cancelAnimationFrame=function(id){q.delete(id);};"
                + "window.__shaftSetFrameTime=function(tMs){nowMs=Number(tMs)||0;"
                + "var run=Array.from(q.values());q.clear();for(var i=0;i<run.length;i++){run[i](nowMs);}"
                + "if(window.rafDriver&&typeof window.rafDriver.tick==='function'){window.rafDriver.tick(nowMs);}"
                + "return nowMs;};"
                + "window.__shaftRenderAtFrame=function(idx,fps){"
                + "var rate=(Number(fps)>0)?Number(fps):60;"
                + "var t=(Number(idx)||0)*(1000/rate);"
                + "if(typeof window.__renderAtFrame==='function'){window.__renderAtFrame(idx,rate);}"
                + "return window.__shaftSetFrameTime(t);};"
                + "window.__shaftStepWebGlFrame=window.__shaftRenderAtFrame;"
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
