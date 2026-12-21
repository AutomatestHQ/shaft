package com.shaft.doctor;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Per-check wall-clock timeout envelope. Default budget is 120 seconds.
 */
public final class DoctorTimeoutEnvelope {
    /** Default hard timeout. */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(2);

    private DoctorTimeoutEnvelope() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Runs a check under a hard timeout.
     *
     * @param name check name
     * @param timeout timeout, defaulting to 120s when null
     * @param task check body
     * @return structured diagnostic card
     */
    public static Map<String, Object> run(String name, Duration timeout, Callable<Boolean> task) {
        Duration budget = timeout == null ? DEFAULT_TIMEOUT : timeout;
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "shaft-doctor-timeout");
            thread.setDaemon(true);
            return thread;
        });
        Future<Boolean> future = executor.submit(task);
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("check", name == null ? "" : name);
        card.put("timeoutMs", budget.toMillis());
        try {
            boolean pass = Boolean.TRUE.equals(future.get(Math.max(1, budget.toMillis()), TimeUnit.MILLISECONDS));
            card.put("status", pass ? "PASS" : "FAIL");
            card.put("remediation", pass ? "" : "Inspect the redacted evidence and rerun the check.");
        } catch (TimeoutException exception) {
            future.cancel(true);
            card.put("status", "TIMEOUT_INCOMPLETE");
            card.put("remediation", "Increase the check budget or isolate the stalled probe.");
        } catch (Exception exception) {
            card.put("status", "FAIL");
            card.put("remediation", "The check threw; inspect doctor logs.");
        } finally {
            executor.shutdownNow();
        }
        card.put("evidence", "redacted");
        return card;
    }
}
