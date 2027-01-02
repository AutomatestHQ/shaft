package com.shaft.tools.io.internal;

import com.shaft.driver.SHAFT;
import com.shaft.listeners.internal.AutomaticRunLabels;
import com.shaft.properties.internal.Properties;
import io.qameta.allure.model.Label;
import io.qameta.allure.model.TestResult;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.annotation.Nullable;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

@Test(singleThreaded = true)
public class AllureProvenanceUnitTest {
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    @Nullable
    private Path tempRoot;
    @Nullable
    private Path resultsDir;
    @Nullable
    private String originalResultsPath;
    @Nullable
    private String originalOriginProperty;
    @Nullable
    private String originalRunIdProperty;
    @Nullable
    private String originalResultsFolder;
    private boolean originalAccumulateReports;

    @BeforeMethod(alwaysRun = true)
    public void setUp() throws IOException {
        tempRoot = Files.createTempDirectory("shaft-allure-provenance-");
        resultsDir = Files.createDirectories(tempRoot.resolve("allure-results"));
        originalResultsPath = SHAFT.Properties.paths.allureResults();
        originalResultsFolder = AllureManager.allureResultsFolder();
        originalAccumulateReports = SHAFT.Properties.allure.accumulateReports();
        originalOriginProperty = System.getProperty(AllureProvenanceHelper.ORIGIN_PROPERTY);
        originalRunIdProperty = System.getProperty(AllureProvenanceHelper.RUN_ID_PROPERTY);

        System.clearProperty(AllureProvenanceHelper.ORIGIN_PROPERTY);
        System.clearProperty(AllureProvenanceHelper.RUN_ID_PROPERTY);
        SHAFT.Properties.paths.set().allureResults(resultsDir + File.separator);
        SHAFT.Properties.allure.set().accumulateReports(false).automaticRunLabels(true);
        AllureManager.allureResultsFolder(resultsDir + File.separator);
    }

    @AfterMethod(alwaysRun = true)
    public void tearDown() throws IOException {
        restoreSystemProperty(AllureProvenanceHelper.ORIGIN_PROPERTY, originalOriginProperty);
        restoreSystemProperty(AllureProvenanceHelper.RUN_ID_PROPERTY, originalRunIdProperty);
        SHAFT.Properties.paths.set().allureResults(originalResultsPath);
        SHAFT.Properties.allure.set().accumulateReports(originalAccumulateReports).automaticRunLabels(true);
        AllureManager.allureResultsFolder(originalResultsFolder);
        Properties.clearForCurrentThread();
        if (tempRoot != null && Files.exists(tempRoot)) {
            try (Stream<Path> paths = Files.walk(tempRoot)) {
                paths.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
            }
        }
    }

    @Test
    public void executionOriginResolvesExplicitPropertyCiEnvAndCliDefault() {
        Assert.assertEquals(AllureProvenanceHelper.resolveExecutionOrigin("Dashboard", Map.of()), "dashboard");
        Assert.assertEquals(AllureProvenanceHelper.resolveExecutionOrigin("  CLI  ", Map.of("CI", "true")), "cli");
        Assert.assertEquals(AllureProvenanceHelper.resolveExecutionOrigin("ci", Map.of()), "ci");
        Assert.assertEquals(AllureProvenanceHelper.resolveExecutionOrigin("My Custom!Origin", Map.of()), "my-custom-origin");
        Assert.assertEquals(AllureProvenanceHelper.resolveExecutionOrigin(null, Map.of("CI", "true")), "ci");
        Assert.assertEquals(AllureProvenanceHelper.resolveExecutionOrigin("   ", Map.of("CI", "TRUE")), "ci");
        Assert.assertEquals(AllureProvenanceHelper.resolveExecutionOrigin(null, Map.of()), "cli");
    }

    @Test
    public void executionRunIdUsesStableDefaultUuidAndHonorsExplicitOverride() {
        String defaultId1 = AllureProvenanceHelper.resolveExecutionRunId();
        String defaultId2 = AllureProvenanceHelper.resolveExecutionRunId("");
        Assert.assertEquals(UUID.fromString(defaultId1).toString(), defaultId1);
        Assert.assertEquals(defaultId2, defaultId1);

        System.setProperty(AllureProvenanceHelper.RUN_ID_PROPERTY, "  run-abc-123  ");
        Assert.assertEquals(AllureProvenanceHelper.resolveExecutionRunId(), "run-abc-123");
    }

    @Test
    public void resolveGitCommitPrefersEnvThenDiskRefsAndHandlesWorktrees() throws IOException {
        String envSha = "0123456789ABCDEF0123456789abcdef01234567";
        Assert.assertEquals(
                AllureProvenanceHelper.resolveGitCommit(tempRoot, Map.of("GITHUB_SHA", envSha)),
                envSha.toLowerCase(java.util.Locale.ROOT)
        );

        Path detachedRepo = Files.createDirectories(tempRoot.resolve("detached"));
        Path detachedGit = Files.createDirectories(detachedRepo.resolve(".git"));
        String detachedSha = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        Files.writeString(detachedGit.resolve("HEAD"), detachedSha + "\n", StandardCharsets.UTF_8);
        Assert.assertEquals(AllureProvenanceHelper.resolveGitCommit(detachedRepo, Map.of()), detachedSha);

        Path refRepo = Files.createDirectories(tempRoot.resolve("ref-repo"));
        Path refGit = Files.createDirectories(refRepo.resolve(".git/refs/heads"));
        String refSha = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        Files.writeString(refRepo.resolve(".git/HEAD"), "ref: refs/heads/main\n", StandardCharsets.UTF_8);
        Files.writeString(refGit.resolve("main"), refSha + "\n", StandardCharsets.UTF_8);
        Assert.assertEquals(AllureProvenanceHelper.resolveGitCommit(refRepo, Map.of()), refSha);

        Path worktreeRepo = Files.createDirectories(tempRoot.resolve("worktree"));
        Path commonGit = Files.createDirectories(tempRoot.resolve("common-git"));
        Path wtGit = Files.createDirectories(tempRoot.resolve("wt-git"));
        String packedSha = "cccccccccccccccccccccccccccccccccccccccc";
        Files.writeString(worktreeRepo.resolve(".git"), "gitdir: " + wtGit + "\n", StandardCharsets.UTF_8);
        Files.writeString(wtGit.resolve("commondir"), commonGit + "\n", StandardCharsets.UTF_8);
        Files.writeString(wtGit.resolve("HEAD"), "ref: refs/heads/feature/test\n", StandardCharsets.UTF_8);
        Files.writeString(commonGit.resolve("packed-refs"),
                "# pack-refs\n" + packedSha + " refs/heads/feature/test\n", StandardCharsets.UTF_8);
        Assert.assertEquals(AllureProvenanceHelper.resolveGitCommit(worktreeRepo, Map.of()), packedSha);

        Path noGit = Files.createDirectories(tempRoot.resolve("no-git"));
        Assert.assertEquals(AllureProvenanceHelper.resolveGitCommit(noGit, Map.of()), "");
    }

    @Test
    public void environmentXmlAndExecutorJsonIncludeProvenanceWithoutDuplicates() throws IOException {
        Path gitDir = Files.createDirectories(tempRoot.resolve(".git"));
        String expectedSha = "dddddddddddddddddddddddddddddddddddddddd";
        Files.writeString(gitDir.resolve("HEAD"), expectedSha + "\n", StandardCharsets.UTF_8);

        System.setProperty(AllureProvenanceHelper.ORIGIN_PROPERTY, "dashboard");
        System.setProperty(AllureProvenanceHelper.RUN_ID_PROPERTY, "dash-run-42");

        AllureManager.writeEnvironmentVariablesToAllureResultsDirectory();

        String envXml = Files.readString(resultsDir.resolve("environment.xml"), StandardCharsets.UTF_8);
        Assert.assertTrue(envXml.contains("<key>executionOrigin</key>"), envXml);
        Assert.assertTrue(envXml.contains("<value>dashboard</value>"), envXml);
        Assert.assertTrue(envXml.contains("<key>executionRunId</key>"), envXml);
        Assert.assertTrue(envXml.contains("<value>dash-run-42</value>"), envXml);
        Assert.assertTrue(envXml.contains("<key>generatedAtUtc</key>"), envXml);
        if (!envXml.contains("<key>gitCommit</key>")) {
            Assert.fail("Expected gitCommit in environment.xml: " + envXml);
        }
        Assert.assertEquals(countOccurrences(envXml, "<key>executionOrigin</key>"), 1, envXml);
        Assert.assertEquals(countOccurrences(envXml, "<key>executionRunId</key>"), 1, envXml);

        Path executorPath = resultsDir.resolve("executor.json");
        Assert.assertTrue(Files.isRegularFile(executorPath), "executor.json must be written");
        JsonNode executor = JSON_MAPPER.readTree(Files.readString(executorPath, StandardCharsets.UTF_8));
        Assert.assertEquals(executor.path("name").asString(), "SHAFT (dashboard)");
        Assert.assertEquals(executor.path("type").asString(), "dashboard");
        Assert.assertEquals(executor.path("buildName").asString(), "dash-run-42");
        Assert.assertEquals(executor.path("reportName").asString(), "SHAFT Execution Report [dashboard]");
    }

    @Test
    public void executorJsonEscapesSpecialCharactersAndOmitsBlankBuildUrl() throws IOException {
        AllureProvenanceHelper.Provenance provenance = new AllureProvenanceHelper.Provenance(
                "dash\"board",
                "run\\1\n\"quoted\"",
                Instant.now().toString(),
                "1234567",
                ""
        );
        Path executorFile = AllureProvenanceHelper.writeExecutorJson(resultsDir.resolve("nested"), provenance);
        JsonNode node = JSON_MAPPER.readTree(Files.readString(executorFile, StandardCharsets.UTF_8));
        Assert.assertEquals(node.path("type").asString(), "dash\"board");
        Assert.assertEquals(node.path("buildName").asString(), "run\\1\n\"quoted\"");
        Assert.assertTrue(node.path("buildUrl").isMissingNode(), node.toString());

        AllureProvenanceHelper.Provenance withUrl = new AllureProvenanceHelper.Provenance(
                "ci", "run-99", Instant.now().toString(), "abcdef0", "https://example.test/builds/99"
        );
        JsonNode urlNode = JSON_MAPPER.readTree(AllureProvenanceHelper.buildExecutorJson(withUrl));
        Assert.assertEquals(urlNode.path("buildUrl").asString(), "https://example.test/builds/99");
    }

    @Test
    public void automaticRunLabelsAttachesOriginLabelAndTagWithoutDuplication() {
        System.setProperty(AllureProvenanceHelper.ORIGIN_PROPERTY, "dashboard");
        TestResult result = new TestResult();
        AutomaticRunLabels.apply(result);
        AutomaticRunLabels.apply(result);

        List<String> labels = result.getLabels().stream().map(l -> l.getName() + "=" + l.getValue()).toList();
        Assert.assertEquals(labels.stream().filter("origin=dashboard"::equals).count(), 1L, labels.toString());
        Assert.assertEquals(labels.stream().filter("tag=origin:dashboard"::equals).count(), 1L, labels.toString());

        TestResult manual = new TestResult();
        manual.getLabels().add(new Label().setName("origin").setValue("manual"));
        AutomaticRunLabels.apply(manual);
        long originCount = manual.getLabels().stream().filter(l -> "origin".equals(l.getName())).count();
        Assert.assertEquals(originCount, 1L);
        Assert.assertEquals(manual.getLabels().stream()
                .filter(l -> "origin".equals(l.getName()))
                .findFirst().orElseThrow().getValue(), "manual");
    }

    @Test
    public void cleanAllureReportDirectoryRemovesStaleReportsUnlessAccumulating() throws IOException {
        Path reportDir = Files.createDirectories(tempRoot.resolve("allure-report"));
        Path staleFile = reportDir.resolve("AllureReport.html");
        Files.writeString(staleFile, "<html>stale</html>", StandardCharsets.UTF_8);

        SHAFT.Properties.allure.set().accumulateReports(true);
        AllureManager.cleanAllureReportDirectory();
        Assert.assertTrue(Files.exists(staleFile), "accumulated reports must be preserved");

        SHAFT.Properties.allure.set().accumulateReports(false);
        AllureManager.cleanAllureReportDirectory();
        Assert.assertFalse(Files.exists(staleFile), "stale report must be removed when not accumulating");
    }

    @Test
    public void environmentXmlEscapesSpecialXmlCharactersInRunId() throws Exception {
        String rawRunId = "run-<1>&\"'test";
        System.setProperty(AllureProvenanceHelper.ORIGIN_PROPERTY, "dashboard");
        System.setProperty(AllureProvenanceHelper.RUN_ID_PROPERTY, rawRunId);
        AllureManager.writeEnvironmentVariablesToAllureResultsDirectory();

        Path envXmlPath = resultsDir.resolve("environment.xml");
        String xml = Files.readString(envXmlPath, StandardCharsets.UTF_8);
        Assert.assertTrue(xml.contains("run-&lt;1&gt;&amp;"), xml);

        var dbf = DocumentBuilderFactory.newInstance();
        dbf.setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true);
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var doc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        Assert.assertEquals(doc.getDocumentElement().getTagName(), "environment");
        Assert.assertEquals(findEnvironmentValue(doc, "executionRunId"), rawRunId);
    }

    @Nullable
    private static String findEnvironmentValue(org.w3c.dom.Document doc, String targetKey) {
        var params = doc.getElementsByTagName("parameter");
        for (int i = 0; i < params.getLength(); i++) {
            var children = params.item(i).getChildNodes();
            String key = null;
            String value = null;
            for (int j = 0; j < children.getLength(); j++) {
                var child = children.item(j);
                if ("key".equals(child.getNodeName())) {
                    key = child.getTextContent();
                } else if ("value".equals(child.getNodeName())) {
                    value = child.getTextContent();
                }
            }
            if (targetKey.equals(key)) {
                return value;
            }
        }
        return null;
    }

    private static void restoreSystemProperty(String key, @Nullable String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int index = 0;
        while ((index = haystack.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
