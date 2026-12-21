package com.shaft.mcp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Zero-VRAM post-action predicates and speculative batch execution.
 */
public final class OsPredicateEvaluator {
    /** Predicate kinds. */
    public enum Kind {
        FOCUS_CHANGED,
        A11Y_SUBTREE_MUTATED,
        OCULIX_ROI_CHANGED,
        WINDOW_GEOMETRY_STABLE
    }

    /**
     * Snapshot used by predicates.
     *
     * @param focusOwner focused node id
     * @param a11yDigest accessibility subtree digest
     * @param roiHash visual ROI hash
     * @param geometryDigest window geometry digest
     */
    public record Snapshot(String focusOwner, String a11yDigest, String roiHash, String geometryDigest) {
    }

    /**
     * One speculative step.
     *
     * @param name step name
     * @param predicate predicate that must hold after the step
     * @param after snapshot after the step
     */
    public record Step(String name, Kind predicate, Snapshot after) {
    }

    private OsPredicateEvaluator() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Evaluates an OS predicate against snapshots taken before and after a step.
     *
     * @param kind predicate
     * @param before snapshot before
     * @param after snapshot after
     * @return {@code true} when the predicate holds
     */
    public static boolean holds(Kind kind, Snapshot before, Snapshot after) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        return switch (kind) {
            case FOCUS_CHANGED -> !Objects.equals(before.focusOwner(), after.focusOwner());
            case A11Y_SUBTREE_MUTATED -> !Objects.equals(before.a11yDigest(), after.a11yDigest());
            case OCULIX_ROI_CHANGED -> !Objects.equals(before.roiHash(), after.roiHash());
            case WINDOW_GEOMETRY_STABLE -> Objects.equals(before.geometryDigest(), after.geometryDigest());
        };
    }

    /**
     * Runs a speculative batch and halts at the first diverged step.
     *
     * @param initial snapshot before the first step
     * @param steps steps
     * @return structured result
     */
    public static Map<String, Object> speculativeBatch(Snapshot initial, List<Step> steps) {
        Snapshot current = initial;
        int completed = 0;
        for (Step step : steps) {
            if (!holds(step.predicate(), current, step.after())) {
                Map<String, Object> halted = new LinkedHashMap<>();
                halted.put("completedSteps", completed);
                halted.put("haltedAt", step.name());
                halted.put("freshState", step.after());
                return halted;
            }
            current = step.after();
            completed++;
        }
        Map<String, Object> done = new LinkedHashMap<>();
        done.put("completedSteps", completed);
        done.put("haltedAt", "");
        done.put("freshState", current);
        return done;
    }
}
