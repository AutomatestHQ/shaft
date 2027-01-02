package com.shaft.dashboard.catalog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    @Test
    void handlesNullInputsInvalidRootsMalformedXmlAndSymlinkEscapes(@TempDir Path repo, @TempDir Path outside)
            throws Exception {
        Path suitesDir = Files.createDirectories(repo.resolve("src/test/resources/suites"));
        Files.writeString(suitesDir.resolve("basic.xml"),
                "<suite name=\"Basic\"><test name=\"T1\"><classes/></test></suite>", StandardCharsets.UTF_8);
        Files.writeString(suitesDir.resolve("not-suite.xml"),
                "<project><name>NotASuite</name></project>", StandardCharsets.UTF_8);
        Files.writeString(suitesDir.resolve("malformed.xml"),
                "<suite name=\"Broken\"><test></suite>", StandardCharsets.UTF_8);

        // Null maps & lists are normalized safely
        String unchanged = TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/basic.xml", null, null, null, null, null);
        assertTrue(unchanged.contains("name=\"Basic\""));
        assertTrue(unchanged.contains("name=\"T1\""));

        // Invalid source paths, non-suite root, malformed XML, null group, null param key
        assertThrows(SecurityException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, null, null, null, null, null, null));
        assertThrows(SecurityException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "   ", null, null, null, null, null));
        assertThrows(SecurityException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src\\test.xml", null, null, null, null, null));
        assertThrows(SecurityException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/a\0b.xml", null, null, null, null, null));
        assertThrows(SecurityException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "/etc/hosts", null, null, null, null, null));
        assertThrows(SecurityException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/missing.xml", null, null, null, null, null));
        assertThrows(SecurityException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites", null, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/not-suite.xml", null, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/malformed.xml", null, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/basic.xml", null, null, null, Arrays.asList((String) null), null));

        Map<String, String> nullKeyParam = new LinkedHashMap<>();
        nullKeyParam.put(null, "v");
        assertThrows(IllegalArgumentException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/basic.xml", nullKeyParam, null, null, null, null));

        // Symlinked ancestor directory for source suite AND symlinked target/shaft-dashboard/suites rejected
        Path extSuite = outside.resolve("ext.xml");
        Files.writeString(extSuite, "<suite name=\"Ext\"><test name=\"T\"/></suite>", StandardCharsets.UTF_8);
        try {
            Files.createSymbolicLink(suitesDir.resolve("extdir"), outside);
            assertThrows(SecurityException.class, () -> TransientSuiteXmlBuilder.renderTransformedSuite(
                    repo, "src/test/resources/suites/extdir/ext.xml", null, null, null, null, null));

            Path dashDir = Files.createDirectories(repo.resolve("target/shaft-dashboard"));
            Files.createSymbolicLink(dashDir.resolve("suites"), outside);
            assertThrows(SecurityException.class, () -> TransientSuiteXmlBuilder.writeRenderedSuite(
                    repo, "<suite name=\"X\"/>"));
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // Filesystem without symlink support
        }
    }

    @Test
    void upsertsExistingGroupsBlankFiltersNullValuesAndRenderXmlOverload(@TempDir Path repo) throws Exception {
        Path suitesDir = Files.createDirectories(repo.resolve("src/test/resources/suites"));
        Files.writeString(suitesDir.resolve("groups-and-filters.xml"), """
                <suite name="ComplexSuite">
                  <test name="WithExistingGroups">
                    <parameter name="other" value="x"/>
                    <parameter name="platform" value="android"/>
                    <groups>
                      <run>
                        <include name="smoke"/>
                        <exclude name="wip"/>
                      </run>
                    </groups>
                    <classes><class name="com.example.ATest"/></classes>
                  </test>
                  <test name="WithEmptyGroups">
                    <parameter name="platform" value="android"/>
                    <groups/>
                  </test>
                  <test name="WithPackages">
                    <parameter name="platform" value="android"/>
                    <packages><package name="com.example"/></packages>
                  </test>
                  <test name="BareTest">
                    <parameter name="platform" value="android"/>
                  </test>
                </suite>
                """, StandardCharsets.UTF_8);

        Map<String, String> testParams = new LinkedHashMap<>();
        testParams.put("other", "overridden");
        testParams.put("nullableParam", null);

        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("ignoredBlank", "   ");
        filters.put("ignoredNull", null);
        filters.put("  ", "both");
        filters.put("platform", "android");

        String transformed = TransientSuiteXmlBuilder.renderTransformedSuite(
                repo,
                "src/test/resources/suites/groups-and-filters.xml",
                Map.of(),
                testParams,
                filters,
                List.of("smoke", "addedInc"),
                List.of("wip", "addedEx"));

        assertTrue(transformed.contains("name=\"other\" value=\"overridden\""));
        assertTrue(transformed.contains("name=\"nullableParam\" value=\"\""));
        assertTrue(transformed.contains("<include name=\"addedInc\"/>"));
        assertTrue(transformed.contains("<exclude name=\"addedEx\"/>"));
        // Existing smoke include is not duplicated on WithExistingGroups
        assertEquals(4, transformed.split("<include name=\"smoke\"/>", -1).length - 1);

        // Null filter key matches by <test name> substring
        Map<String, String> nullKeyFilter = new LinkedHashMap<>();
        nullKeyFilter.put(null, "BareTest");
        String onlyBare = TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/groups-and-filters.xml",
                Map.of(), Map.of(), nullKeyFilter, List.of(), List.of());
        assertTrue(onlyBare.contains("BareTest"));
        assertFalse(onlyBare.contains("WithPackages"));

        // 7-arg renderXml: blank suite name defaults, exclude-only groups, multi-class with methods, invalid tokens
        String blankSuiteXml = TransientSuiteXmlBuilder.renderXml(
                "   ",
                List.of(),
                List.of("quarantine"),
                List.of("com.example.FirstTest", "com.example.SecondTest"),
                List.of("m1", "m2"),
                Map.of("env", "qa"),
                Map.of("locale", "en"));
        assertTrue(blankSuiteXml.contains("name=\"SHAFT Transient Suite\""));
        assertTrue(blankSuiteXml.contains("<exclude name=\"quarantine\"/>"));
        assertTrue(blankSuiteXml.contains("<include name=\"m1\"/>"));
        assertTrue(blankSuiteXml.contains("<include name=\"m2\"/>"));
        assertTrue(blankSuiteXml.contains("<class name=\"com.example.SecondTest\"/>"));

        assertThrows(IllegalArgumentException.class, () -> TransientSuiteXmlBuilder.renderXml(
                "BadEx", List.of(), List.of("bad group!"), List.of(), List.of(), Map.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> TransientSuiteXmlBuilder.renderXml(
                "BadParam", List.of(), List.of(), List.of(), List.of(), Map.of(), Map.of("bad;key", "v")));
    }

    @Test
    void writeSuitesViaSymlinkedRepoRootReturnsCleanRelativePath(@TempDir Path base) throws Exception {
        Path realRepo = Files.createDirectories(base.resolve("private/repo"));
        Path linkRepo = base.resolve("var-repo-link");
        try {
            Files.createSymbolicLink(linkRepo, realRepo);
        } catch (UnsupportedOperationException | SecurityException ignored) {
            return;
        }
        String relTransient = TransientSuiteXmlBuilder.writeTransientSuite(
                linkRepo, "MacSymlinkSuite", List.of("smoke"), List.of(), Map.of());
        String relRendered = TransientSuiteXmlBuilder.writeRenderedSuite(
                linkRepo, "<suite name=\"Rendered\"/>");
        assertTrue(relTransient.startsWith("target/shaft-dashboard/suites/suite-"), relTransient);
        assertFalse(relTransient.contains(".."), relTransient);
        assertTrue(relRendered.startsWith("target/shaft-dashboard/suites/suite-"), relRendered);
        assertFalse(relRendered.contains(".."), relRendered);
    }

    @Test
    void testFilterMatchesDeclaredChildParameterStrictlyAndAvoidsShortSubstringLeaks(@TempDir Path repo)
            throws Exception {
        Path suitesDir = Files.createDirectories(repo.resolve("src/test/resources/suites"));
        Files.writeString(suitesDir.resolve("bilingual.xml"), """
                <suite name="BilingualSuite">
                  <test name="Billing Settlement">
                    <parameter name="language" value="en"/>
                    <classes><class name="com.example.BillingEnTest"/></classes>
                  </test>
                  <test name="Billing Settlement - Arabic">
                    <parameter name="language" value="ar"/>
                    <classes><class name="com.example.BillingArTest"/></classes>
                  </test>
                  <test name="Sample Scenarios">
                    <parameter name="language" value="en"/>
                    <classes><class name="com.example.SampleEnTest"/></classes>
                  </test>
                  <test name="Sample Scenarios - Arabic">
                    <parameter name="language" value="ar"/>
                    <classes><class name="com.example.SampleArTest"/></classes>
                  </test>
                </suite>
                """, StandardCharsets.UTF_8);

        // Filtering language=en must NOT leak Arabic tests even though "settlement" and "scenarios" contain "en"
        String enXml = TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/bilingual.xml",
                Map.of(), Map.of(), Map.of("language", "en"), List.of(), List.of());
        assertTrue(enXml.contains("BillingEnTest"));
        assertTrue(enXml.contains("SampleEnTest"));
        assertFalse(enXml.contains("BillingArTest"));
        assertFalse(enXml.contains("SampleArTest"));

        // Filtering language=ar must NOT leak English tests even though "scenarios" contains "ar"
        String arXml = TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/bilingual.xml",
                Map.of(), Map.of(), Map.of("language", "ar"), List.of(), List.of());
        assertTrue(arXml.contains("BillingArTest"));
        assertTrue(arXml.contains("SampleArTest"));
        assertFalse(arXml.contains("BillingEnTest"));
        assertFalse(arXml.contains("SampleEnTest"));

        // Without child <parameter name="language">, 2-letter substrings inside words must NOT match,
        // while word-boundary tokens like "Checkout - EN" DO match.
        Files.writeString(suitesDir.resolve("no-param.xml"), """
                <suite name="NoParamSuite">
                  <test name=""><classes><class name="com.example.BlankNameTest"/></classes></test>
                  <test name="Sample Scenarios"><classes><class name="com.example.NoMatchTest"/></classes></test>
                  <test name="Checkout - EN"><classes><class name="com.example.TokenEnTest"/></classes></test>
                </suite>
                """, StandardCharsets.UTF_8);
        String tokenXml = TransientSuiteXmlBuilder.renderTransformedSuite(
                repo, "src/test/resources/suites/no-param.xml",
                Map.of(), Map.of(), Map.of("language", "en"), List.of(), List.of());
        assertTrue(tokenXml.contains("TokenEnTest"));
        assertFalse(tokenXml.contains("NoMatchTest"));
        assertFalse(tokenXml.contains("BlankNameTest"));
    }
}
