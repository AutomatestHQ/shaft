package com.shaft.gui.browser.internal;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Popup/tab close guard that restores a surviving driver handle after {@code closesWindow}.
 */
public final class ClosesWindowGuard {
    private ClosesWindowGuard() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Resolves the handle that should remain active after a window closes.
     *
     * @param handlesBefore handles present before the close
     * @param handlesAfter handles present after the close
     * @param closedHandle handle that was closed
     * @param previousActive handle that was active before the close
     * @return a surviving handle
     */
    public static String survivingHandle(
            Set<String> handlesBefore,
            Set<String> handlesAfter,
            String closedHandle,
            String previousActive) {
        Objects.requireNonNull(handlesAfter, "handlesAfter");
        if (handlesAfter.isEmpty()) {
            throw new IllegalStateException("No surviving window handle remains after close.");
        }
        if (previousActive != null && handlesAfter.contains(previousActive) && !previousActive.equals(closedHandle)) {
            return previousActive;
        }
        Set<String> survivors = new LinkedHashSet<>(handlesAfter);
        if (closedHandle != null) {
            survivors.remove(closedHandle);
        }
        if (survivors.isEmpty()) {
            return handlesAfter.iterator().next();
        }
        if (handlesBefore != null) {
            for (String handle : handlesBefore) {
                if (survivors.contains(handle)) {
                    return handle;
                }
            }
        }
        return survivors.iterator().next();
    }
}
