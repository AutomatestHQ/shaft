package com.shaft.gui.browser;

import com.shaft.gui.browser.internal.FifoDialogQueue;

/**
 * Pre-click dialog handlers for native alert, confirm, and prompt windows.
 */
public final class DialogQueue {
    private DialogQueue() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Queues the handler that the next native dialog should apply.
     *
     * @param kind alert, confirm, or prompt
     * @param accept {@code true} to accept, {@code false} to dismiss
     * @param promptText prompt text, or empty
     */
    public static void enqueueNext(String kind, boolean accept, String promptText) {
        FifoDialogQueue.session().enqueue(new FifoDialogQueue.DialogAction(kind, accept, promptText));
    }

    /**
     * Returns how many dialog handlers are still queued on this thread.
     *
     * @return pending handler count
     */
    public static int pending() {
        return FifoDialogQueue.session().size();
    }

    /**
     * Clears any queued dialog handlers bound to the current thread.
     */
    public static void clear() {
        FifoDialogQueue.clearSession();
    }
}
