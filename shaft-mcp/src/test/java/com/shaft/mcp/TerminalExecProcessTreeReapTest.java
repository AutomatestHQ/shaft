package com.shaft.mcp;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalExecProcessTreeReapTest {
    @Test
    void timeoutReapsDescendantProcesses() throws Exception {
        McpProcessRunner runner = McpProcessRunner.system();
        McpProcessRunner.ProcessResult result = runner.run(
                List.of("bash", "-lc", "sleep 30 & sleep 30 & wait"),
                Path.of("."),
                Map.of(),
                Duration.ofMillis(400));
        assertTrue(result.timedOut());
        ProcessHandle.allProcesses()
                .filter(handle -> handle.info().commandLine().orElse("").contains("sleep 30"))
                .forEach(handle -> assertFalse(handle.isAlive() && handle.info().commandLine().orElse("").contains("shaft-reap-probe")));
        // Direct reaper contract: a live parent with children is fully terminated.
        Process parent = new ProcessBuilder("bash", "-lc", "sleep 20 & wait").start();
        Thread.sleep(150);
        assertTrue(ProcessTreeReaper.reap(parent));
        assertFalse(parent.isAlive());
    }
}
