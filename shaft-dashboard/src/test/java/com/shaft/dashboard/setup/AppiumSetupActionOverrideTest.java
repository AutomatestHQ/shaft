package com.shaft.dashboard.setup;

import com.shaft.dashboard.probe.SystemProbe;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppiumSetupActionOverrideTest {

    @Test
    void buildStartCommandIncludesSessionOverrideByDefaultAcrossOsAndLaunchModes() {
        String prev = System.getProperty(AppiumSetupAction.SESSION_OVERRIDE_PROPERTY);
        try {
            System.clearProperty(AppiumSetupAction.SESSION_OVERRIDE_PROPERTY);
            List<String> posixBin = AppiumSetupAction.buildStartCommand("linux", "/usr/bin/appium");
            assertTrue(posixBin.contains("--session-override"), posixBin::toString);
            assertTrue(posixBin.contains("--relaxed-security"), posixBin::toString);

            List<String> jsEntry = AppiumSetupAction.buildStartCommand("linux", "/opt/appium/main.js");
            assertTrue(jsEntry.contains("--session-override"), jsEntry::toString);
            assertTrue(jsEntry.contains("/opt/appium/main.js"), jsEntry::toString);

            List<String> winCmd = AppiumSetupAction.buildStartCommand("windows", "appium.cmd");
            assertTrue(winCmd.contains("--session-override"), winCmd::toString);
            assertEquals("cmd", winCmd.get(0));
        } finally {
            restoreProperty(prev);
        }
    }

    @Test
    void buildStartCommandOmitsSessionOverrideWhenExplicitlyDisabled() {
        String prev = System.getProperty(AppiumSetupAction.SESSION_OVERRIDE_PROPERTY);
        try {
            assertFalse(AppiumSetupAction.buildStartCommand(
                    "linux", "/usr/bin/appium", new AppiumSetupAction.AppiumStartOptions(false, false))
                    .contains("--session-override"));

            System.setProperty(AppiumSetupAction.SESSION_OVERRIDE_PROPERTY, "false");
            assertFalse(AppiumSetupAction.isSessionOverrideEnabled());
            assertFalse(AppiumSetupAction.buildStartCommand("linux", "/usr/bin/appium")
                    .contains("--session-override"));

            System.setProperty(AppiumSetupAction.SESSION_OVERRIDE_PROPERTY, "0");
            assertFalse(AppiumSetupAction.isSessionOverrideEnabled());

            System.setProperty(AppiumSetupAction.SESSION_OVERRIDE_PROPERTY, "true");
            assertTrue(AppiumSetupAction.isSessionOverrideEnabled());
        } finally {
            restoreProperty(prev);
        }
    }

    @Test
    void startAppiumWithUrlWarnsWhenReusingExternalServer(@TempDir Path repo) throws Exception {
        HttpServer mockAppium = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockAppium.createContext("/status", ex -> {
            byte[] body = "{\"value\":{\"ready\":true}}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        mockAppium.start();
        try {
            String url = "http://127.0.0.1:" + mockAppium.getAddress().getPort();
            List<String> logs = new ArrayList<>();
            AppiumSetupAction action = new AppiumSetupAction(true, new SystemProbe(repo));
            int exit = action.startAppiumWithUrl(repo, "linux", url, null, logs::add);
            assertEquals(0, exit);
            assertTrue(logs.stream().anyMatch(line -> line.contains("--session-override") && line.contains("externally-started")),
                    logs::toString);
        } finally {
            mockAppium.stop(0);
        }
    }

    private static void restoreProperty(String prev) {
        if (prev == null) {
            System.clearProperty(AppiumSetupAction.SESSION_OVERRIDE_PROPERTY);
        } else {
            System.setProperty(AppiumSetupAction.SESSION_OVERRIDE_PROPERTY, prev);
        }
    }
}
