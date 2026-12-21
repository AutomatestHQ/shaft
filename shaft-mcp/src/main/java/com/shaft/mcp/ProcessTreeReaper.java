package com.shaft.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Reaps a process and its descendants on timeout or cancellation.
 */
public final class ProcessTreeReaper {
    private ProcessTreeReaper() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Destroys descendants first, then the root process, and waits briefly for exit.
     *
     * @param process root process
     * @return {@code true} when the root is no longer alive
     */
    public static boolean reap(Process process) {
        if (process == null) {
            return true;
        }
        List<ProcessHandle> descendants = new ArrayList<>(process.descendants().toList());
        for (int i = descendants.size() - 1; i >= 0; i--) {
            descendants.get(i).destroyForcibly();
        }
        process.destroyForcibly();
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        boolean descendantsAlive = process.descendants().anyMatch(ProcessHandle::isAlive);
        return !process.isAlive() && !descendantsAlive;
    }
}
