package com.shaft.dashboard.runner;

import com.shaft.dashboard.cloud.CloudTargetResolver;
import com.shaft.dashboard.hooks.PreflightHookRunner;
import com.shaft.dashboard.internal.DashboardProcessStreamer;
import com.shaft.dashboard.results.ResultInspector;
import com.shaft.dashboard.results.RunArchiver;
import com.shaft.dashboard.secrets.SecretsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestRunnerAndMatrixTest {

    private static void createFakeMavenWrapper(Path repo, boolean passTests) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        String status = passTests ? "passed" : "failed";
        String posixScript = String.join("\n",
                "#!/bin/sh",
                "mkdir -p allure-results",
                "printf '{\"uuid\":\"r1\",\"name\":\"sample\",\"status\":\"" + status + "\"}' > allure-results/r1-result.json",
                "echo 'Tests run: 1, Failures: " + (passTests ? "0" : "1") + ", Errors: 0, Skipped: 0'",
                "exit " + (passTests ? "0" : "1"));
        Path mvnw = repo.resolve("mvnw");
        Files.writeString(mvnw, posixScript + "\n", StandardCharsets.UTF_8);
        mvnw.toFile().setExecutable(true);

        String winScript = String.join("\r\n",
                "@echo off",
                "if not exist allure-results mkdir allure-results",
                "echo {\"uuid\":\"r1\",\"name\":\"sample\",\"status\":\"" + status + "\"} > allure-results\\r1-result.json",
                "echo Tests run: 1, Failures: " + (passTests ? "0" : "1") + ", Errors: 0, Skipped: 0",
                "exit /b " + (passTests ? "0" : "1"));
        Files.writeString(repo.resolve("mvnw.cmd"), winScript + "\r\n", StandardCharsets.UTF_8);
    }

    @Test
    void appliesContextAwareHeadedVsHeadlessDefaultsAndSupportsGradleAndCucumber(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("ctx-repo"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path featuresDir = Files.createDirectories(repo.resolve("src/test/resources/features"));
        Files.writeString(featuresDir.resolve("login.feature"), "Feature: Login\n  Scenario: Ok\n", StandardCharsets.UTF_8);

        ResultInspector inspector = new ResultInspector(repo);
        SecretsStore sec = new SecretsStore(repo);
        DefaultTargetProvider targetProvider = new DefaultTargetProvider(new CloudTargetResolver(sec), sec);

        DefaultExecutionPlanBuilder desktopLinux =
                new DefaultExecutionPlanBuilder(inspector, Map.of("DISPLAY", ":0"), "linux");
        Map<String, Object> immediateDesktop = desktopLinux.buildPlan(
                repo, Map.of("runType", "immediate", "testScope", "all"), targetProvider);
        assertEquals(false, immediateDesktop.get("headless"));
        assertTrue(String.valueOf(immediateDesktop.get("commandPreview")).contains("-DheadlessExecution=false"));

        Map<String, Object> nightlyDesktop = desktopLinux.buildPlan(
                repo, Map.of("runType", "nightly", "testScope", "all"), targetProvider);
        assertEquals(true, nightlyDesktop.get("headless"));
        assertTrue(String.valueOf(nightlyDesktop.get("commandPreview")).contains("-DheadlessExecution=true"));

        DefaultExecutionPlanBuilder ciBuilder =
                new DefaultExecutionPlanBuilder(inspector, Map.of("CI", "true", "DISPLAY", ":0"), "linux");
        assertEquals(true, ciBuilder.buildPlan(repo, Map.of("runType", "immediate"), targetProvider).get("headless"));
        assertEquals(false, ciBuilder.buildPlan(
                repo, Map.of("runType", "immediate", "headless", false), targetProvider).get("headless"));

        DefaultExecutionPlanBuilder noDisplayLinux =
                new DefaultExecutionPlanBuilder(inspector, Map.of(), "linux");
        assertEquals(true, noDisplayLinux.buildPlan(repo, Map.of("runType", "immediate"), targetProvider).get("headless"));

        Map<String, Object> featPlan = desktopLinux.buildPlan(
                repo, Map.of("testScope", "feature", "scopeId", "src/test/resources/features/login.feature"), targetProvider);
        assertTrue(Boolean.TRUE.equals(featPlan.get("suiteValid")));
        assertTrue(String.valueOf(featPlan.get("commandPreview")).contains("-Dcucumber.features="));
        Map<String, Object> tagPlan = desktopLinux.buildPlan(
                repo, Map.of("testScope", "feature", "scopeId", "@smoke"), targetProvider);
        assertTrue(Boolean.TRUE.equals(tagPlan.get("suiteValid")));
        assertTrue(String.valueOf(tagPlan.get("commandPreview")).contains("-Dcucumber.filter.tags=@smoke"));

        // Multi-group preview
        Map<String, Object> multiGroupPlan = desktopLinux.buildPlan(
                repo, Map.of("testScope", "group", "groups", List.of("smoke", "fast")), targetProvider);
        assertTrue(Boolean.TRUE.equals(multiGroupPlan.get("suiteValid")));
        assertTrue(String.valueOf(multiGroupPlan.get("commandPreview")).contains("smoke,fast")
                || String.valueOf(multiGroupPlan.get("commandPreview")).contains("target/shaft-dashboard/suites/"));

        Path gradleRepo = Files.createDirectories(temp.resolve("gradle-repo"));
        Files.writeString(gradleRepo.resolve("build.gradle.kts"), "plugins { java }", StandardCharsets.UTF_8);
        TestRunner gradleRunner = new TestRunner(gradleRepo, new DashboardProcessStreamer(gradleRepo));
        Map<String, Object> gradlePreview = gradleRunner.preview(Map.of(
                "testScope", "class",
                "customClass", "com.example.ApiTest",
                "customMethod", "checksHealth"));
        assertEquals("gradle", gradlePreview.get("buildTool"));
        assertTrue(String.valueOf(gradlePreview.get("commandPreview")).contains("--tests com.example.ApiTest.checksHealth"));
        assertTrue(String.valueOf(gradlePreview.get("commandPreview")).contains("-Dshaft.executionOrigin=dashboard"));
        assertTrue(String.valueOf(gradleRunner.preview(Map.of("testScope", "group", "scopeId", "smoke")).get("commandPreview"))
                .contains("-Dgroups=smoke"));
        assertTrue(Boolean.FALSE.equals(gradleRunner.preview(Map.of("testScope", "suite")).get("suiteValid")));
        assertTrue(Boolean.FALSE.equals(gradleRunner.preview(Map.of("testScope", "failed")).get("suiteValid")));
        assertTrue(Boolean.FALSE.equals(gradleRunner.preview(Map.of("testScope", "group", "scopeId", "")).get("suiteValid")));
        assertTrue(Boolean.FALSE.equals(gradleRunner.preview(Map.of("testScope", "feature", "scopeId", "")).get("suiteValid")));

        // Class + method scope + main properties fallback + invalid profile warning
        Path mainProps = Files.createDirectories(repo.resolve("src/main/resources/properties/staging"));
        Files.writeString(mainProps.resolve("custom.properties"), "env=staging\n", StandardCharsets.UTF_8);
        Map<String, Object> classPlan = desktopLinux.buildPlan(repo, Map.of(
                "testScope", "class",
                "customClass", "com.example.LoginTest",
                "customMethod", "canSignIn",
                "browser", "chrome",
                "profile", "staging"), targetProvider);
        assertEquals(true, classPlan.get("suiteValid"));
        String classCmd = String.valueOf(classPlan.get("commandPreview"));
        assertTrue(classCmd.contains("-Dtest=com.example.LoginTest#canSignIn"));
        assertTrue(classCmd.contains("-DtargetBrowserName=chrome"));
        assertTrue(classCmd.contains("-Dshaft.executionOrigin=dashboard"));
        assertTrue(classCmd.contains("-DpropertiesFolderPath=src/main/resources/properties/staging"));

        Map<String, Object> badProfilePlan = desktopLinux.buildPlan(repo, Map.of(
                "testScope", "all",
                "profile", "../escape",
                "headless", false), targetProvider);
        assertFalse(((List<?>) badProfilePlan.get("warnings")).isEmpty());

        Map<String, Object> transientPlan = desktopLinux.buildPlan(repo, Map.of(
                "testScope", "class",
                "customClass", "com.example.SmokeTest",
                "generateTransientSuite", true), targetProvider);
        assertTrue(String.valueOf(transientPlan.get("transientSuitePath")).contains("target/shaft-dashboard/suites/"));
    }

    @Test
    void executesSingleBatchMatrixRerunFailedAndArchives(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("exec-repo"));
        createFakeMavenWrapper(repo, true);
        Path suites = Files.createDirectories(repo.resolve("src/test/resources/suites"));
        Files.writeString(suites.resolve("smoke.xml"), "<suite name=\"Smoke\"/>", StandardCharsets.UTF_8);

        DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo);
        ResultInspector inspector = new ResultInspector(repo);
        SecretsStore secrets = new SecretsStore(repo);
        TestRunner runner = new TestRunner(repo, streamer, inspector, secrets);
        MatrixRunner matrixRunner = new MatrixRunner(repo, streamer, runner, inspector);

        assertThrows(IllegalArgumentException.class, () -> runner.previewBatch(Map.of()));
        assertThrows(IllegalArgumentException.class, () -> runner.startRun(Map.of(
                "testScope", "suite", "scopeId", "missing.xml")));
        assertThrows(IllegalArgumentException.class, () -> matrixRunner.previewMatrix(Map.of(
                "browsers", List.of("chrome", "firefox", "edge", "safari", "b5"),
                "targets", List.of("local", "browserstack", "saucelabs", "grid"))));

        // Batch preview & start
        Map<String, Object> batchPlan = runner.previewBatch(Map.of(
                "batchItems", List.of("src/test/resources/suites/smoke.xml", "com.example.SmokeTest"),
                "targetPlatform", "api"));
        assertEquals(true, batchPlan.get("suiteValid"));
        CountDownLatch batchDone = latchForTaskEnd(streamer);
        Map<String, Object> batchStarted = runner.startBatchRun(Map.of(
                "batchItems", List.of("src/test/resources/suites/smoke.xml"),
                "targetPlatform", "web"));
        assertEquals(true, batchStarted.get("accepted"));
        assertTrue(batchDone.await(15, TimeUnit.SECONDS));
        assertEquals("succeeded", streamer.getTask(String.valueOf(batchStarted.get("taskId"))).status);

        // Matrix preview & start (2 browsers)
        Map<String, Object> matrixPlan = matrixRunner.previewMatrix(Map.of(
                "browsers", List.of("chrome", "firefox"),
                "targets", List.of("local"),
                "platforms", List.of("web"),
                "devices", List.of("Pixel_8"),
                "profiles", List.of("qa"),
                "testScope", "all"));
        assertEquals(2, matrixPlan.get("legCount"));
        assertEquals(true, matrixPlan.get("suiteValid"));

        CountDownLatch matrixDone = latchForTaskEnd(streamer);
        Map<String, Object> matrixStarted = matrixRunner.startMatrix(Map.of(
                "browsers", List.of("chrome", "firefox"),
                "targets", List.of("local"),
                "testScope", "all",
                "autoAllure", true));
        assertEquals(true, matrixStarted.get("accepted"));
        assertTrue(matrixDone.await(15, TimeUnit.SECONDS));
        DashboardProcessStreamer.TaskInfo matrixTask = streamer.getTask(String.valueOf(matrixStarted.get("taskId")));
        assertNotNull(matrixTask);
        assertEquals("succeeded", matrixTask.status);
        assertFalse(matrixTask.snapshotArchivedFolders().isEmpty());

        // Explicit legs preview + fail matrix stopOnFailure
        Map<String, Object> explicitLegs = matrixRunner.previewMatrix(Map.of(
                "legs", List.of(Map.of("browser", "chrome"), Map.of("browser", "edge")),
                "testScope", "all"));
        assertEquals(2, explicitLegs.get("legCount"));

        assertEquals(false, runner.preview(Map.of("testScope", "failed")).get("suiteValid"));
        assertEquals(false, runner.preview(Map.of("testScope", "class", "customClass", "bad;class")).get("suiteValid"));
        assertEquals(false, runner.preview(Map.of("testScope", "class", "customClass", "com.example.Ok", "customMethod", "bad;method")).get("suiteValid"));
        assertEquals(false, runner.preview(Map.of("testScope", "feature", "scopeId", "missing.feature")).get("suiteValid"));
        assertEquals(false, runner.preview(Map.of("testScope", "feature", "scopeId", "@bad;tag")).get("suiteValid"));
        assertEquals(false, runner.preview(Map.of("testScope", "group", "groups", List.of("bad;grp"))).get("suiteValid"));

        // Single run
        CountDownLatch singleDone = latchForTaskEnd(streamer);
        Map<String, Object> singleStarted = runner.startRun(Map.of(
                "testScope", "suite",
                "scopeId", "src/test/resources/suites/smoke.xml",
                "autoAllure", false));
        assertTrue(singleDone.await(15, TimeUnit.SECONDS));
        assertEquals("succeeded", streamer.getTask(String.valueOf(singleStarted.get("taskId"))).status);

        // Re-run failed
        Path surefire = Files.createDirectories(repo.resolve("target/surefire-reports"));
        Files.writeString(surefire.resolve("testng-failed.xml"), """
                <suite name="Failed">
                  <test name="T">
                    <classes>
                      <class name="com.example.FailTest"/>
                    </classes>
                  </test>
                </suite>
                """, StandardCharsets.UTF_8);
        CountDownLatch rerunDone = latchForTaskEnd(streamer);
        Map<String, Object> rerunStarted = runner.reRunFailed(Map.of("autoAllure", false));
        assertTrue(rerunDone.await(15, TimeUnit.SECONDS));
        assertNotNull(streamer.getTask(String.valueOf(rerunStarted.get("taskId"))));

        // Fail wrapper stopOnFailure + lock contention + RunArchiver pruning
        Path failRepo = Files.createDirectories(temp.resolve("fail-repo"));
        createFakeMavenWrapper(failRepo, false);
        DashboardProcessStreamer failStreamer = new DashboardProcessStreamer(failRepo);
        TestRunner failRunner = new TestRunner(failRepo, failStreamer);
        assertTrue(failStreamer.tryReserveTestRun());
        try {
            assertThrows(IllegalStateException.class, () -> failRunner.startRun(Map.of("testScope", "all")));
            assertThrows(IllegalStateException.class, () -> failRunner.startBatchRun(Map.of("batchItems", List.of("com.example.A"))));
        } finally {
            failStreamer.releaseTestRunReservation();
        }
        CountDownLatch failBatchDone = latchForTaskEnd(failStreamer);
        Map<String, Object> failBatch = failRunner.startBatchRun(Map.of(
                "batchItems", List.of("com.example.A", "com.example.B"),
                "stopOnFailure", true,
                "autoAllure", false));
        assertTrue(failBatchDone.await(15, TimeUnit.SECONDS));
        assertEquals("failed", failStreamer.getTask(String.valueOf(failBatch.get("taskId"))).status);

        RunArchiver archiver = runner.getRunArchiver();
        assertNull(archiver.archiveRunResults(temp.resolve("empty-sub"), "", "", null));
        Map<String, Object> pruned = archiver.pruneArchives(repo, 1);
        assertEquals(1, pruned.get("keptCount"));
        assertThrows(IllegalArgumentException.class, () -> archiver.pruneArchives(repo, 0));

        // Single run with autoAllure=true + expired session JSON triggers warn-level preflight + Allure report generation
        String expJwt = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"HS256\"}".getBytes(StandardCharsets.UTF_8))
                + "." + java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"exp\":1000}".getBytes(StandardCharsets.UTF_8)) + ".sig";
        Files.writeString(repo.resolve("auth-session.json"),
                "{\"token\":\"" + expJwt + "\"}", StandardCharsets.UTF_8);
        CountDownLatch autoAllureDone = latchForTaskEnd(streamer);
        Map<String, Object> startedWithAllure = runner.startRun(Map.of(
                "testScope", "all",
                "autoAllure", true));
        assertTrue(autoAllureDone.await(15, TimeUnit.SECONDS));
        assertNotNull(streamer.getTask(String.valueOf(startedWithAllure.get("taskId"))));

        // MatrixRunner fail-fast stopOnFailure, lock contention, invalid leg, macOS headless & empty buildTool
        MatrixRunner failMatrix = new MatrixRunner(failRepo, failStreamer, failRunner, new ResultInspector(failRepo));
        assertTrue(failStreamer.tryReserveTestRun());
        try {
            assertThrows(IllegalStateException.class, () -> failMatrix.startMatrix(Map.of("testScope", "all")));
        } finally {
            failStreamer.releaseTestRunReservation();
        }
        assertThrows(IllegalArgumentException.class, () -> failMatrix.startMatrix(Map.of(
                "testScope", "suite", "scopeId", "missing.xml")));
        CountDownLatch failMatrixDone = latchForTaskEnd(failStreamer);
        Map<String, Object> fmRes = failMatrix.startMatrix(Map.of(
                "browsers", List.of("chrome", "firefox"),
                "testScope", "all",
                "stopOnFailure", true,
                "autoAllure", false));
        assertTrue(failMatrixDone.await(15, TimeUnit.SECONDS));
        assertEquals("failed", failStreamer.getTask(String.valueOf(fmRes.get("taskId"))).status);

        DefaultExecutionPlanBuilder macBuilder = new DefaultExecutionPlanBuilder(inspector, Map.of(), "macos");
        SecretsStore emptySecrets = new SecretsStore(repo);
        TargetProvider unreadyTarget = new DefaultTargetProvider(
                new CloudTargetResolver(emptySecrets), emptySecrets);
        assertEquals(false, macBuilder.buildPlan(repo, Map.of("runType", "immediate"), unreadyTarget).get("headless"));
        Path emptyRepo = Files.createDirectories(temp.resolve("no-build-repo"));
        assertEquals("none", macBuilder.buildPlan(
                emptyRepo, Map.of("testScope", "all", "target", "browserstack"), unreadyTarget).get("buildTool"));

        // #8414: local iOS emits -DtargetOperatingSystem=IOS & -Dmobile_automationName=XCUITest, and iphone normalizes to ios
        assertEquals("ios", com.shaft.dashboard.internal.DashboardRunValidator.normalizePlatform("iPhone"));
        Map<String, Object> iosLocalPlan = macBuilder.buildPlan(
                repo, Map.of("targetPlatform", "iphone", "target", "local", "testScope", "all"), unreadyTarget);
        @SuppressWarnings("unchecked")
        List<String> iosCmd = (List<String>) iosLocalPlan.get("cmdArgs");
        assertTrue(iosCmd.contains("-DtargetOperatingSystem=IOS"));
        assertTrue(iosCmd.contains("-Dmobile_automationName=XCUITest"));

        // Nightly / regression enables surefire rerunFailingTestsCount=1, preflight cache & recommended target resolution
        Map<String, Object> regPlan = macBuilder.buildPlan(
                repo, Map.of("runType", "regression", "testScope", "all"), unreadyTarget);
        @SuppressWarnings("unchecked")
        List<String> regCmd = (List<String>) regPlan.get("cmdArgs");
        assertTrue(regCmd.contains("-Dsurefire.rerunFailingTestsCount=1"));

        runner.clearPreflightCache();
        Map<String, Object> recWeb = runner.resolveRecommendedTarget("web");
        assertFalse(recWeb.isEmpty());
        assertEquals("local", recWeb.get("target"));
        assertTrue(Boolean.TRUE.equals(runner.preview(Map.of("targetPlatform", "web", "target", "local"))
                .get("canExecuteLocally")));

        // #8416: Windows OS family resolves mvnw.cmd (including spaces) and passes local execution safety check
        Path winRepo = Files.createDirectories(temp.resolve("win demo repo"));
        createFakeMavenWrapper(winRepo, true);
        DefaultExecutionPlanBuilder winBuilder = new DefaultExecutionPlanBuilder(
                new ResultInspector(winRepo), Map.of(), "windows");
        Map<String, Object> winPlan = winBuilder.buildPlan(winRepo, Map.of("testScope", "all"), unreadyTarget);
        assertEquals(true, winPlan.get("canExecuteLocally"));
        @SuppressWarnings("unchecked")
        List<String> winCmd = (List<String>) winPlan.get("cmdArgs");
        assertNotNull(winCmd);
        assertTrue(winCmd.get(0).endsWith("mvnw.cmd"));
    }

    @Test
    void previewsGeneratedXmlWithoutStrayFilesAppliesTargetOverridesAndSurfacesAutoResolvedApp(@TempDir Path temp)
            throws Exception {
        Path repo = Files.createDirectories(temp.resolve("parity-plan-repo"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path suitesDir = Files.createDirectories(repo.resolve("src/test/resources/suites"));
        Files.writeString(suitesDir.resolve("mobile-gate.xml"), """
                <!DOCTYPE suite SYSTEM "https://testng.org/testng-1.0.dtd">
                <suite name="MobileGate">
                  <test name="AndroidFlow">
                    <parameter name="platform" value="android"/>
                    <classes><class name="com.example.AndroidFlowTest"/></classes>
                  </test>
                  <test name="IosFlow">
                    <parameter name="platform" value="ios"/>
                    <classes><class name="com.example.IosFlowTest"/></classes>
                  </test>
                </suite>
                """, StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                taxonomy:
                  - id: mobileGate
                    label: Mobile Gate
                    source: suite-file
                    path: src/test/resources/suites/mobile-gate.xml
                parameters:
                  - key: platformFilter
                    label: Platform Filter
                    type: select
                    options: [both, android, ios]
                    default: android
                    injectAs: testFilter
                    propertyName: platform
                  - key: locale
                    label: Locale
                    type: text
                    default: ar
                    injectAs: testParameter
                    propertyName: locale
                  - key: excludeTag
                    label: Exclude Group
                    type: text
                    default: flaky
                    injectAs: excludeGroups
                    propertyName: excludeTag
                targets:
                  browserstack:
                    mavenProfile: cloud-bs
                    systemProperties:
                      cloud.region: eu-central
                  android:
                    systemProperties:
                      mobile.timeout: "60"
                """, StandardCharsets.UTF_8);

        ResultInspector inspector = new ResultInspector(repo);
        DefaultExecutionPlanBuilder builder = new DefaultExecutionPlanBuilder(inspector, Map.of("DISPLAY", ":0"), "linux");
        TargetProvider autoAppTargetProvider = new TargetProvider() {
            @Override
            public Map<String, Object> resolveTarget(Path r, String platform, String target) {
                return Map.of("ready", true, "target", target);
            }

            @Override
            public List<String> targetSystemProperties(
                    Path r, String platform, String target, Map<String, Object> params) {
                return List.of("-DbrowserStack.appUrl=bs://auto-resolved-991");
            }
        };

        // Preview MUST return generatedXml and write ZERO files under target/shaft-dashboard/suites/
        Map<String, Object> previewPlan = builder.buildPlan(repo, Map.of(
                "testScope", "tax:mobileGate",
                "targetPlatform", "android",
                "target", "browserstack",
                "mavenProfile", "extra-profile"), autoAppTargetProvider);
        assertEquals(true, previewPlan.get("suiteValid"));
        assertEquals(DefaultExecutionPlanBuilder.PREVIEW_TRANSIENT_SUITE_PATH, previewPlan.get("transientSuitePath"));
        assertFalse(Files.exists(repo.resolve("target/shaft-dashboard/suites")),
                "Preview must not leave stray files in target/shaft-dashboard/suites/");

        String generatedXml = String.valueOf(previewPlan.get("generatedXml"));
        assertTrue(generatedXml.contains("AndroidFlow"));
        assertFalse(generatedXml.contains("IosFlow"));
        assertTrue(generatedXml.contains("name=\"locale\" value=\"ar\""));
        assertTrue(generatedXml.contains("<exclude name=\"flaky\"/>"));

        @SuppressWarnings("unchecked")
        List<String> cmdArgs = (List<String>) previewPlan.get("cmdArgs");
        assertTrue(cmdArgs.contains("-Pcloud-bs"));
        assertTrue(cmdArgs.contains("-Pextra-profile"));
        assertTrue(cmdArgs.contains("-Dcloud.region=eu-central"));
        assertTrue(cmdArgs.contains("-Dmobile.timeout=60"));
        assertEquals("bs://auto-resolved-991", previewPlan.get("autoResolvedApp"));

        // Explicit cloudAppUrl suppresses autoResolvedApp
        Map<String, Object> explicitAppPlan = builder.buildPlan(repo, Map.of(
                "testScope", "tax:mobileGate",
                "targetPlatform", "android",
                "target", "browserstack",
                "cloudAppUrl", "bs://manual-override"), autoAppTargetProvider);
        assertNull(explicitAppPlan.get("autoResolvedApp"));

        // _materializeTransientSuite=true writes a real transient XML file on disk
        Map<String, Object> materialized = builder.buildPlan(repo, Map.of(
                "testScope", "tax:mobileGate",
                "targetPlatform", "android",
                "target", "browserstack",
                "_materializeTransientSuite", true), autoAppTargetProvider);
        String realPath = String.valueOf(materialized.get("transientSuitePath"));
        assertTrue(realPath.startsWith("target/shaft-dashboard/suites/suite-"));
        assertTrue(Files.isRegularFile(repo.resolve(realPath)));
    }

    @Test
    void resolvesAllTaxonomySourcesTargetOverridesWarningsAndTransientSuiteErrors(@TempDir Path temp)
            throws Exception {
        Path repo = Files.createDirectories(temp.resolve("tax-plan-repo"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path suitesDir = Files.createDirectories(repo.resolve("src/test/resources/suites"));
        Files.writeString(suitesDir.resolve("mobile.xml"),
                "<suite name=\"Mob\"><test name=\"T\"><classes/></test></suite>", StandardCharsets.UTF_8);
        Files.writeString(suitesDir.resolve("broken.xml"),
                "<suite name=\"Broken\"><test></suite>", StandardCharsets.UTF_8);
        Path featuresDir = Files.createDirectories(repo.resolve("src/test/resources/features"));
        Files.writeString(featuresDir.resolve("checkout.feature"),
                "Feature: Checkout\n  Scenario: Ok\n", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                taxonomy:
                  - id: mobileFile
                    label: Mobile File
                    source: suite-file
                    path: src/test/resources/suites/mobile.xml
                  - id: smokeSuites
                    label: Smoke XMLs
                    source: suite-dir
                    path: src/test/resources/suites
                  - id: checkoutFeat
                    label: Checkout Specs
                    source: feature-dir
                    path: src/test/resources/features
                  - id: e2eTags
                    label: E2E Tags
                    source: tag-prefix
                    path: e2e
                parameters:
                  - key: sysProp
                    label: Sys Prop
                    type: text
                    injectAs: systemProperty
                    propertyName: custom.sys
                  - key: suiteEnv
                    label: Suite Env
                    type: text
                    injectAs: suiteParameter
                    propertyName: env
                  - key: extraGroup
                    label: Extra Group
                    type: text
                    injectAs: includeGroups
                    propertyName: extraGroup
                targets:
                  android:
                    mavenProfile: p-android
                    systemProperties:
                      empty.prop: ""
                      allure.automaticallyOpen: "false"
                  browserstack:
                    mavenProfile: p-android
                    systemProperties:
                      cloud.tag: smoke
                  android-browserstack:
                    systemProperties:
                      combined.flag: "yes"
                """, StandardCharsets.UTF_8);

        DefaultExecutionPlanBuilder builder = new DefaultExecutionPlanBuilder(
                new ResultInspector(repo), Map.of("WAYLAND_DISPLAY", "wayland-0"), "linux");
        TargetProvider emptyAppProvider = new TargetProvider() {
            @Override
            public Map<String, Object> resolveTarget(Path r, String platform, String target) {
                return Map.of("ready", true, "target", target);
            }

            @Override
            public List<String> targetSystemProperties(
                    Path r, String platform, String target, Map<String, Object> params) {
                return List.of("-DbrowserStack.appUrl=", "-Dextra.prop=1");
            }
        };

        // Taxonomy resolution: missing, suite-dir (valid, mismatched, empty), feature-dir (valid, @tag, mismatched, empty), tag-prefix
        Map<String, Object> missingTax = builder.buildPlan(repo, Map.of("testScope", "tax:missing"), emptyAppProvider);
        assertEquals(false, missingTax.get("suiteValid"));
        assertTrue(String.valueOf(missingTax.get("warnings")).contains("Unknown custom taxonomy scope"));

        assertEquals(true, builder.buildPlan(repo, Map.of(
                "testScope", "tax:smokeSuites",
                "scopeId", "src/test/resources/suites/mobile.xml"), emptyAppProvider).get("suiteValid"));
        Map<String, Object> badSuiteDir = builder.buildPlan(repo, Map.of(
                "testScope", "tax:smokeSuites",
                "scopeId", "src/test/resources/other/x.xml"), emptyAppProvider);
        assertEquals(false, badSuiteDir.get("suiteValid"));
        assertTrue(String.valueOf(badSuiteDir.get("warnings")).contains("outside taxonomy path"));
        assertEquals(false, builder.buildPlan(repo, Map.of(
                "testScope", "tax:smokeSuites", "scopeId", ""), emptyAppProvider).get("suiteValid"));

        assertEquals(true, builder.buildPlan(repo, Map.of(
                "testScope", "tax:checkoutFeat",
                "scopeId", "src/test/resources/features/checkout.feature"), emptyAppProvider).get("suiteValid"));
        assertEquals(true, builder.buildPlan(repo, Map.of(
                "testScope", "tax:checkoutFeat", "scopeId", "@e2e"), emptyAppProvider).get("suiteValid"));
        Map<String, Object> badFeatDir = builder.buildPlan(repo, Map.of(
                "testScope", "tax:checkoutFeat", "scopeId", "other/x.feature"), emptyAppProvider);
        assertEquals(false, badFeatDir.get("suiteValid"));
        assertTrue(String.valueOf(badFeatDir.get("warnings")).contains("outside taxonomy path"));
        assertEquals(false, builder.buildPlan(repo, Map.of(
                "testScope", "tax:checkoutFeat", "scopeId", ""), emptyAppProvider).get("suiteValid"));

        Map<String, Object> tagTax = builder.buildPlan(repo, Map.of(
                "testScope", "tax:e2eTags", "scopeId", "e2e-login"), emptyAppProvider);
        assertEquals(true, tagTax.get("suiteValid"));
        assertTrue(String.valueOf(tagTax.get("commandPreview")).contains("-Dgroups=e2e-login"));

        // Target overrides: duplicate profile/flag avoidance, combined key, invalid mavenProfile & unsafe systemProperty warnings
        Map<String, Object> overridePlan = builder.buildPlan(repo, Map.of(
                "testScope", "all",
                "targetPlatform", "android",
                "target", "browserstack",
                "mavenProfile", "bad;profile",
                "parameters", Map.of("sysProp", "bad;val")), emptyAppProvider);
        @SuppressWarnings("unchecked")
        List<String> cmdArgs = (List<String>) overridePlan.get("cmdArgs");
        assertEquals(1L, cmdArgs.stream().filter("-Pp-android"::equals).count());
        assertEquals(1L, cmdArgs.stream().filter("-Dallure.automaticallyOpen=false"::equals).count());
        assertTrue(cmdArgs.contains("-Dcombined.flag=yes"));
        assertTrue(cmdArgs.contains("-Dcloud.tag=smoke"));
        assertNull(overridePlan.get("autoResolvedApp"));
        String warnText = String.valueOf(overridePlan.get("warnings"));
        assertTrue(warnText.contains("Ignored invalid mavenProfile"));
        assertTrue(warnText.contains("Ignored unsafe target systemProperty"));

        // resolveDefaultHeadless edge cases (null value in map, scheduled, CI=1, Wayland display)
        Map<String, Object> nullHeadless = new LinkedHashMap<>();
        nullHeadless.put("headless", null);
        assertFalse(DefaultExecutionPlanBuilder.resolveDefaultHeadless(
                nullHeadless, "immediate", Map.of("WAYLAND_DISPLAY", "wayland-0"), "linux"));
        assertTrue(DefaultExecutionPlanBuilder.resolveDefaultHeadless(Map.of(), "scheduled", Map.of(), "macos"));
        assertTrue(DefaultExecutionPlanBuilder.resolveDefaultHeadless(Map.of(), "immediate", Map.of("CI", "1"), "macos"));

        // maybeBuildTransientSuite: malformed source warning, unsafe path, custom class+method+excludeGroups materialized
        Map<String, Object> brokenSuitePlan = builder.buildPlan(repo, Map.of(
                "testScope", "suite",
                "scopeId", "src/test/resources/suites/broken.xml",
                "groups", List.of("smoke"),
                "parameters", Map.of("suiteEnv", "qa", "extraGroup", "fast")), emptyAppProvider);
        assertNull(brokenSuitePlan.get("transientSuitePath"));
        assertTrue(String.valueOf(brokenSuitePlan.get("warnings")).contains("Could not stage transient suite XML"));

        Map<String, Object> escapeSuitePlan = builder.buildPlan(repo, Map.of(
                "testScope", "suite",
                "scopeId", "../escape.xml",
                "groups", List.of("smoke")), emptyAppProvider);
        assertNull(escapeSuitePlan.get("transientSuitePath"));

        Map<String, Object> customTransient = builder.buildPlan(repo, Map.of(
                "testScope", "class",
                "customClass", "com.example.DemoTest",
                "customMethod", "runsFast",
                "generateTransientSuite", true,
                "excludeGroups", List.of("wip"),
                "_materializeTransientSuite", true), emptyAppProvider);
        String customRel = String.valueOf(customTransient.get("transientSuitePath"));
        assertTrue(customRel.startsWith("target/shaft-dashboard/suites/suite-"));
        String customXml = Files.readString(repo.resolve(customRel), StandardCharsets.UTF_8);
        assertTrue(customXml.contains("com.example.DemoTest"));
        assertTrue(customXml.contains("<include name=\"runsFast\"/>"));
        assertTrue(customXml.contains("<exclude name=\"wip\"/>"));

        // Gradle skips transient suite staging and Maven -P profile flags
        Path gradleRepo = Files.createDirectories(temp.resolve("gradle-target-repo"));
        Files.writeString(gradleRepo.resolve("build.gradle"), "plugins { id 'java' }", StandardCharsets.UTF_8);
        Files.writeString(gradleRepo.resolve("shaft-dashboard.yaml"), """
                version: 1
                targets:
                  web:
                    mavenProfile: grad-prof
                    systemProperties:
                      grad.prop: ok
                """, StandardCharsets.UTF_8);
        Map<String, Object> gradlePlan = builder.buildPlan(gradleRepo, Map.of(
                "testScope", "all",
                "targetPlatform", "web",
                "generateTransientSuite", true), emptyAppProvider);
        assertNull(gradlePlan.get("transientSuitePath"));
        assertFalse(String.valueOf(gradlePlan.get("commandPreview")).contains("-Pgrad-prof"));
        assertTrue(String.valueOf(gradlePlan.get("commandPreview")).contains("-Dgrad.prop=ok"));
    }

    @Test
    void coversLocalMobileLifecyclePostRunRestoreCaffeinateAndPreflightHooks(@TempDir Path temp) throws Exception {
        // TestRunner.maybeWrapWithCaffeinate all branches
        Path fakeCaffeinate = temp.resolve("fake-caffeinate");
        Files.writeString(fakeCaffeinate, "#!/bin/sh\n", StandardCharsets.UTF_8);
        fakeCaffeinate.toFile().setExecutable(true);
        List<String> baseCmd = List.of("mvn", "test");
        assertEquals(baseCmd, TestRunner.maybeWrapWithCaffeinate(baseCmd, "linux", fakeCaffeinate));
        assertEquals(List.of(), TestRunner.maybeWrapWithCaffeinate(List.of(), "macos", fakeCaffeinate));
        assertEquals(baseCmd, TestRunner.maybeWrapWithCaffeinate(baseCmd, "macos", temp.resolve("missing-bin")));
        List<String> wrapped = TestRunner.maybeWrapWithCaffeinate(baseCmd, "macos", fakeCaffeinate);
        assertEquals(List.of(fakeCaffeinate.toString(), "-i", "--", "mvn", "test"), wrapped);

        TargetProvider readyTargets = new TargetProvider() {
            @Override
            public Map<String, Object> resolveTarget(Path r, String platform, String target) {
                return Map.of("ready", true, "target", target);
            }

            @Override
            public List<String> targetSystemProperties(
                    Path r, String platform, String target, Map<String, Object> params) {
                return List.of();
            }
        };

        // Passing repo: postRunRestorePaths + iosSimAppPaths + warn-level expired JWT hook + null startRun
        Path passRepo = Files.createDirectories(temp.resolve("mobile-pass-repo"));
        createFakeMavenWrapper(passRepo, true);
        Files.writeString(passRepo.resolve("tracked.txt"), "data\n", StandardCharsets.UTF_8);
        Files.createDirectories(passRepo.resolve("apps/Demo.app"));
        Files.writeString(passRepo.resolve("shaft-dashboard.yaml"), """
                version: 1
                mobile:
                  iosSimAppPaths:
                    - apps/Demo.app
                runner:
                  postRunRestorePaths:
                    - tracked.txt
                """, StandardCharsets.UTF_8);
        String expJwt = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"HS256\"}".getBytes(StandardCharsets.UTF_8))
                + "." + java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"exp\":1000}".getBytes(StandardCharsets.UTF_8)) + ".sig";
        Files.writeString(passRepo.resolve("auth-session.json"),
                "{\"token\":\"" + expJwt + "\"}", StandardCharsets.UTF_8);

        DashboardProcessStreamer passStreamer = new DashboardProcessStreamer(passRepo);
        ResultInspector passInspector = new ResultInspector(passRepo);
        SecretsStore passSecrets = new SecretsStore(passRepo);
        TestRunner passRunner = new TestRunner(
                passRepo, passStreamer, passInspector, readyTargets,
                new DefaultExecutionPlanBuilder(passInspector), new PreflightHookRunner(passRepo, passSecrets),
                "linux", "http://127.0.0.1:1", new CloudSessionLifecycle(null));

        // startRun(null) + warn-level preflight log
        CountDownLatch nullDone = latchForTaskEnd(passStreamer);
        Map<String, Object> nullStarted = passRunner.startRun(null);
        assertTrue(nullDone.await(15, TimeUnit.SECONDS));
        DashboardProcessStreamer.TaskInfo nullTask = passStreamer.getTask(String.valueOf(nullStarted.get("taskId")));
        assertEquals("succeeded", nullTask.status);
        assertTrue(nullTask.snapshotLines().stream().anyMatch(l -> l.contains("[preflight:")));

        // Passing local android, local ios (with simDevice/simOs/app), and remote browserstack android
        for (Map<String, Object> runParams : List.of(
                Map.<String, Object>of("targetPlatform", "android", "target", "local", "autoAllure", false),
                Map.<String, Object>of("targetPlatform", "ios", "target", "local",
                        "simDevice", "iPhone 16", "simOs", "18.2", "autoAllure", false),
                Map.<String, Object>of("targetPlatform", "android", "target", "browserstack", "autoAllure", false))) {
            CountDownLatch done = latchForTaskEnd(passStreamer);
            Map<String, Object> res = passRunner.startRun(runParams);
            assertTrue(done.await(15, TimeUnit.SECONDS));
            assertEquals("succeeded", passStreamer.getTask(String.valueOf(res.get("taskId"))).status);
        }

        // Failing repo: local android failure, local ios failure (no simDevice/simOs/app), and local android batch with .feature
        Path failRepo = Files.createDirectories(temp.resolve("mobile-fail-repo"));
        createFakeMavenWrapper(failRepo, false);
        Path featuresDir = Files.createDirectories(failRepo.resolve("src/test/resources/features"));
        Files.writeString(featuresDir.resolve("smoke.feature"), "Feature: Smoke\n  Scenario: F\n", StandardCharsets.UTF_8);

        DashboardProcessStreamer failStreamer = new DashboardProcessStreamer(failRepo);
        ResultInspector failInspector = new ResultInspector(failRepo);
        TestRunner failRunner = new TestRunner(
                failRepo, failStreamer, failInspector, readyTargets,
                new DefaultExecutionPlanBuilder(failInspector),
                new PreflightHookRunner(failRepo, new SecretsStore(failRepo)),
                "linux", "http://127.0.0.1:1", new CloudSessionLifecycle(null));

        for (String plat : List.of("android", "ios")) {
            CountDownLatch failDone = latchForTaskEnd(failStreamer);
            Map<String, Object> failStarted = failRunner.startRun(Map.of(
                    "targetPlatform", plat, "target", "local", "autoAllure", false));
            assertTrue(failDone.await(15, TimeUnit.SECONDS));
            assertEquals("failed", failStreamer.getTask(String.valueOf(failStarted.get("taskId"))).status);
        }

        CountDownLatch batchFailDone = latchForTaskEnd(failStreamer);
        Map<String, Object> batchStarted = failRunner.startBatchRun(Map.of(
                "batchItems", List.of("src/test/resources/features/smoke.feature", "com.example.A"),
                "targetPlatform", "android",
                "target", "local",
                "stopOnFailure", false,
                "autoAllure", false));
        assertTrue(batchFailDone.await(15, TimeUnit.SECONDS));
        DashboardProcessStreamer.TaskInfo batchTask = failStreamer.getTask(String.valueOf(batchStarted.get("taskId")));
        assertEquals("failed", batchTask.status);
        assertEquals(2, batchTask.batchFailed.get());

        // Error-severity preflight hook blocks startRun
        Path blockRepo = Files.createDirectories(temp.resolve("blocker-repo"));
        createFakeMavenWrapper(blockRepo, true);
        Files.writeString(blockRepo.resolve("shaft-dashboard.yaml"), """
                version: 1
                hooks:
                  preflight:
                    - id: fail-cmd
                      type: command
                      command:
                        - nonexistent-preflight-binary-xyz
                      severity: error
                """, StandardCharsets.UTF_8);
        TestRunner blockRunner = new TestRunner(blockRepo, new DashboardProcessStreamer(blockRepo));
        IllegalArgumentException blocked = assertThrows(IllegalArgumentException.class,
                () -> blockRunner.startRun(Map.of("testScope", "all")));
        assertTrue(blocked.getMessage().contains("Preflight hook failed"));
    }

    @Test
    void stopsLocalMobileSingleAndBatchRunsWhileWaitingOnActiveAutoPrepare(@TempDir Path temp) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("autoprep-stop-repo"));
        createFakeMavenWrapper(repo, true);
        DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo);
        ResultInspector inspector = new ResultInspector(repo);
        TargetProvider readyTargets = new TargetProvider() {
            @Override
            public Map<String, Object> resolveTarget(Path r, String platform, String target) {
                return Map.of("ready", true, "target", target);
            }

            @Override
            public List<String> targetSystemProperties(
                    Path r, String platform, String target, Map<String, Object> params) {
                return List.of();
            }
        };
        TestRunner runner = new TestRunner(
                repo, streamer, inspector, readyTargets,
                new DefaultExecutionPlanBuilder(inspector),
                new PreflightHookRunner(repo, new SecretsStore(repo)),
                com.shaft.dashboard.internal.HostEnvSupport.detectOsFamily(),
                "http://127.0.0.1:1",
                new CloudSessionLifecycle(null));

        CountDownLatch setupStarted = new CountDownLatch(1);
        CountDownLatch releaseSetup = new CountDownLatch(1);
        streamer.startJavaTaskWithInfo("Auto-Prepare Local Mobile", "setup", (ti, log) -> {
            setupStarted.countDown();
            releaseSetup.await(10, TimeUnit.SECONDS);
            return 0;
        }, null);
        try {
            assertTrue(setupStarted.await(5, TimeUnit.SECONDS));

            // Stop single local-android run while waiting on Auto-Prepare
            AtomicReference<String> singleTaskId = new AtomicReference<>();
            CountDownLatch singleDone = latchForTaskEnd(streamer);
            java.util.function.Consumer<DashboardProcessStreamer.LogEntry> stopOnWait = entry -> {
                if (entry.line().contains("Waiting for active Auto-Prepare") && entry.taskId() != null) {
                    singleTaskId.set(entry.taskId());
                    streamer.stopTask(entry.taskId());
                }
            };
            streamer.addListener(stopOnWait);
            try {
                Map<String, Object> started = runner.startRun(Map.of(
                        "targetPlatform", "android", "target", "local", "autoAllure", false));
                assertTrue(singleDone.await(10, TimeUnit.SECONDS));
                assertEquals("stopped", streamer.getTask(String.valueOf(started.get("taskId"))).status);
                assertNotNull(singleTaskId.get());
            } finally {
                streamer.removeListener(stopOnWait);
            }

            // Stop batch local-android run while waiting on Auto-Prepare
            CountDownLatch batchDone = latchForTaskEnd(streamer);
            java.util.function.Consumer<DashboardProcessStreamer.LogEntry> stopBatchOnWait = entry -> {
                if (entry.line().contains("Waiting for active Auto-Prepare") && entry.taskId() != null) {
                    streamer.stopTask(entry.taskId());
                }
            };
            streamer.addListener(stopBatchOnWait);
            try {
                Map<String, Object> batchStarted = runner.startBatchRun(Map.of(
                        "batchItems", List.of("com.example.A"),
                        "targetPlatform", "android",
                        "target", "local",
                        "autoAllure", false));
                assertTrue(batchDone.await(10, TimeUnit.SECONDS));
                assertEquals("stopped", streamer.getTask(String.valueOf(batchStarted.get("taskId"))).status);
            } finally {
                streamer.removeListener(stopBatchOnWait);
            }
        } finally {
            releaseSetup.countDown();
        }
    }

    @Test
    void routesLocalMobileOrphanCleanupToInjectedUrlInjectsOriginRunIdAndClearsStaleReports(@TempDir Path temp)
            throws Exception {
        Path repo = Files.createDirectories(temp.resolve("injected-appium-repo"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Path mvnw = repo.resolve("mvnw");
        Files.writeString(mvnw, String.join("\n",
                "#!/bin/sh",
                "echo \"ARGS=$*\"",
                "mkdir -p allure-results",
                "printf '{\"uuid\":\"r1\",\"name\":\"sample\",\"status\":\"passed\"}' > allure-results/r1-result.json",
                "echo 'Tests run: 1, Failures: 0, Errors: 0, Skipped: 0'",
                "exit 0") + "\n", StandardCharsets.UTF_8);
        assertTrue(mvnw.toFile().setExecutable(true));
        Files.writeString(repo.resolve("mvnw.cmd"), String.join("\r\n",
                "@echo off",
                "echo ARGS=%*",
                "if not exist allure-results mkdir allure-results",
                "echo {\"uuid\":\"r1\",\"name\":\"sample\",\"status\":\"passed\"} > allure-results\\r1-result.json",
                "echo Tests run: 1, Failures: 0, Errors: 0, Skipped: 0",
                "exit /b 0") + "\r\n", StandardCharsets.UTF_8);

        Path staleRootReport = Files.createDirectories(repo.resolve("allure-report")).resolve("index.html");
        Path staleTargetReport = Files.createDirectories(repo.resolve("target/allure-report")).resolve("index.html");
        Files.writeString(staleRootReport, "stale-root", StandardCharsets.UTF_8);
        Files.writeString(staleTargetReport, "stale-target", StandardCharsets.UTF_8);

        List<String> appiumRequests = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        com.sun.net.httpserver.HttpServer mockAppium = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        mockAppium.createContext("/appium/sessions", ex -> {
            appiumRequests.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath());
            byte[] body = "{\"value\":[{\"id\":\"sess-orphan-1\"}]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        mockAppium.createContext("/session/", ex -> {
            appiumRequests.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath());
            byte[] body = "{\"value\":null}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        mockAppium.start();
        try {
            String mockUrl = "http://127.0.0.1:" + mockAppium.getAddress().getPort();
            DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo);
            ResultInspector inspector = new ResultInspector(repo);
            TargetProvider readyTargets = new TargetProvider() {
                @Override
                public Map<String, Object> resolveTarget(Path r, String platform, String target) {
                    return Map.of("ready", true, "target", target);
                }

                @Override
                public List<String> targetSystemProperties(
                        Path r, String platform, String target, Map<String, Object> params) {
                    return List.of();
                }
            };
            TestRunner runner = new TestRunner(
                    repo, streamer, inspector, readyTargets,
                    new DefaultExecutionPlanBuilder(inspector),
                    new PreflightHookRunner(repo, new SecretsStore(repo)),
                    "linux",
                    mockUrl,
                    new CloudSessionLifecycle(null));

            CountDownLatch done = latchForTaskEnd(streamer);
            Map<String, Object> started = runner.startRun(Map.of(
                    "targetPlatform", "android",
                    "target", "local",
                    "autoAllure", false));
            assertTrue(done.await(15, TimeUnit.SECONDS));
            String taskId = String.valueOf(started.get("taskId"));
            DashboardProcessStreamer.TaskInfo task = streamer.getTask(taskId);
            assertNotNull(task);
            assertEquals("succeeded", task.status);
            assertTrue(appiumRequests.contains("GET /appium/sessions"));
            assertTrue(appiumRequests.contains("DELETE /session/sess-orphan-1"));
            assertFalse(Files.exists(staleRootReport));
            assertFalse(Files.exists(staleTargetReport));
            String combinedLogs = String.join("\n", task.snapshotLines());
            assertTrue(combinedLogs.contains("-Dshaft.executionOrigin=dashboard"));
            assertTrue(combinedLogs.contains("-Dshaft.executionRunId=" + taskId));
        } finally {
            mockAppium.stop(0);
        }
    }

    @Test
    void coversExecutionOriginRunIdBranchesPublicConstructorsAndCleanRunResultDirs(@TempDir Path temp)
            throws Exception {
        // Both missing + clean taskId -> appends both
        List<String> base = List.of("mvn", "test");
        assertEquals(
                List.of("mvn", "test", "-Dshaft.executionOrigin=dashboard", "-Dshaft.executionRunId=task-42"),
                TestRunner.withExecutionOriginAndRunId(base, "task-42"));

        // Blank, null, and unsafe taskId -> appends only executionOrigin
        assertEquals(
                List.of("mvn", "test", "-Dshaft.executionOrigin=dashboard"),
                TestRunner.withExecutionOriginAndRunId(base, null));
        assertEquals(
                List.of("mvn", "test", "-Dshaft.executionOrigin=dashboard"),
                TestRunner.withExecutionOriginAndRunId(base, "   "));
        assertEquals(
                List.of("mvn", "test", "-Dshaft.executionOrigin=dashboard"),
                TestRunner.withExecutionOriginAndRunId(base, "bad;id"));

        // Already contains origin + runId -> returns exact list without duplicating
        List<String> bothPresent = List.of(
                "mvn", "test", "-Dshaft.executionOrigin=ci", "-Dshaft.executionRunId=existing-1");
        assertEquals(bothPresent, TestRunner.withExecutionOriginAndRunId(bothPresent, "task-99"));

        // Already contains origin only + blank/unsafe taskId -> returns unchanged
        List<String> originOnly = List.of("mvn", "test", "-Dshaft.executionOrigin=ci");
        assertEquals(originOnly, TestRunner.withExecutionOriginAndRunId(originOnly, "  "));
        assertEquals(originOnly, TestRunner.withExecutionOriginAndRunId(originOnly, "bad;id"));

        // Already contains origin only + clean taskId -> appends only runId
        assertEquals(
                List.of("mvn", "test", "-Dshaft.executionOrigin=ci", "-Dshaft.executionRunId=task-7"),
                TestRunner.withExecutionOriginAndRunId(originOnly, "task-7"));

        // Already contains runId only -> appends only origin
        List<String> runIdOnly = List.of("mvn", "test", "-Dshaft.executionRunId=existing-2");
        assertEquals(
                List.of("mvn", "test", "-Dshaft.executionRunId=existing-2", "-Dshaft.executionOrigin=dashboard"),
                TestRunner.withExecutionOriginAndRunId(runIdOnly, "task-8"));

        // Public 6-arg and package-private 7-arg constructors + cleanRunResultDirs missing vs nested
        Path repo = Files.createDirectories(temp.resolve("clean-dirs-repo"));
        DashboardProcessStreamer streamer = new DashboardProcessStreamer(repo);
        ResultInspector inspector = new ResultInspector(repo);
        SecretsStore secrets = new SecretsStore(repo);
        TargetProvider targets = new DefaultTargetProvider(new CloudTargetResolver(secrets), secrets);
        DefaultExecutionPlanBuilder planBuilder = new DefaultExecutionPlanBuilder(inspector);
        PreflightHookRunner hooks = new PreflightHookRunner(repo, secrets);
        TestRunner sixArgRunner = new TestRunner(repo, streamer, inspector, targets, planBuilder, hooks);
        TestRunner sevenArgRunner = new TestRunner(repo, streamer, inspector, targets, planBuilder, hooks, "linux");
        assertNotNull(sixArgRunner.getRunArchiver());
        assertNotNull(sevenArgRunner.getRunArchiver());

        List<String> logs = new java.util.ArrayList<>();
        sixArgRunner.cleanRunResultDirs(logs::add);
        assertTrue(logs.stream().anyMatch(l -> l.contains("allure-report/")));

        Path nestedRoot = Files.createDirectories(repo.resolve("allure-report/nested")).resolve("a.html");
        Path nestedTarget = Files.createDirectories(repo.resolve("target/allure-report/widgets"))
                .resolve("summary.json");
        Path nestedResults = Files.createDirectories(repo.resolve("allure-results/sub")).resolve("r.json");
        Files.writeString(nestedRoot, "root", StandardCharsets.UTF_8);
        Files.writeString(nestedTarget, "{}", StandardCharsets.UTF_8);
        Files.writeString(nestedResults, "{}", StandardCharsets.UTF_8);

        sevenArgRunner.cleanRunResultDirs(logs::add);
        assertFalse(Files.exists(nestedRoot));
        assertFalse(Files.exists(nestedTarget));
        assertFalse(Files.exists(nestedResults));
        assertTrue(Files.isDirectory(repo.resolve("allure-report")));
        assertTrue(Files.isDirectory(repo.resolve("target/allure-report")));
    }

    private static CountDownLatch latchForTaskEnd(DashboardProcessStreamer streamer) {
        CountDownLatch latch = new CountDownLatch(1);
        streamer.addListener(entry -> {
            if ("end".equals(entry.eventType()) && "test-run".equals(entry.taskKind())) {
                latch.countDown();
            }
        });
        return latch;
    }
}
