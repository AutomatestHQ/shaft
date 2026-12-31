package com.shaft.dashboard.catalog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TransientSuiteXmlBuilderTest {

    @Test
    void rendersTransformedSuiteInMemoryWithoutWritingFiles(@TempDir Path repo) throws Exception {
        Path suitesDir = Files.createDirectories(repo.resolve("src/test/resources/suites"));
        Files.writeString(suitesDir.resolve("multi-test.xml"), """
                <!DOCTYPE suite SYSTEM "https://testng.org/testng-1.0.dtd">
                <suite name="MultiPlatformSuite">
                  <parameter name="env" value="dev"/>
                  <test name="AndroidCheckout">
                    <parameter name="platform" value="android"/>
                    <parameter name="locale" value="en"/>
                    <classes><class name="com.example.AndroidCheckoutTest"/></classes>
                  </test>
                  <test name="IosCheckout">
                    <parameter name="platform" value="ios"/>
                    <classes><class name="com.example.IosCheckoutTest"/></classes>
                  </test>
                </suite>
                """, StandardCharsets.UTF_8);

        String xml = TransientSuiteXmlBuilder.renderTransformedSuite(
                repo,
                "src/test/resources/suites/multi-test.xml",
                Map.of("env", "staging"),
                Map.of("locale", "ar", "retryMode", "strict"),
                Map.of("platform", "ANDROID"),
                List.of("smoke", "checkout"),
                List.of("flaky"));

        // Pure in-memory render must write zero files under target/shaft-dashboard/suites/
        assertFalse(Files.exists(repo.resolve(TransientSuiteXmlBuilder.TRANSIENT_SUITES_REL)));

        // Suite parameter overridden, filtered to Android only, test parameters upserted, groups injected
        assertTrue(xml.contains("name=\"env\" value=\"staging\""));
        assertTrue(xml.contains("name=\"AndroidCheckout\""));
        assertFalse(xml.contains("name=\"IosCheckout\""));
        assertTrue(xml.contains("name=\"locale\" value=\"ar\""));
        assertTrue(xml.contains("name=\"retryMode\" value=\"strict\""));
        assertTrue(xml.contains("<include name=\"smoke\"/>"));
        assertTrue(xml.contains("<include name=\"checkout\"/>"));
        assertTrue(xml.contains("<exclude name=\"flaky\"/>"));
    }

    @Test
    void testFilterBothAndAllKeepAllTestsAndNameSubstringFilterMatches(@TempDir Path repo) throws Exception {
        Path suitesDir = Files.createDirectories(repo.resolve("src/test/resources/suites"));
        Files.writeString(suitesDir.resolve("filter.xml"), """
                <suite name="FilterSuite">
                  <test name="AndroidSmoke">
                    <parameter name="platform" value="android"/>
                    <classes><class name="com.example.ATest"/></classes>
                  </test>
                  <test name="IosRegression">
                    <parameter name="platform" value="ios"/>
                    <classes><class name="com.example.BTest"/></classes>
                  </test>
                </suite>
                """, StandardCharsets.UTF_8);

        String bothXml = TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/filter.xml",
                Map.of(), Map.of(), Map.of("platform", "both"), List.of(), List.of());
        assertTrue(bothXml.contains("AndroidSmoke"));
        assertTrue(bothXml.contains("IosRegression"));

        String allXml = TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/filter.xml",
                Map.of(), Map.of(), Map.of("platform", "ALL"), List.of(), List.of());
        assertTrue(allXml.contains("AndroidSmoke"));
        assertTrue(allXml.contains("IosRegression"));

        String byNameXml = TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/filter.xml",
                Map.of(), Map.of(), Map.of("suiteFilter", "regression"), List.of(), List.of());
        assertFalse(byNameXml.contains("AndroidSmoke"));
        assertTrue(byNameXml.contains("IosRegression"));

        String writtenRel = TransientSuiteXmlBuilder.transformExistingSuite(
                repo, "src/test/resources/suites/filter.xml",
                Map.of("suiteKey", "v1"),
                Map.of("testKey", "v2"),
                Map.of("platform", "ios"),
                List.of("p1"),
                List.of("wip"));
        assertTrue(writtenRel.startsWith("target/shaft-dashboard/suites/suite-"));
        assertTrue(Files.isRegularFile(repo.resolve(writtenRel)));
        String written = Files.readString(repo.resolve(writtenRel), StandardCharsets.UTF_8);
        assertTrue(written.contains("IosRegression"));
        assertFalse(written.contains("AndroidSmoke"));
        assertTrue(written.contains("name=\"testKey\" value=\"v2\""));
        assertTrue(written.contains("<exclude name=\"wip\"/>"));
    }

    @Test
    void enforcesXxeProtectionPathContainmentAndSafeTokenValidation(@TempDir Path repo, @TempDir Path outside)
            throws Exception {
        Path secretFile = outside.resolve("secret.txt");
        Files.writeString(secretFile, "TOP_SECRET_VALUE", StandardCharsets.UTF_8);

        Path suitesDir = Files.createDirectories(repo.resolve("src/test/resources/suites"));
        Files.writeString(suitesDir.resolve("xxe.xml"),
                "<!DOCTYPE suite [ <!ENTITY xxe SYSTEM \"" + secretFile.toUri() + "\"> ]>\n"
                        + "<suite name=\"XxeSuite\"><test name=\"&xxe;\"><classes/></test></suite>\n",
                StandardCharsets.UTF_8);

        try {
            String xxeOut = TransientSuiteXmlBuilder.renderTransformedSuite(
                    repo, "src/test/resources/suites/xxe.xml",
                    Map.of(), Map.of(), Map.of(), List.of(), List.of());
            assertFalse(xxeOut.contains("TOP_SECRET_VALUE"));
        } catch (IllegalArgumentException rejected) {
            assertFalse(String.valueOf(rejected.getMessage()).contains("TOP_SECRET_VALUE"));
        }

        // Traversal rejected
        assertThrows(SecurityException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "../outside.xml", Map.of(), Map.of(), Map.of(), List.of(), List.of()));

        // Symlink rejected
        Path link = suitesDir.resolve("link.xml");
        try {
            Files.createSymbolicLink(link, secretFile);
            assertThrows(SecurityException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                    repo, "src/test/resources/suites/link.xml",
                    Map.of(), Map.of(), Map.of(), List.of(), List.of()));
        } catch (UnsupportedOperationException ignored) {
            // Filesystem without symlink support
        }

        // SAFE_TOKEN validation on group names, parameter names, and filter names
        Files.writeString(suitesDir.resolve("ok.xml"), "<suite name=\"Ok\"><test name=\"T\"/></suite>",
                StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/ok.xml",
                Map.of("bad param!", "1"), Map.of(), Map.of(), List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/ok.xml",
                Map.of(), Map.of("bad;key", "1"), Map.of(), List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/ok.xml",
                Map.of(), Map.of(), Map.of("bad|filter", "android"), List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/ok.xml",
                Map.of(), Map.of(), Map.of(), List.of("bad group"), List.of()));
        assertThrows(IllegalArgumentException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/ok.xml",
                Map.of(), Map.of(), Map.of(), List.of(), List.of("bad;exclude")));

        // Synthetic 7-arg renderXml supports excludeGroups and testParameters
        String synth = TransientSuiteXmlBuilder.renderXml(
                "Synthetic",
                List.of("smoke"),
                List.of("quarantine"),
                List.of("com.example.SmokeTest"),
                List.of(),
                Map.of("env", "qa"),
                Map.of("locale", "en"));
        assertTrue(synth.contains("<include name=\"smoke\"/>"));
        assertTrue(synth.contains("<exclude name=\"quarantine\"/>"));
        assertTrue(synth.contains("<parameter name=\"locale\" value=\"en\"/>"));
    }
}
