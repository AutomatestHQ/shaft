package com.shaft.mcp.guard;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * 12-slot session ring-buffer loop breaker detecting 3x dead-clicks and {@code A-B-A-B}
 * redirect oscillation while permitting monotonic pagination (#8578).
 */
public final class McpSessionStuckDetector {
    /** One recorded MCP step signature. */
    public record StepSignature(String tool, String argsHash, String axDigest) {
    }

    private static final int CAPACITY = 12;
    private final Deque<StepSignature> ring = new ArrayDeque<>(CAPACITY);

    /** Records a step and returns {@code true} when stuck (3x identical or {@code A-B-A-B} oscillation). */
    public synchronized boolean recordAndCheckStuck(StepSignature step) {
        if (step == null) {
            return false;
        }
        if (ring.size() == CAPACITY) {
            ring.removeFirst();
        }
        ring.addLast(step);
        List<StepSignature> recent = List.copyOf(ring);
        int n = recent.size();
        if (n >= 3 && recent.get(n - 1).equals(recent.get(n - 2))
                && recent.get(n - 2).equals(recent.get(n - 3))) {
            return true;
        }
        return n >= 4
                && recent.get(n - 1).equals(recent.get(n - 3))
                && recent.get(n - 2).equals(recent.get(n - 4))
                && !recent.get(n - 1).equals(recent.get(n - 2));
    }

    /** Clears recorded step history. */
    public synchronized void reset() {
        ring.clear();
    }
}
