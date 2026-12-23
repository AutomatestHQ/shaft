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
        if (snapshot == null) {
            return new CwvVerdict(false, List.of("CWV snapshot missing"));
        }
        List<String> violations = new ArrayList<>();
        checkMetric(violations, "CLS", "", snapshot.cls(), maxCls, snapshot.clsCulpritSelector());
        checkMetric(violations, "LCP", "ms", snapshot.lcpMs(), maxLcpMs, snapshot.lcpCulpritSelector());
        checkMetric(violations, "INP", "ms", snapshot.inpMs(), maxInpMs, snapshot.inpCulpritSelector());
        return new CwvVerdict(violations.isEmpty(), List.copyOf(violations));
    }

    private static void checkMetric(
            List<String> violations, String label, String unit, double value, double max, @Nullable String culprit) {
        if (!Double.isFinite(max) || max < 0 || !Double.isFinite(value) || value < 0 || value > max) {
            String target = culprit == null ? "unknown" : culprit;
            violations.add(label + " " + value + unit + " invalid or > " + max + unit + " (culprit=" + target + ")");
        }
    }
}
