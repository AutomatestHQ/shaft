package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * Coordinates supervised accessibility worker isolation, stale-generation ref invalidation,
 * pre-click z-order occlusion verification, and Win32 SendInput pacing metadata for
 * {@link DesktopMcpService} without inflating {@code DesktopMcpService} past the 1,500-line cap.
 */
final class DesktopA11yRuntimeBridge implements AutoCloseable {
    static final String STALE_A11Y_REF_CODE = "SHAFT_STALE_A11Y_REF";

    private final SupervisedA11yWorker worker;
    private final Supplier<List<CoordinateMapperOcclusionPreflight.Window>> zOrderProvider;

    DesktopA11yRuntimeBridge() {
        this(new SupervisedA11yWorker(Duration.ofSeconds(5)), List::of);
    }

    DesktopA11yRuntimeBridge(
            SupervisedA11yWorker worker,
            @Nullable Supplier<List<CoordinateMapperOcclusionPreflight.Window>> zOrderProvider) {
        this.worker = Objects.requireNonNull(worker, "worker");
        this.zOrderProvider = zOrderProvider != null ? zOrderProvider : List::of;
    }

    int generation() {
        return worker.generation();
    }

    <T> SupervisedA11yWorker.GenerationResult<T> runAccessibilityQueryWithGeneration(Callable<T> query) {
        return worker.callWithGeneration(query);
    }

    void assertRefGenerationCurrent(String ref, int capturedGeneration) {
        if (capturedGeneration <= 0) {
            return;
        }
        if (worker.isStale(ref, capturedGeneration)) {
            throw new IllegalStateException(
                    STALE_A11Y_REF_CODE + ": desktop accessibility ref " + ref
                            + " belongs to generation " + capturedGeneration
                            + " (active generation=" + worker.generation()
                            + "); re-run desktop_inspect_tree.");
        }
    }

    @Nullable Map<String, Object> occlusionDiagnostic(int x, int y, @Nullable String targetWindowId) {
        if (targetWindowId == null || targetWindowId.isBlank()) {
            return null;
        }
        List<CoordinateMapperOcclusionPreflight.Window> zOrder = zOrderProvider.get();
        if (zOrder == null || zOrder.isEmpty()) {
            return null;
        }
        Map<String, Object> preflight = CoordinateMapperOcclusionPreflight.preflight(x, y, targetWindowId, zOrder);
        if (!Boolean.TRUE.equals(preflight.get("occluded"))) {
            return null;
        }
        Map<String, Object> blocked = new LinkedHashMap<>();
        blocked.put("clicked", false);
        blocked.put("mode", "occlusion-preflight");
        blocked.put("x", x);
        blocked.put("y", y);
        blocked.put("occluded", true);
        blocked.put("focusOk", false);
        blocked.put("hitWindowId", preflight.getOrDefault("hitWindowId", ""));
        blocked.put("targetWindowId", preflight.getOrDefault("targetWindowId", ""));
        blocked.put("diagnostic", "Pre-click occlusion detected: point (" + x + "," + y + ") hits '"
                + preflight.getOrDefault("hitWindowId", "") + "' instead of target '" + targetWindowId + "'.");
        return blocked;
    }

    /**
     * Attaches Win32 pacing metadata for PowerShell {@code SendKeys.SendWait} fallback, explicitly
     * reporting {@code eventsVerified=false} and {@code verificationMode="unverified_sendwait"}
     * because {@code SendWait} does not expose a native {@code SendInput} inserted-event count.
     */
    static Map<String, Object> attachWin32PacingMetadata(
            Map<String, Object> rawResult, String text, int requestedIntervalMs) {
        return attachWin32PacingMetadata(rawResult, text, requestedIntervalMs, null);
    }

    /**
     * Attaches Win32 pacing metadata; marks {@code eventsVerified=true} only when a live native
     * {@code SendInput} event count is provided for non-empty text and matches {@code expectedEvents}.
     */
    static Map<String, Object> attachWin32PacingMetadata(
            Map<String, Object> rawResult,
            String text,
            int requestedIntervalMs,
            @Nullable Integer nativeInsertedEvents) {
        int paced = Win32SendInputPacer.pacedIntervalMs(requestedIntervalMs);
        int expected = Win32SendInputPacer.expectedEvents(text);
        boolean ok = Boolean.TRUE.equals(rawResult.get("typed"));
        boolean verified = ok && nativeInsertedEvents != null && expected > 0
                && Win32SendInputPacer.insertedAll(text, nativeInsertedEvents);
        String mode = nativeInsertedEvents == null ? "unverified_sendwait" : "native_sendinput";
        Map<String, Object> enriched = new LinkedHashMap<>(rawResult);
        enriched.put("intervalMs", paced);
        enriched.put("expectedEvents", expected);
        enriched.put("insertedEvents", nativeInsertedEvents == null ? Integer.valueOf(-1) : nativeInsertedEvents);
        enriched.put("eventsVerified", verified);
        enriched.put("verificationMode", mode);
        return enriched;
    }

    Map<String, Object> captureIndependenceMetadata() {
        return worker.captureIndependentOfWorker();
    }

    @Override
    public void close() {
        worker.close();
    }
}
