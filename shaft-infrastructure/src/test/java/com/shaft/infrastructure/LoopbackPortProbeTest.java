package com.shaft.infrastructure;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoopbackPortProbeTest {

    @TempDir
    Path tempDir;

    @Test
    void acceptsUnboundPortAndRejectsOccupiedLoopbackPort() throws Exception {
        int port;
        try (ServerSocketChannel probe = ServerSocketChannel.open()) {
            probe.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 0));
            port = ((InetSocketAddress) probe.getLocalAddress()).getPort();
            IOException failure = assertThrows(IOException.class,
                    () -> LoopbackPortProbe.requireAvailablePort(port, "TestService"));
            assertTrue(failure.getMessage().contains("TestService loopback port " + port));
        }
        assertDoesNotThrow(() -> LoopbackPortProbe.requireAvailablePort(port, "TestService"));
    }

    @Test
    void setupPlanStoreWritesAtomicallyEvenForShortFileNames() throws Exception {
        Path shortName = tempDir.resolve("a");
        SetupAction action = new SetupAction(
                SetupTarget.ALLURE,
                SetupActionKind.INSTALL,
                "2.34.1",
                URI.create("https://example.invalid/allure"),
                "sha256:" + "a".repeat(64),
                123,
                false,
                Set.of());
        SetupPlan plan = SetupPlan.create(
                SetupProfile.REPORTING,
                SetupPlatform.LINUX,
                SetupArchitecture.X64,
                SetupMode.MANAGED,
                List.of(action));
        SetupPlanStore.write(shortName, plan);
        assertTrue(Files.isRegularFile(shortName));
        assertEquals(plan.digest(), SetupPlanStore.read(shortName).digest());
    }
}
