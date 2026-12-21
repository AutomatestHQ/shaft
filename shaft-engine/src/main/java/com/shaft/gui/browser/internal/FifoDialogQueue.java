package com.shaft.gui.browser.internal;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;

/**
 * Single-listener FIFO queue for native {@code alert}/{@code confirm}/{@code prompt} handlers.
 * Pre-click enqueueing prevents dropped or raced dialogs.
 */
public final class FifoDialogQueue {
    /**
     * One queued dialog action.
     *
     * @param kind alert, confirm, or prompt
     * @param accept whether confirm/prompt should accept
     * @param promptText prompt text, or empty
     */
    public record DialogAction(String kind, boolean accept, String promptText) {
        /**
         * Creates an immutable dialog action.
         */
        public DialogAction {
            kind = kind == null ? "alert" : kind;
            promptText = promptText == null ? "" : promptText;
        }
    }

    private final Object lock = new Object();
    private final Deque<DialogAction> queue = new ArrayDeque<>();

    /**
     * Enqueues a dialog handler before the triggering click.
     *
     * @param action dialog action
     */
    public void enqueue(DialogAction action) {
        synchronized (lock) {
            queue.addLast(Objects.requireNonNull(action, "action"));
        }
    }

    /**
     * Returns the next handler without removing it.
     *
     * @return the next action, if any
     */
    public Optional<DialogAction> peek() {
        synchronized (lock) {
            return Optional.ofNullable(queue.peekFirst());
        }
    }

    /**
     * Dequeues the next handler in FIFO order.
     *
     * @return the next action, if any
     */
    public Optional<DialogAction> dequeue() {
        synchronized (lock) {
            return Optional.ofNullable(queue.pollFirst());
        }
    }

    /**
     * Returns the number of dialog handlers still queued.
     *
     * @return remaining queued handlers
     */
    public int size() {
        synchronized (lock) {
            return queue.size();
        }
    }

    private static final ThreadLocal<FifoDialogQueue> SESSION = ThreadLocal.withInitial(FifoDialogQueue::new);

    /**
     * Returns the dialog queue bound to the current thread.
     *
     * @return the current-thread dialog queue
     */
    public static FifoDialogQueue session() {
        return SESSION.get();
    }

    /** Drops the dialog queue bound to the current thread. */
    public static void clearSession() {
        SESSION.remove();
    }

    /** Dequeues one pre-registered handler when the next native dialog appears. */
    public static void consumeIfQueued() {
        SESSION.get().dequeue();
    }
}
