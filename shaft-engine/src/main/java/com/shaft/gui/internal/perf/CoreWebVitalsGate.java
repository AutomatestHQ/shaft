package com.shaft.gui.internal.perf;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Core Web Vitals ({@code CLS}, {@code LCP}, {@code INP}) culprit-node gate backed by a
 * zero-overhead buffered {@code PerformanceObserver} script and deterministic threshold checks.
 */
public final class CoreWebVitalsGate {
    private CoreWebVitalsGate() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Measured Core Web Vitals snapshot with culprit DOM selector attribution.
     *
     * @param cls cumulative layout shift score
     * @param clsCulpritSelector CSS selector of the largest shifting node, or {@code null}
     * @param lcpMs largest contentful paint in milliseconds
     * @param lcpCulpritSelector CSS selector of the LCP node, or {@code null}
     * @param inpMs interaction to next paint in milliseconds
     * @param inpCulpritSelector CSS selector of the slowest interaction target, or {@code null}
     */
    public record CwvSnapshot(
            double cls,
            @Nullable String clsCulpritSelector,
            double lcpMs,
            @Nullable String lcpCulpritSelector,
            double inpMs,
            @Nullable String inpCulpritSelector) {
    }

    /**
     * Passing/failing verdict with culprit attribution messages.
     *
     * @param passed {@code true} when all configured thresholds pass
     * @param violations ordered violation messages naming culprit selectors
     */
    public record CwvVerdict(boolean passed, List<String> violations) {
        /** Normalizes violation lists to immutable copies. */
        public CwvVerdict {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    /**
     * Returns the buffered {@code PerformanceObserver} collector snippet capturing
     * {@code layout-shift}, {@code largest-contentful-paint}, and {@code event} entries.
     *
     * @return zero-dependency collector script
     */
    public static String observerScript() {
        return "(function(){if(window.__shaftCwv)return;var s={cls:0,clsSel:null,maxShift:0,"
                + "lcpMs:0,lcpSel:null,inpMs:0,inpSel:null};"
                + "function sel(el){if(!el)return null;if(el.id)return '#'+el.id;"
                + "var c=el.className&&typeof el.className==='object'?el.className.baseVal:el.className;"
                + "return (el.tagName||'').toLowerCase()+(c?'.'+String(c).trim().split(/\\s+/)[0]:'');}"
                + "try{new PerformanceObserver(function(l){l.getEntries().forEach(function(e){"
                + "if(!e.hadRecentInput){s.cls+=e.value;if(e.value>s.maxShift&&e.sources&&e.sources[0]){"
                + "s.maxShift=e.value;s.clsSel=sel(e.sources[0].node);}}});}).observe({type:'layout-shift',buffered:true});}catch(e){}"
                + "try{new PerformanceObserver(function(l){var es=l.getEntries();var e=es[es.length-1];"
                + "if(e){s.lcpMs=e.startTime;s.lcpSel=sel(e.element);}}).observe({type:'largest-contentful-paint',buffered:true});}catch(e){}"
                + "try{new PerformanceObserver(function(l){l.getEntries().forEach(function(e){"
                + "if(e.duration>s.inpMs){s.inpMs=e.duration;s.inpSel=sel(e.target);}});}).observe({type:'event',buffered:true,durationThreshold:16});}catch(e){}"
                + "window.__shaftCwv=s;})();";
    }

    /**
     * Evaluates measured Core Web Vitals against explicit thresholds.
     *
     * @param snapshot measured vitals
     * @param maxCls maximum allowed CLS (for example {@code 0.1})
     * @param maxLcpMs maximum allowed LCP in ms (for example {@code 2500})
     * @param maxInpMs maximum allowed INP in ms (for example {@code 200})
     * @return structured verdict
     */
    public static CwvVerdict evaluate(CwvSnapshot snapshot, double maxCls, double maxLcpMs, double maxInpMs) {
        List<String> violations = new ArrayList<>();
        if (snapshot == null) {
            violations.add("CWV snapshot missing");
            return new CwvVerdict(false, List.copyOf(violations));
        }
        if (!Double.isFinite(snapshot.cls()) || snapshot.cls() < 0 || snapshot.cls() > maxCls) {
            violations.add("CLS " + snapshot.cls() + " invalid or > " + maxCls
                    + " (culprit=" + (snapshot.clsCulpritSelector() == null ? "unknown" : snapshot.clsCulpritSelector()) + ")");
        }
        if (!Double.isFinite(snapshot.lcpMs()) || snapshot.lcpMs() < 0 || snapshot.lcpMs() > maxLcpMs) {
            violations.add("LCP " + snapshot.lcpMs() + "ms invalid or > " + maxLcpMs + "ms"
                    + " (culprit=" + (snapshot.lcpCulpritSelector() == null ? "unknown" : snapshot.lcpCulpritSelector()) + ")");
        }
        if (!Double.isFinite(snapshot.inpMs()) || snapshot.inpMs() < 0 || snapshot.inpMs() > maxInpMs) {
            violations.add("INP " + snapshot.inpMs() + "ms invalid or > " + maxInpMs + "ms"
                    + " (culprit=" + (snapshot.inpCulpritSelector() == null ? "unknown" : snapshot.inpCulpritSelector()) + ")");
        }
        return new CwvVerdict(violations.isEmpty(), List.copyOf(violations));
    }
}
