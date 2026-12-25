package com.shaft.mcp;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Serialized, generation-tracked accessibility worker that isolates hung native AX/UIA/AT-SPI calls.
 * On timeout, shuts down the wedged worker thread and swaps in a fresh executor while incrementing
 * the worker generation so stale refs fail fast.
 */
public final class SupervisedA11yWorker implements AutoCloseable {
    /** Atomic pair of worker generation and query result produced under that generation. */
    public record GenerationResult<T>(int generation, T value) {
    }

    private final Object executorLock = new Object();
    private ExecutorService executor = newWorkerExecutor();
    private final AtomicInteger generation = new AtomicInteger(1);
    private final Duration timeout;

    /**
     * @param timeout per-call timeout
     */
    public SupervisedA11yWorker(Duration timeout) {
        this.timeout = timeout == null ? Duration.ofSeconds(2) : timeout;
    }

    private static ExecutorService newWorkerExecutor() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "shaft-a11y-worker");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Returns the accessibility worker generation used to invalidate stale refs.
     *
     * @return current generation; stale {@code @eN} refs from older generations must be discarded
     */
    public int generation() {
        return generation.get();
    }

    /**
     * Runs an accessibility query on the worker thread.
     *
     * @param task query
     * @param <T> result type
     * @return result
     */
    public <T> T call(Callable<T> task) {
        return callWithGeneration(task).value();
    }

    /**
     * Runs an accessibility query and returns both the exact generation under which it ran and its
     * value atomically.
     *
     * @param task query
     * @param <T> result type
     * @return generation + value pair
     */
    public <T> GenerationResult<T> callWithGeneration(Callable<T> task) {
        Objects.requireNonNull(task, "task");
        synchronized (executorLock) {
            int runGen = generation.get();
            Future<T> future = executor.submit(task);
            try {
                T value = future.get(Math.max(1, timeout.toMillis()), TimeUnit.MILLISECONDS);
                return new GenerationResult<>(runGen, value);
            } catch (TimeoutException exception) {
                future.cancel(true);
                replaceWedgedExecutor();
                int nextGen = generation.incrementAndGet();
                throw new IllegalStateException("Accessibility worker timed out; generation=" + nextGen, exception);
            } catch (InterruptedException exception) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Accessibility worker interrupted", exception);
            } catch (Exception exception) {
                throw new IllegalStateException("Accessibility worker failed", exception);
            }
        }
    }

    private void replaceWedgedExecutor() {
        ExecutorService old = this.executor;
        this.executor = newWorkerExecutor();
        old.shutdownNow();
    }

    /**
     * Reports whether an element ref belongs to an older worker generation.
     *
     * @param ref element ref from a previous generation
     * @param capturedGeneration generation that produced the ref
     * @return {@code true} when the ref is blank or belongs to an older generation
     */
    public boolean isStale(String ref, int capturedGeneration) {
        if (ref == null || ref.isBlank()) {
            return true;
        }
        return capturedGeneration != generation.get();
    }

    /**
     * Capture can proceed even when the worker is busy; this method never joins the worker.
     *
     * @return capture metadata
     */
    public Map<String, Object> captureIndependentOfWorker() {
        return Map.of("captureBlockedByA11y", false, "generation", generation.get());
    }

    @Override
    public void close() {
        synchronized (executorLock) {
            executor.shutdownNow();
        }
    }
}
