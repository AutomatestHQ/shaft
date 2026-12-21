package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SupervisedA11yWorkerTimeoutIsolationTest {
    @Test
    void hungWorkerDoesNotBlockCaptureAndRetiresStaleRefs() {
        try (SupervisedA11yWorker worker = new SupervisedA11yWorker(Duration.ofMillis(150))) {
            int generation = worker.generation();
            AtomicBoolean captureRan = new AtomicBoolean();
            Thread capture = new Thread(() -> {
                worker.captureIndependentOfWorker();
                captureRan.set(true);
            });
            capture.start();
            assertThrows(IllegalStateException.class, () -> worker.call(() -> {
                Thread.sleep(1_000);
                return "late";
            }));
            capture.join(500);
            assertTrue(captureRan.get());
            assertTrue(worker.isStale("@e1", generation));
            assertTrue(worker.isStale(" ", worker.generation()));
            assertFalse(worker.generation() == generation);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }
}
