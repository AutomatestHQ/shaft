package com.shaft.dashboard;

import com.shaft.dashboard.internal.SwingControlWindow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DashboardFacadeAndMainTest {

    @Test
    void runsMainCliFlagsHelpVersionSelfTestSchedulesAndAllure(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("maven-repo"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        String posixScript = "#!/bin/sh\necho 'Tests run: 1, Failures: 0, Errors: 0, Skipped: 0'\nexit 0\n";
        Path mvnw = repo.resolve("mvnw");
        Files.writeString(mvnw, posixScript, StandardCharsets.UTF_8);
        mvnw.toFile().setExecutable(true);
        Files.writeString(repo.resolve("mvnw.cmd"), "@echo off\r\nexit /b 0\r\n", StandardCharsets.UTF_8);

        StringWriter helpOut = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--help"}, new PrintWriter(helpOut, true), new PrintWriter(new StringWriter(), true), false));
        assertEquals(0, DashboardMain.run(
                new String[]{"-h"}, new PrintWriter(new StringWriter(), true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(helpOut.toString().contains("--self-test"));
        assertTrue(helpOut.toString().contains("--brand-allure"));

        StringWriter verOut = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--version"}, new PrintWriter(verOut, true), new PrintWriter(new StringWriter(), true), false));
        assertEquals(0, DashboardMain.run(
                new String[]{"-V"}, new PrintWriter(new StringWriter(), true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(verOut.toString().contains("shaft-dashboard"));

        assertEquals(2, DashboardMain.run(
                new String[]{"--unknown-flag"}, new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter()), false));
        assertEquals(2, DashboardMain.run(
                new String[]{"--port=99999"}, new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter()), false));
        assertEquals(2, DashboardMain.run(
                new String[]{"--port"}, new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter()), false));
        assertEquals(2, DashboardMain.run(
                new String[]{"--bind", "0.0.0.0", "--repo", repo.toString()},
                new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter()), false));
        assertEquals(2, DashboardMain.run(
                new String[]{"--bind=0.0.0.0", "--auth-mode=token", "--auth-config=" + temp.resolve("missing.json"),
                        "--repo", repo.toString()},
                new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter()), false));

        StringWriter selfOut = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--self-test", "--json", "--repo", repo.toString()},
                new PrintWriter(selfOut, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(selfOut.toString().contains("\"passed\" : true"));

        StringWriter emptySchedOut = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--list-schedules", "--repo", repo.toString()},
                new PrintWriter(emptySchedOut, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(emptySchedOut.toString().contains("No scheduled pipelines"));

        DashboardFacade.upsertSchedule(repo, Map.of(
                "id", "main-smoke",
                "name", "Main Smoke",
                "scheduleType", "nightly",
                "timeOfDay", "02:30",
                "runConfig", Map.of("testScope", "all", "autoAllure", false)));

        StringWriter listOut = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--list-schedules", "--repo=" + repo},
                new PrintWriter(listOut, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(listOut.toString().contains("main-smoke"));

        StringWriter listJsonOut = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--list-schedules", "--json", "--repo", repo.toString()},
                new PrintWriter(listJsonOut, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(listJsonOut.toString().contains("main-smoke"));

        StringWriter runOut = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--run-schedule=main-smoke", "--json", "--repo", repo.toString()},
                new PrintWriter(runOut, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(runOut.toString().contains("\"passed\""));
        assertEquals(0, DashboardFacade.executeRunSchedule(
                repo, "main-smoke", false, new PrintWriter(new StringWriter(), true), new PrintWriter(new StringWriter(), true)));
        assertEquals(2, DashboardFacade.executeRunSchedule(
                repo, "does-not-exist", false, new PrintWriter(new StringWriter(), true), new PrintWriter(new StringWriter(), true)));

        assertEquals(2, DashboardMain.run(
                new String[]{"--run-schedule", "does-not-exist", "--repo", repo.toString()},
                new PrintWriter(new StringWriter(), true), new PrintWriter(new StringWriter(), true), false));

        // Missing vs populated Allure generation
        assertEquals(1, DashboardMain.run(
                new String[]{"--generate-allure", "--json", "--repo", repo.toString()},
                new PrintWriter(new StringWriter(), true), new PrintWriter(new StringWriter(), true), false));
        Path allureDir = Files.createDirectories(repo.resolve("allure-results"));
        Files.writeString(allureDir.resolve("1-result.json"),
                "{\"uuid\":\"1\",\"name\":\"ok\",\"status\":\"passed\"}", StandardCharsets.UTF_8);
        StringWriter genJson = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--generate-allure", "--json", "--repo", repo.toString()},
                new PrintWriter(genJson, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(genJson.toString().contains("\"reportPath\""));

        StringWriter genText = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--generate-allure", "--repo", repo.toString()},
                new PrintWriter(genText, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(!genText.toString().isBlank() && genText.toString().contains(".html"));

        StringWriter brandAliasJson = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--brand-allure", "--json", "--repo", repo.toString()},
                new PrintWriter(brandAliasJson, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(brandAliasJson.toString().contains("\"reportPath\""));

        // Interactive server startServerAndBlock interrupted cleanly
        java.util.concurrent.CountDownLatch startedLatch = new java.util.concurrent.CountDownLatch(1);
        StringWriter srvOut = new StringWriter();
        java.io.Writer watching = new java.io.Writer() {
            @Override
            public void write(char[] cbuf, int off, int len) {
                srvOut.write(cbuf, off, len);
                if (srvOut.toString().contains("SHAFT Execution Dashboard running at")) {
                    startedLatch.countDown();
                }
            }
            @Override
            public void flush() { }
            @Override
            public void close() { }
        };
        java.util.concurrent.atomic.AtomicInteger srvExit = new java.util.concurrent.atomic.AtomicInteger(-1);
        Thread srvThread = new Thread(() -> srvExit.set(DashboardMain.run(
                new String[]{"--port", "0", "--no-open", "--repo", repo.toString()},
                new PrintWriter(watching, true), new PrintWriter(new StringWriter(), true), false)), "dash-main-srv");
        srvThread.setDaemon(true);
        srvThread.start();
        assertTrue(startedLatch.await(10, java.util.concurrent.TimeUnit.SECONDS));
        srvThread.interrupt();
        srvThread.join(5000);
        assertEquals(0, srvExit.get());

        // resolveRepoRoot Gradle nested sub-directory & facade helpers
        Path gradleRepo = Files.createDirectories(temp.resolve("gradle-repo"));
        Files.writeString(gradleRepo.resolve("build.gradle.kts"), "plugins { java }", StandardCharsets.UTF_8);
        Path nested = Files.createDirectories(gradleRepo.resolve("sub/nested"));
        assertEquals(gradleRepo.normalize(), DashboardFacade.resolveRepoRoot(nested.toString()));
        assertTrue(DashboardFacade.resolveRepoRoot(null).isAbsolute());
        assertFalse(DashboardFacade.listSchedules(repo).isEmpty());
        List<String> lines = new ArrayList<>();
        assertEquals(0, DashboardFacade.runScheduleBlocking(repo, "main-smoke", lines::add));
        assertFalse(lines.isEmpty());
        assertEquals(0, DashboardMain.run(
                new String[]{"--self-test", "--repo", repo.toString()},
                new PrintWriter(new StringWriter(), true), new PrintWriter(new StringWriter(), true), false));
        assertEquals(2, DashboardMain.run(
                new String[]{"--help", "--bind"},
                new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter()), false));

        // Unsupported auth mode fails closed before bind, and headlessExecution=true suppresses SwingControlWindow
        StringWriter authErrOut = new StringWriter();
        int badAuthCode = DashboardMain.run(
                new String[]{"--bind=0.0.0.0", "--auth-mode=bogus", "--repo", repo.toString()},
                new PrintWriter(new StringWriter()), new PrintWriter(authErrOut, true), false);
        assertEquals(2, badAuthCode);
        assertTrue(!authErrOut.toString().isBlank());
        String prevHeadless = System.getProperty("headlessExecution");
        System.setProperty("headlessExecution", "true");
        try {
            assertNull(SwingControlWindow.openIfInteractive(
                    "http://127.0.0.1:0", repo, () -> { }, () -> { }));
        } finally {
            if (prevHeadless == null) {
                System.clearProperty("headlessExecution");
            } else {
                System.setProperty("headlessExecution", prevHeadless);
            }
        }
    }

    @Test
    void runsThemeInitValidateAndStartupContrastWarning(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);

        // init-theme / --init-theme, --output / -o, --force, and --validate-theme CLI & facade flows (#8872)
        Path themeFile = repo.resolve("brand/theme.json");
        StringWriter initText = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"init-theme", "--output=" + themeFile, "--repo", repo.toString()},
                new PrintWriter(initText, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(initText.toString().contains("Created WCAG 2.2 AA"));

        // Existing file without --force fails in both text and JSON modes
        StringWriter initDupErr = new StringWriter();
        assertEquals(1, DashboardMain.run(
                new String[]{"--init-theme", "-o", themeFile.toString(), "--repo", repo.toString()},
                new PrintWriter(new StringWriter(), true), new PrintWriter(initDupErr, true), false));
        assertTrue(initDupErr.toString().contains("--force"));

        StringWriter initDupJson = new StringWriter();
        assertEquals(1, DashboardMain.run(
                new String[]{"--init-theme", "--output", themeFile.toString(), "--json", "--repo", repo.toString()},
                new PrintWriter(initDupJson, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(initDupJson.toString().replace(" ", "").contains("\"created\":false"), initDupJson.toString());

        // --force overwrites and emits JSON when requested
        StringWriter initForceJson = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--init-theme", "-o=" + themeFile, "--force", "--json", "--repo", repo.toString()},
                new PrintWriter(initForceJson, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(initForceJson.toString().replace(" ", "").contains("\"wcagCompliant\":true"), initForceJson.toString());

        // Valid theme passes --validate-theme in both text and JSON modes
        StringWriter valOkText = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--validate-theme=" + themeFile, "--repo", repo.toString()},
                new PrintWriter(valOkText, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(valOkText.toString().contains("Theme OK"));

        StringWriter valOkJson = new StringWriter();
        assertEquals(0, DashboardMain.run(
                new String[]{"--validate-theme", themeFile.toString(), "--json", "--repo", repo.toString()},
                new PrintWriter(valOkJson, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(valOkJson.toString().replace(" ", "").contains("\"valid\":true"), valOkJson.toString());

        // Low-contrast theme fails --validate-theme in both text and JSON modes
        Path badContrast = repo.resolve("brand/low-contrast.json");
        Files.writeString(badContrast,
                "{\"accentColor\":\"#FFFFFF\",\"lightBg\":\"#FFFFFF\",\"lightSurface\":\"#FFFFFF\",\"lightText\":\"#EEEEEE\"}",
                StandardCharsets.UTF_8);
        StringWriter valFailErr = new StringWriter();
        assertEquals(1, DashboardMain.run(
                new String[]{"--validate-theme", badContrast.toString(), "--repo", repo.toString()},
                new PrintWriter(new StringWriter(), true), new PrintWriter(valFailErr, true), false));
        assertTrue(valFailErr.toString().contains("FAILED"));

        StringWriter valFailJson = new StringWriter();
        assertEquals(1, DashboardMain.run(
                new String[]{"--validate-theme", badContrast.toString(), "--json", "--repo", repo.toString()},
                new PrintWriter(valFailJson, true), new PrintWriter(new StringWriter(), true), false));
        assertTrue(valFailJson.toString().replace(" ", "").contains("\"valid\":false"), valFailJson.toString());

        // Missing theme file fails --validate-theme cleanly in text and JSON modes
        Path missingTheme = repo.resolve("brand/missing.json");
        assertEquals(1, DashboardFacade.executeValidateTheme(
                repo, missingTheme, false, new PrintWriter(new StringWriter(), true), new PrintWriter(new StringWriter(), true)));
        StringWriter missingJson = new StringWriter();
        assertEquals(1, DashboardFacade.executeValidateTheme(
                repo, missingTheme, true, new PrintWriter(missingJson, true), new PrintWriter(new StringWriter(), true)));
        assertTrue(missingJson.toString().contains("\"error\""));

        // Startup with low-contrast theme emits contrast warning on stderr without refusing boot
        java.util.concurrent.CountDownLatch warnLatch = new java.util.concurrent.CountDownLatch(1);
        StringWriter warnErr = new StringWriter();
        java.io.Writer warnWatching = new java.io.Writer() {
            final StringBuilder buf = new StringBuilder();
            @Override
            public void write(char[] cbuf, int off, int len) {
                buf.append(cbuf, off, len);
                if (buf.toString().contains("SHAFT Execution Dashboard running at")) {
                    warnLatch.countDown();
                }
            }
            @Override
            public void flush() { }
            @Override
            public void close() { }
        };
        Thread warnSrv = new Thread(() -> DashboardMain.run(
                new String[]{"--port", "0", "--no-open", "--theme-config=" + badContrast, "--repo", repo.toString()},
                new PrintWriter(warnWatching, true), new PrintWriter(warnErr, true), false), "dash-warn-srv");
        warnSrv.setDaemon(true);
        warnSrv.start();
        assertTrue(warnLatch.await(10, java.util.concurrent.TimeUnit.SECONDS));
        warnSrv.interrupt();
        warnSrv.join(5000);
        assertTrue(warnErr.toString().contains("[theme-contrast-warning]"));
    }
}
