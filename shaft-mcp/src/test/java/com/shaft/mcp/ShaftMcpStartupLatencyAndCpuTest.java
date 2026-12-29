package com.shaft.mcp;

import com.sun.management.OperatingSystemMXBean;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic in-process startup latency, batch process CPU-time, and lazy-instantiation
 * benchmark for {@code shaft-mcp} under simultaneous (4 concurrent clients) and staggered
 * (250ms apart) Spring Boot {@code gateway} starts (#8754).
 */
class ShaftMcpStartupLatencyAndCpuTest {
    private static final int CLIENT_COUNT = 4;
    private static final long STAGGER_MS = 250L;

    private record ClientTiming(
            long spawnNanos,
            long initializeNanos,
            long firstToolsListNanos,
            long firstToolResultNanos) {
        double initializeMs() {
            return (initializeNanos - spawnNanos) / 1_000_000.0d;
        }

        double firstToolsListMs() {
            return (firstToolsListNanos - spawnNanos) / 1_000_000.0d;
        }

        double firstToolResultMs() {
            return (firstToolResultNanos - spawnNanos) / 1_000_000.0d;
        }
    }

    private record BatchResult(List<ClientTiming> timings, long batchCpuNanos) {
        double batchCpuSeconds() {
            return batchCpuNanos < 0L ? -1.0d : batchCpuNanos / 1_000_000_000.0d;
        }
    }

    @Test
    void gatewayStartupStaysLazyAndMeasuresSimultaneousAndStaggeredStarts() throws Exception {
        BatchResult simultaneous = runBatch(false);
        BatchResult staggered = runBatch(true);

        assertEquals(CLIENT_COUNT, simultaneous.timings().size());
        assertEquals(CLIENT_COUNT, staggered.timings().size());

        for (ClientTiming t : simultaneous.timings()) {
            assertMonotonic(t);
        }
        for (ClientTiming t : staggered.timings()) {
            assertMonotonic(t);
        }

        System.out.printf(
                "shaft-mcp benchmark simultaneous (n=%d): avgInit=%.1fms avgList=%.1fms avgCall=%.1fms batchProcessCpu=%.3fs%n",
                simultaneous.timings().size(),
                simultaneous.timings().stream().mapToDouble(ClientTiming::initializeMs).average().orElse(0.0d),
                simultaneous.timings().stream().mapToDouble(ClientTiming::firstToolsListMs).average().orElse(0.0d),
                simultaneous.timings().stream().mapToDouble(ClientTiming::firstToolResultMs).average().orElse(0.0d),
                simultaneous.batchCpuSeconds());
        System.out.printf(
                "shaft-mcp benchmark staggered (n=%d, %dms): avgInit=%.1fms avgList=%.1fms avgCall=%.1fms batchProcessCpu=%.3fs%n",
                staggered.timings().size(),
                STAGGER_MS,
                staggered.timings().stream().mapToDouble(ClientTiming::initializeMs).average().orElse(0.0d),
                staggered.timings().stream().mapToDouble(ClientTiming::firstToolsListMs).average().orElse(0.0d),
                staggered.timings().stream().mapToDouble(ClientTiming::firstToolResultMs).average().orElse(0.0d),
                staggered.batchCpuSeconds());
    }

    private static BatchResult runBatch(boolean staggered) throws Exception {
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(CLIENT_COUNT, runnable -> {
            Thread thread = new Thread(runnable, "shaft-mcp-bench");
            thread.setDaemon(true);
            return thread;
        });
        long cpuBefore = processCpuTimeNanos();
        try {
            List<Future<ClientTiming>> futures = new ArrayList<>(CLIENT_COUNT);
            for (int i = 0; i < CLIENT_COUNT; i++) {
                long delayMs = staggered ? i * STAGGER_MS : 0L;
                futures.add(pool.schedule(
                        ShaftMcpStartupLatencyAndCpuTest::runSingleClient,
                        delayMs,
                        TimeUnit.MILLISECONDS));
            }
            List<ClientTiming> results = new ArrayList<>(CLIENT_COUNT);
            for (Future<ClientTiming> future : futures) {
                results.add(future.get(90L, TimeUnit.SECONDS));
            }
            long cpuAfter = processCpuTimeNanos();
            long batchCpu = (cpuBefore >= 0L && cpuAfter >= cpuBefore) ? (cpuAfter - cpuBefore) : -1L;
            return new BatchResult(results, batchCpu);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5L, TimeUnit.SECONDS);
        }
    }

    private static ClientTiming runSingleClient() {
        long tSpawn = System.nanoTime();
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ShaftMcpApplication.class)
                .properties(
                        "spring.ai.mcp.server.enabled=false",
                        "spring.main.banner-mode=off",
                        "spring.main.log-startup-info=false",
                        "logging.level.root=ERROR")
                .run()) {
            long tInitialize = System.nanoTime();
            ConfigurableListableBeanFactory bf = ctx.getBeanFactory();

            // Verify lazy initialization left unselected domain services uninstantiated on startup.
            assertFalse(isSingletonInstantiated(bf, DatabaseMcpService.class),
                    "DatabaseMcpService must not be instantiated on default gateway startup");
            assertFalse(isSingletonInstantiated(bf, MobileService.class),
                    "MobileService must not be instantiated on default gateway startup");
            assertFalse(isSingletonInstantiated(bf, DesktopMcpService.class),
                    "DesktopMcpService must not be instantiated on default gateway startup");

            List<?> callbacks = ctx.getBean("shaftTools", List.class);
            assertEquals(4, callbacks.size(), "Default gateway mode must expose only the 4 gateway tools");

            GatewayMcpService gateway = ctx.getBean(GatewayMcpService.class);
            Map<String, Object> toolsets = gateway.listToolsets();
            long tFirstToolsList = System.nanoTime();
            assertEquals(64, String.valueOf(toolsets.get("toolsManifestSha256")).length());

            // listToolsets must hash static tool-index.json without resolving domain beans.
            assertFalse(isSingletonInstantiated(bf, DatabaseMcpService.class),
                    "listToolsets must not instantiate DatabaseMcpService");
            assertFalse(isSingletonInstantiated(bf, MobileService.class),
                    "listToolsets must not instantiate MobileService");
            assertFalse(isSingletonInstantiated(bf, DesktopMcpService.class),
                    "listToolsets must not instantiate DesktopMcpService");

            // Unknown tool must fail cleanly without resolving all 22 domain services.
            assertThrows(IllegalArgumentException.class,
                    () -> gateway.callTool("nonexistent_probe_tool", Map.of()));
            assertFalse(isSingletonInstantiated(bf, DatabaseMcpService.class),
                    "unknown tool call must not instantiate DatabaseMcpService");

            // First valid call resolves only the target toolset's service bean lazily.
            Object callResult = gateway.callTool("properties_list", Map.of());
            long tFirstToolResult = System.nanoTime();
            assertNotNull(callResult);
            assertNotNull(gateway.callTool("properties_list", Map.of()));
            assertTrue(isSingletonInstantiated(bf, PropertiesMcpService.class),
                    "properties_list call should lazily instantiate PropertiesMcpService");
            assertFalse(isSingletonInstantiated(bf, DatabaseMcpService.class),
                    "properties_list call must not instantiate unrelated DatabaseMcpService");
            assertFalse(isSingletonInstantiated(bf, MobileService.class),
                    "properties_list call must not instantiate unrelated MobileService");
            assertFalse(isSingletonInstantiated(bf, DesktopMcpService.class),
                    "properties_list call must not instantiate unrelated DesktopMcpService");

            return new ClientTiming(tSpawn, tInitialize, tFirstToolsList, tFirstToolResult);
        }
    }

    private static boolean isSingletonInstantiated(ConfigurableListableBeanFactory bf, Class<?> type) {
        for (String name : bf.getBeanNamesForType(type, true, false)) {
            if (bf.containsSingleton(name)) {
                return true;
            }
        }
        return false;
    }

    private static long processCpuTimeNanos() {
        var bean = ManagementFactory.getOperatingSystemMXBean();
        if (bean instanceof OperatingSystemMXBean sunBean) {
            return sunBean.getProcessCpuTime();
        }
        return -1L;
    }

    private static void assertMonotonic(ClientTiming timing) {
        assertTrue(timing.initializeNanos() >= timing.spawnNanos());
        assertTrue(timing.firstToolsListNanos() >= timing.initializeNanos());
        assertTrue(timing.firstToolResultNanos() >= timing.firstToolsListNanos());
        assertTrue(timing.firstToolResultMs() < 90_000.0d);
    }
}
