package com.shaft.dashboard.config;

import com.shaft.dashboard.internal.DashboardRunValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YamlConfigAndBrandPackTest {

    @Test
    void returnsZeroConfigDefaultsWhenYamlAbsent(@TempDir Path repo) {
        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repo);
        assertFalse(cfg.presentOnDisk());
        assertEquals(BrandPack.DEFAULT_ACCENT_COLOR, cfg.brand().accentColor());
        assertNull(cfg.brand().logoPath());
        assertTrue(cfg.parameters().isEmpty());
        assertTrue(cfg.taxonomy().isEmpty());
    }

    @Test
    void parsesValidYamlWithBrandTaxonomyParametersClassificationAndHooks(@TempDir Path repo) throws Exception {
        Path assets = Files.createDirectories(repo.resolve("assets"));
        Files.writeString(assets.resolve("logo.svg"), "<svg/>", StandardCharsets.UTF_8);
        Files.writeString(assets.resolve("allure.css"), "body{}", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);

        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                project:
                  name: Acme QA
                  buildTool: maven
                  frameworks: [testng, cucumber]
                  platforms: [web, android]
                brand:
                  accentColor: "#1D4ED8"
                  logo: assets/logo.svg
                  allureCss: assets/allure.css
                taxonomy:
                  - id: smoke
                    label: Smoke Suites
                    source: suite-dir
                    path: src/test/resources/suites
                parameters:
                  - key: env
                    label: Environment
                    type: select
                    options: [qa, staging, prod]
                    default: qa
                    injectAs: systemProperty
                    propertyName: targetEnv
                  - key: tag
                    label: Custom Tag
                    type: text
                    default: nightly
                    injectAs: suiteParameter
                    propertyName: suiteTag
                classification:
                  customTagPatterns:
                    - "(JIRA-[0-9]+)"
                hooks:
                  preflight:
                    - id: check-vpn
                      type: http
                      url: http://127.0.0.1:9999/health
                      blockOnFailure: false
                """, StandardCharsets.UTF_8);

        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repo);
        assertTrue(cfg.presentOnDisk());
        assertEquals("Acme QA", cfg.projectName());
        assertEquals("#1D4ED8", cfg.brand().accentColor());
        assertNotNull(cfg.brand().logoPath());
        assertEquals("image/svg+xml", cfg.brand().logoMimeType());
        assertNotNull(cfg.brand().allureCssPath());
        assertEquals(1, cfg.taxonomy().size());
        assertEquals(2, cfg.parameters().size());
        assertEquals(1, cfg.customTagPatterns().size());
        assertEquals(1, cfg.hooks().size());

        Map<String, String> sysProps = cfg.resolveParameterSystemProperties(Map.of("env", "staging"));
        assertEquals("staging", sysProps.get("targetEnv"));
        Map<String, String> suiteParams = cfg.resolveSuiteParameters(Map.of("tag", "smoke"));
        assertEquals("smoke", suiteParams.get("suiteTag"));

        assertThrows(IllegalArgumentException.class,
                () -> cfg.resolveParameterSystemProperties(Map.of("env", "invalid-env")));
        assertThrows(IllegalArgumentException.class,
                () -> cfg.resolveSuiteParameters(Map.of("tag", "bad;rm -rf /")));

        Map<String, Object> publicMap = cfg.toPublicConfigMap();
        assertEquals(true, publicMap.get("configPresent"));
        assertEquals(true, ((Map<?, ?>) publicMap.get("brand")).get("hasLogo"));
    }

    @Test
    void rejectsMalformedColorsPathTraversalSymlinkEscapeAndYamlTags(@TempDir Path repo, @TempDir Path outside)
            throws Exception {
        assertThrows(IllegalArgumentException.class, () -> BrandPack.validateAccentColor("red"));
        assertThrows(IllegalArgumentException.class, () -> new BrandPack("#12345", null, null, null));
        assertThrows(SecurityException.class,
                () -> BrandPack.resolveContainedAsset(repo, "../outside.png", true));
        assertThrows(SecurityException.class,
                () -> BrandPack.resolveContainedAsset(repo, "/etc/passwd", true));

        Path extFile = Files.createDirectories(repo.resolve("assets")).resolve("bad.exe");
        Files.writeString(extFile, "bin", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class,
                () -> BrandPack.resolveContainedAsset(repo, "assets/bad.exe", true));

        Path outsideLogo = outside.resolve("secret.png");
        Files.writeString(outsideLogo, "png", StandardCharsets.UTF_8);
        try {
            Files.createSymbolicLink(repo.resolve("assets/esc.png"), outsideLogo);
            assertThrows(SecurityException.class,
                    () -> BrandPack.resolveContainedAsset(repo, "assets/esc.png", true));
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // Symlink creation restricted on some filesystems.
        }

        // SnakeYAML SafeConstructor blocks arbitrary Java gadget tags
        assertThrows(RuntimeException.class, () -> YamlConfigLoader.parseStrict(repo,
                "!!javax.script.ScriptEngineManager [!!java.net.URLClassLoader [[!!java.net.URL [\"http://127.0.0.1\"]]]]"));

        // Invalid command hook shell/metachar rejected in strict parse
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo, """
                version: 1
                hooks:
                  preflight:
                    - id: bad-cmd
                      type: command
                      argv: ["sh", "-c", "rm -rf /; echo hi"]
                """));

        // loadOrDefault falls back gracefully with warning when YAML on disk is broken
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), "brand:\n  accentColor: not-hex\n", StandardCharsets.UTF_8);
        ShaftDashboardConfig fallback = YamlConfigLoader.loadOrDefault(repo);
        assertEquals(BrandPack.DEFAULT_ACCENT_COLOR, fallback.brand().accentColor());
        assertFalse(fallback.configWarnings().isEmpty());
        assertTrue(DashboardRunValidator.SAFE_CLI_ARG.matcher("qa-env_1").matches());

        // Empty YAML returns defaults; invalid root / taxonomy / parameter / pattern rejected in strict mode
        assertFalse(YamlConfigLoader.parseStrict(repo, "").presentOnDisk());
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo, "- list-root"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo, """
                version: 1
                taxonomy:
                  - id: bad
                    source: unknown-source
                """));
        assertThrows(SecurityException.class, () -> YamlConfigLoader.parseStrict(repo, """
                version: 1
                taxonomy:
                  - id: escape
                    source: suite-dir
                    path: ../outside
                """));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo, """
                version: 1
                parameters:
                  - key: bad
                    type: unknown-type
                """));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo, """
                version: 1
                classification:
                  customTagPatterns:
                    - "[unclosed"
                """));

        // Lenient YAML loading skips malformed entries cleanly while recording warnings
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 2
                project:
                  buildTool: unknown
                  frameworks: auto
                  platforms: auto
                taxonomy:
                  - id: good
                    source: tag-prefix
                  - id: bad
                    source: nope
                parameters:
                  - key: bad
                    type: bogus
                classification:
                  customTagPatterns:
                    - "[broken"
                hooks:
                  preflight:
                    - id: "bad;hook"
                      type: http
                """, StandardCharsets.UTF_8);
        ShaftDashboardConfig lenient = YamlConfigLoader.loadOrDefault(repo);
        assertEquals("auto", lenient.buildTool());
        assertEquals(1, lenient.taxonomy().size());
        assertTrue(lenient.configWarnings().size() >= 4);

        // Broken YAML syntax triggers loadOrDefault catch fallback with warning
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), ":\n  - [unclosed", StandardCharsets.UTF_8);
        ShaftDashboardConfig syntaxFallback = YamlConfigLoader.loadOrDefault(repo);
        assertFalse(syntaxFallback.configWarnings().isEmpty());

        // Strict parse with argv hook, clamped timeout, feature-dir & tag-prefix taxonomy
        ShaftDashboardConfig strictFull = YamlConfigLoader.parseStrict(repo, """
                version: 1
                project:
                  name: "  "
                  frameworks: [testng]
                  platforms: [web]
                  siblingRepos:
                    - ../api-suite
                taxonomy:
                  - id: feat
                    source: feature-dir
                    path: src/test/resources/features
                  - id: tag
                    source: tag-prefix
                    path: "@smoke"
                hooks:
                  preflight:
                    - id: hook-1
                      type: command
                      argv: ["java", "-version"]
                      timeoutSeconds: 999
                      severity: error
                    - id: hook-2
                      type: http-session-refresh
                      url: "https://auth.example.com/session"
                      activeField: sessionState
                      tokenField: access_token
                """);
        assertEquals(2, strictFull.taxonomy().size());
        assertEquals(60, strictFull.hooks().getFirst().timeoutSeconds());
        assertEquals("sessionState", strictFull.hooks().get(1).options().get("activeField"));
        assertEquals(List.of("../api-suite"), strictFull.siblingRepos());
        ShaftDashboardConfig.HookConfig compatHook = new ShaftDashboardConfig.HookConfig(
                "compat", "http", "https://example.com", List.of(), 5, "warn");
        assertTrue(compatHook.options().isEmpty());

        // Empty YAML -> defaults; scalar root & invalid strict entries throw
        assertFalse(YamlConfigLoader.parseStrict(repo, "").presentOnDisk());
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo, "just-a-string"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "brand:\n  accentColor: not-hex\n"));
        assertThrows(SecurityException.class, () -> YamlConfigLoader.parseStrict(repo,
                "brand:\n  logo: ../../etc/passwd\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "taxonomy:\n  - id: bad\n    source: nope\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "parameters:\n  - key: bad\n    type: invalid\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "classification:\n  customTagPatterns:\n    - \"[unclosed\"\n"));
    }

    @Test
    void loadsExtendedThemeJsonYamlAndSystemPropertyOverridesFailClosed(@TempDir Path repo, @TempDir Path outside)
            throws Exception {
        Path assets = Files.createDirectories(repo.resolve("assets"));
        Files.write(assets.resolve("light.png"), new byte[]{(byte) 0x89, 'P', 'N', 'G'});
        Files.writeString(assets.resolve("dark.svg"), "<svg/>", StandardCharsets.UTF_8);
        Files.write(assets.resolve("brand.ico"), new byte[]{0, 0, 1, 0});
        Files.writeString(assets.resolve("override.png"), "override-png", StandardCharsets.UTF_8);

        Path themeJson = repo.resolve("custom-theme.json");
        Files.writeString(themeJson, """
                {
                  "accentColor": "#1D4ED8",
                  "accentHoverColor": "#1E40AF",
                  "accentDarkColor": "#60A5FA",
                  "headerStartColor": "#1E293B",
                  "headerEndColor": "#1D4ED8",
                  "highlightColor": "#93C5FD",
                  "logo": "assets/light.png",
                  "darkLogo": "assets/dark.svg",
                  "favicon": "assets/brand.ico",
                  "title": "Acme Quality Hub",
                  "subtitle": "Platform QA Suite",
                  "direction": "rtl",
                  "defaultTheme": "dark"
                }
                """, StandardCharsets.UTF_8);

        BrandPack loaded = BrandPack.fromJsonFile(repo, themeJson);
        assertEquals("#1D4ED8", loaded.accentColor());
        assertEquals("#1E40AF", loaded.accentHoverColor());
        assertEquals("#60A5FA", loaded.accentDarkColor());
        assertEquals("#1E293B", loaded.headerStartColor());
        assertEquals("#1D4ED8", loaded.headerEndColor());
        assertEquals("#93C5FD", loaded.highlightColor());
        assertEquals("image/png", loaded.logoMimeType());
        assertEquals("image/svg+xml", loaded.darkLogoMimeType());
        assertEquals("image/x-icon", loaded.faviconMimeType());
        assertEquals("Acme Quality Hub", loaded.title());
        assertEquals("Platform QA Suite", loaded.subtitle());
        assertEquals("rtl", loaded.direction());
        assertEquals("dark", loaded.defaultTheme());

        Map<String, Object> pub = loaded.toPublicMap();
        assertEquals(true, pub.get("hasLogo"));
        assertEquals(true, pub.get("hasDarkLogo"));
        assertEquals("/api/brand/logo?mode=dark", pub.get("darkLogoUrl"));
        assertEquals(true, pub.get("hasFavicon"));
        assertEquals("/api/brand/favicon", pub.get("faviconUrl"));
        assertEquals("Acme Quality Hub", pub.get("title"));
        assertEquals("Platform QA Suite", pub.get("subtitle"));
        assertEquals("rtl", pub.get("direction"));
        assertEquals("dark", pub.get("defaultTheme"));
        assertFalse(pub.toString().contains(repo.toString()));

        // System property overrides overlay cleanly and reject invalid hex / traversal fail-closed
        try {
            System.setProperty(BrandPack.PROP_THEME_CONFIG, themeJson.toString());
            System.setProperty(BrandPack.PROP_BRAND_TITLE, "Overridden Portal");
            System.setProperty(BrandPack.PROP_BRAND_ACCENT, "#16A34A");
            System.setProperty(BrandPack.PROP_BRAND_LOGO, "assets/override.png");
            ShaftDashboardConfig viaProps = YamlConfigLoader.loadOrDefault(repo);
            assertEquals("Overridden Portal", viaProps.brand().title());
            assertEquals("#16A34A", viaProps.brand().accentColor());
            assertEquals(assets.resolve("override.png").toRealPath(), viaProps.brand().logoPath());
            assertEquals("rtl", viaProps.brand().direction());

            System.setProperty(BrandPack.PROP_BRAND_ACCENT, "not-a-hex");
            assertThrows(IllegalArgumentException.class,
                    () -> BrandPack.applySystemPropertyOverrides(repo, BrandPack.defaults()));
        } finally {
            System.clearProperty(BrandPack.PROP_THEME_CONFIG);
            System.clearProperty(BrandPack.PROP_BRAND_TITLE);
            System.clearProperty(BrandPack.PROP_BRAND_ACCENT);
            System.clearProperty(BrandPack.PROP_BRAND_LOGO);
        }

        // Fail-closed validation: bad hex, bad direction, bad theme, path traversal, symlink escape
        Path badHexJson = repo.resolve("bad-hex.json");
        Files.writeString(badHexJson, "{\"accentDarkColor\":\"xyz\"}", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> BrandPack.fromJsonFile(repo, badHexJson));

        Path badDirJson = repo.resolve("bad-dir.json");
        Files.writeString(badDirJson, "{\"direction\":\"upwards\"}", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> BrandPack.fromJsonFile(repo, badDirJson));

        Path badThemeJson = repo.resolve("bad-theme.json");
        Files.writeString(badThemeJson, "{\"defaultTheme\":\"neon\"}", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> BrandPack.fromJsonFile(repo, badThemeJson));

        assertThrows(SecurityException.class,
                () -> BrandPack.fromJsonFile(repo, Path.of("../outside.json")));

        Path outsideTheme = outside.resolve("ext-theme.json");
        Files.writeString(outsideTheme, "{\"accentColor\":\"#1D4ED8\"}", StandardCharsets.UTF_8);
        try {
            Path link = repo.resolve("linked-theme.json");
            Files.createSymbolicLink(link, outsideTheme);
            assertThrows(SecurityException.class, () -> BrandPack.fromJsonFile(repo, link));
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // Symlink creation restricted on some filesystems.
        }
    }

    @Test
    void coversBrandPackNestedJsonLenientWarningsAndMimeDetection(@TempDir Path repo) throws Exception {
        Path assets = Files.createDirectories(repo.resolve("assets"));
        Files.writeString(assets.resolve("photo.jpg"), "jpg", StandardCharsets.UTF_8);
        Files.writeString(assets.resolve("photo2.jpeg"), "jpeg", StandardCharsets.UTF_8);
        Files.writeString(assets.resolve("banner.webp"), "webp", StandardCharsets.UTF_8);
        Files.writeString(assets.resolve("icon.ico"), "ico", StandardCharsets.UTF_8);

        assertEquals("image/jpeg", BrandPack.detectLogoMimeType(assets.resolve("photo.jpg")));
        assertEquals("image/jpeg", BrandPack.detectLogoMimeType(assets.resolve("photo2.jpeg")));
        assertEquals("image/webp", BrandPack.detectLogoMimeType(assets.resolve("banner.webp")));
        assertEquals("image/x-icon", BrandPack.detectLogoMimeType(assets.resolve("icon.ico")));
        assertEquals(assets.resolve("icon.ico").toRealPath(), BrandPack.resolveContainedFavicon(repo, "assets/icon.ico"));

        // Nested "brand" wrapper in theme JSON
        Path nestedJson = repo.resolve("nested-theme.json");
        Files.writeString(nestedJson, "{\"brand\":{\"accentColor\":\"#15803D\",\"logo\":\"assets/photo.jpg\",\"title\":\"Nested\"}}", StandardCharsets.UTF_8);
        BrandPack nested = BrandPack.fromJsonFile(repo, nestedJson);
        assertEquals("Nested", nested.title());
        assertEquals("image/jpeg", nested.logoMimeType());

        // Missing file, directory path, blank path, oversized >256KB JSON
        assertThrows(java.nio.file.NoSuchFileException.class, () -> BrandPack.fromJsonFile(repo, repo.resolve("missing.json")));
        assertThrows(IllegalArgumentException.class, () -> BrandPack.fromJsonFile(repo, assets));
        assertThrows(SecurityException.class, () -> BrandPack.fromJsonFile(repo, Path.of("   ")));
        Path hugeJson = repo.resolve("huge.json");
        Files.writeString(hugeJson, "{\"title\":\"" + "a".repeat(270_000) + "\"}", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> BrandPack.fromJsonFile(repo, hugeJson));

        // Lenient YAML loading records warnings for bad optional brand fields & bad themeConfig
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                brand:
                  accentHoverColor: bad-hex
                  logo: ../../escape.png
                  direction: sideways
                  defaultTheme: rainbow
                  title: "%s"
                  subtitle: "bad\\u0007bell"
                """.formatted("T".repeat(140)), StandardCharsets.UTF_8);
        ShaftDashboardConfig lenient = YamlConfigLoader.loadOrDefault(repo, repo.resolve("missing-theme.json"));
        assertTrue(lenient.configWarnings().size() >= 6);

        // Invalid PROP_THEME_CONFIG triggers strict failure vs lenient warning
        try {
            System.setProperty(BrandPack.PROP_THEME_CONFIG, repo.resolve("missing-prop.json").toString());
            assertThrows(java.nio.file.NoSuchFileException.class,
                    () -> BrandPack.applySystemPropertyOverrides(repo, BrandPack.defaults()));
            ShaftDashboardConfig propLenient = YamlConfigLoader.loadOrDefault(repo);
            assertTrue(propLenient.configWarnings().stream().anyMatch(w -> w.contains(BrandPack.PROP_THEME_CONFIG)));
        } finally {
            System.clearProperty(BrandPack.PROP_THEME_CONFIG);
        }
    }

    @Test
    void parsesDeclarativeParityBlocksExtendedBrandFieldsAndRejectsUnsafeInputs(@TempDir Path repo) throws Exception {
        Path assets = Files.createDirectories(repo.resolve("assets"));
        Files.writeString(assets.resolve("logo.svg"), "<svg/>", StandardCharsets.UTF_8);

        ShaftDashboardConfig cfg = YamlConfigLoader.parseStrict(repo, declarativeParityYaml());

        // BrandPack 6 new fields + 17-arg backward-compat constructor
        assertEquals("#0B192C", cfg.brand().darkHeaderStartColor());
        assertEquals("#1E3A5F", cfg.brand().darkHeaderEndColor());
        assertEquals("QUALITY OPERATIONS", cfg.brand().heroEyebrow());
        assertEquals("Unified Execution Hub", cfg.brand().heroTitle());
        assertEquals("Declarative multi-platform test orchestration", cfg.brand().heroSubtitle());
        assertEquals("custom-logo\\.(?:png|svg)", cfg.brand().allureLogoFilePattern());
        BrandPack compat17 = new BrandPack(
                "#005596", null, null, null, null, null, null, null, null,
                null, null, null, null, "Title", "Sub", "ltr", "light");
        assertNull(compat17.darkHeaderStartColor());
        assertNull(compat17.heroTitle());

        // Taxonomy suite-file & new injectAs resolvers
        assertEquals("suite-file", cfg.taxonomy().getFirst().source());
        assertEquals(Map.of("pKey", "gamma"), cfg.resolveTestParameters(Map.of("testParam", "gamma")));
        assertEquals(Map.of("test", "LoginTest"), cfg.resolveTestFilters(Map.of()));
        assertEquals(List.of("smoke", "regression"), cfg.resolveIncludeGroups(Map.of()));
        assertEquals(List.of("flaky", "wip"), cfg.resolveExcludeGroups(Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> cfg.resolveIncludeGroups(Map.of("inc", "good,bad group!")));

        // Mobile, services, presets, overviewDocs, secrets, runner, targets, hook options
        assertEquals("com.acme.mobile", cfg.mobile().androidPackageId());
        assertEquals(List.of("com.acme.prod"), cfg.mobile().forbiddenPackageIds());
        assertEquals(List.of("Acme-Stage", "Acme Dev"), cfg.mobile().iosBuildSchemes());
        assertEquals(":app:assembleDebug", cfg.mobile().androidBuildTask());
        assertEquals(1, cfg.services().size());
        assertEquals(8089, cfg.services().getFirst().tcpPort());
        assertEquals(1, cfg.presets().size());
        assertEquals("beta", cfg.presets().getFirst().parameters().get("testParam"));
        assertEquals(2, cfg.overviewDocs().size());
        assertEquals("issues-digest", cfg.overviewDocs().get(1).type());
        assertEquals(1, cfg.secrets().sessionFiles().size());
        assertEquals("sessionId", cfg.secrets().sessionFiles().getFirst().field());
        assertEquals(1, cfg.secrets().keys().size());
        assertEquals("auth", cfg.secrets().keys().getFirst().category());
        assertEquals(List.of("src/test/resources/config/runtime.properties"), cfg.runner().postRunRestorePaths());
        assertEquals("stage-profile", cfg.targets().get("staging").mavenProfile());
        assertEquals("X-Tenant=tenant.id", cfg.hooks().getFirst().options().get("headersFromProperties"));
        assertEquals("session.sessionId", cfg.hooks().getFirst().options().get("extractPath"));

        // withBrand preserves all new blocks
        ShaftDashboardConfig rebranded = cfg.withBrand(BrandPack.defaults(), List.of("w1"));
        assertEquals(1, rebranded.services().size());
        assertEquals(1, rebranded.presets().size());
        assertEquals(2, rebranded.overviewDocs().size());
        assertEquals("com.acme.mobile", rebranded.mobile().androidPackageId());
        assertEquals("stage-profile", rebranded.targets().get("staging").mavenProfile());

        // toPublicConfigMap exposes non-secret metadata (hooks id/type/severity only)
        Map<String, Object> pub = cfg.toPublicConfigMap();
        assertNotNull(pub.get("services"));
        assertNotNull(pub.get("presets"));
        assertNotNull(pub.get("mobile"));
        assertNotNull(pub.get("targets"));
        List<?> pubHooks = (List<?>) pub.get("hooks");
        Map<?, ?> firstHook = (Map<?, ?>) pubHooks.getFirst();
        assertEquals(3, firstHook.size());
        assertEquals("refresh-web", firstHook.get("id"));
        assertFalse(firstHook.containsKey("url"));

        Map<?, ?> pubBrand = (Map<?, ?>) pub.get("brand");
        assertEquals("#0B192C", pubBrand.get("darkHeaderStartColor"));
        assertEquals("Unified Execution Hub", pubBrand.get("heroTitle"));

        // Strict rejections: path traversal, unsafe commands, invalid port, bad doc type
        assertThrows(SecurityException.class, () -> YamlConfigLoader.parseStrict(repo,
                "taxonomy:\n  - id: bad\n    source: suite-file\n    path: ../escape.xml\n"));
        assertThrows(SecurityException.class, () -> YamlConfigLoader.parseStrict(repo,
                "overview:\n  docs:\n    - id: d1\n      path: ../../etc/passwd\n      type: markdown-table\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "overview:\n  docs:\n    - id: d1\n      path: docs/a.md\n      type: raw-html\n"));
        assertThrows(SecurityException.class, () -> YamlConfigLoader.parseStrict(repo,
                "secrets:\n  sessionFiles:\n    - path: /etc/shadow.json\n      field: tok\n"));
        assertThrows(SecurityException.class, () -> YamlConfigLoader.parseStrict(repo,
                "runner:\n  postRunRestorePaths:\n    - ../outside.properties\n"));
        assertThrows(SecurityException.class, () -> YamlConfigLoader.parseStrict(repo,
                "mobile:\n  androidBuildDir: ../../etc\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "services:\n  - id: s1\n    tcpPort: 70000\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "services:\n  - id: s1\n    startCommand: [\"sh\", \"-c\", \"echo hi; rm -rf /\"]\n"));
    }

    private static String declarativeParityYaml() {
        return """
                version: 1
                project:
                  name: Declarative QA
                  buildTool: maven
                  frameworks: [testng]
                  platforms: [web, android, ios]
                brand:
                  accentColor: "#005596"
                  darkHeaderStart: "#0B192C"
                  darkHeaderEnd: "#1E3A5F"
                  heroEyebrow: "QUALITY OPERATIONS"
                  heroTitle: "Unified Execution Hub"
                  heroSubtitle: "Declarative multi-platform test orchestration"
                  allureLogoFilePattern: "custom-logo\\\\.(?:png|svg)"
                  logo: assets/logo.svg
                taxonomy:
                  - id: core-suite
                    label: Core Suite File
                    source: suite-file
                    path: src/test/resources/suites/core.xml
                parameters:
                  - key: testParam
                    label: Test Param
                    type: text
                    default: alpha
                    injectAs: testParameter
                    propertyName: pKey
                  - key: filter
                    label: Filter
                    type: text
                    default: LoginTest
                    injectAs: testFilter
                    propertyName: test
                  - key: inc
                    label: Include Groups
                    type: text
                    default: smoke,regression
                    injectAs: includeGroups
                    propertyName: groups
                  - key: exc
                    label: Exclude Groups
                    type: text
                    default: flaky,wip
                    injectAs: excludeGroups
                    propertyName: excludedGroups
                mobile:
                  androidAppPaths:
                    - apps/app-debug.apk
                    - ../android-app/app/build/outputs/apk/debug/app-debug.apk
                  androidPackageId: com.acme.mobile
                  forbiddenPackageIds: [com.acme.prod]
                  iosSimAppPaths:
                    - apps/Acme.app
                  iosBundleId: com.acme.ios
                  iosDerivedDataPrefix: Acme-
                  iosBuildWorkspace: ../ios-app/Acme.xcworkspace
                  iosBuildSchemes: [Acme-Stage, Acme Dev]
                  androidBuildDir: ../android-app
                  androidBuildTask: ":app:assembleDebug"
                services:
                  - id: mock-api
                    label: Local Mock API
                    tcpPort: 8089
                    startCommand: ["java", "-version"]
                    stopCommand: ["echo", "stopped"]
                presets:
                  - id: fast-smoke
                    label: Fast Smoke
                    scope: group
                    scopeId: smoke
                    groups: [smoke, sanity]
                    runType: immediate
                    parameters:
                      testParam: beta
                overview:
                  docs:
                    - id: matrix
                      title: Coverage Matrix
                      path: docs/coverage.md
                      type: markdown-table
                    - id: issues
                      title: Known Issues
                      path: docs/issues.md
                      type: issues-digest
                secrets:
                  sessionFiles:
                    - path: sessions/web-auth.json
                      label: Web Portal Session
                      field: sessionId
                  keys:
                    - key: API_TOKEN
                      category: auth
                      label: Primary API Token
                runner:
                  postRunRestorePaths:
                    - src/test/resources/config/runtime.properties
                targets:
                  staging:
                    mavenProfile: stage-profile
                    systemProperties:
                      targetEnv: staging
                hooks:
                  preflight:
                    - id: refresh-web
                      type: http-session-refresh
                      urlTemplate: "https://auth.example.com/refresh?t=${token}"
                      headersFromProperties: "X-Tenant=tenant.id"
                      writeTargetField: sessionId
                      extractPath: session.sessionId
                      bodyTemplate: "{}"
                      severity: warn
                """;
    }

    @Test
    void resolvesCanonicalRepoOrSiblingPathsAndValidatesDerivedDataPrefix(@TempDir Path parentDir) throws Exception {
        Path repo = Files.createDirectories(parentDir.resolve("main-repo"));
        Path sibling = Files.createDirectories(parentDir.resolve("sibling-app"));
        Path repoApk = Files.createDirectories(repo.resolve("target/apk")).resolve("app.apk");
        Files.writeString(repoApk, "apk", StandardCharsets.UTF_8);
        Path sibApk = sibling.resolve("sib.apk");
        Files.writeString(sibApk, "apk", StandardCharsets.UTF_8);

        assertTrue(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, "target/apk/app.apk"));
        assertTrue(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, "../sibling-app/sib.apk"));
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, null));
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, "   "));
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, "target\\apk\\app.apk"));
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, "/etc/passwd"));
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, "../../escape.apk"));
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, "../"));
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, ".."));
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, "target/apk/app.apk;rm"));

        assertEquals(repoApk.toRealPath(),
                YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(repo, "target/apk/app.apk"));
        assertEquals(sibApk.toRealPath(),
                YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(repo, "../sibling-app/sib.apk"));
        assertNull(YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(repo, null));
        assertNull(YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(repo, "../../escape.apk"));
        assertNull(YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(repo, "/etc/passwd"));
        assertNull(YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(repo, "target/apk/missing.apk"));

        ShaftDashboardConfig ddCfg = YamlConfigLoader.parseStrict(repo, """
                version: 1
                mobile:
                  iosDerivedDataPrefix: "~/Library/Developer/Xcode/DerivedData/WDA"
                """);
        assertEquals("~/Library/Developer/Xcode/DerivedData/WDA", ddCfg.mobile().iosDerivedDataPrefix());

        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo, """
                version: 1
                mobile:
                  iosDerivedDataPrefix: "../bad;path"
                """));

        // Non-strict load records warnings instead of throwing on invalid mobile/service/target entries
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                mobile:
                  iosDerivedDataPrefix: "../bad;path"
                  androidAppPaths:
                    - "../../escape.apk"
                  androidBuildTask: "bad;task"
                services:
                  - id: "bad id!"
                    tcpPort: 99999
                    startCommand: ["sh", "-c", "rm;bad"]
                targets:
                  "bad target!":
                    mavenProfile: "bad;prof"
                """, StandardCharsets.UTF_8);
        ShaftDashboardConfig lenient = YamlConfigLoader.loadOrDefault(repo);
        assertFalse(lenient.configWarnings().isEmpty());
    }

    @Test
    @SuppressWarnings("NullAway")
    void coversConfigRecordCompactConstructorsResolversAndPublicMapBranches(@TempDir Path repo) {
        // Record compact constructors: null vs non-null branches
        ShaftDashboardConfig.ParameterDef nullParam = new ShaftDashboardConfig.ParameterDef(
                "p", "P", "select", null, "", "systemProperty", "p");
        assertTrue(nullParam.options().isEmpty());
        ShaftDashboardConfig.HookConfig nullHook = new ShaftDashboardConfig.HookConfig(
                "h", "http", null, null, 5, "warn", null);
        assertTrue(nullHook.command().isEmpty());
        assertTrue(nullHook.options().isEmpty());

        ShaftDashboardConfig.MobileConfig nullMobile = new ShaftDashboardConfig.MobileConfig(
                null, null, null, null, null, null, null, null, null, null);
        assertTrue(nullMobile.androidAppPaths().isEmpty());
        assertEquals("", nullMobile.androidPackageId());
        assertTrue(nullMobile.forbiddenPackageIds().isEmpty());
        assertTrue(nullMobile.iosSimAppPaths().isEmpty());
        assertEquals("", nullMobile.iosBundleId());
        assertEquals("", nullMobile.iosDerivedDataPrefix());
        assertEquals("", nullMobile.iosBuildWorkspace());
        assertTrue(nullMobile.iosBuildSchemes().isEmpty());
        assertEquals("", nullMobile.androidBuildDir());
        assertEquals("", nullMobile.androidBuildTask());

        ShaftDashboardConfig.MobileConfig fullMobile = new ShaftDashboardConfig.MobileConfig(
                List.of("a.apk"), "com.a", List.of("com.b"), List.of("a.app"), "com.ios",
                "Prefix-", "../ios/App.xcworkspace", List.of("App-Stage"), "../android", ":app:assembleDebug");
        assertEquals("com.a", fullMobile.androidPackageId());

        ShaftDashboardConfig.ServiceConfig nullSvc = new ShaftDashboardConfig.ServiceConfig(null, null, 0, null, null);
        assertEquals("", nullSvc.id());
        assertEquals("", nullSvc.label());
        assertTrue(nullSvc.startCommand().isEmpty());
        assertTrue(nullSvc.stopCommand().isEmpty());
        ShaftDashboardConfig.ServiceConfig fullSvc = new ShaftDashboardConfig.ServiceConfig(
                "svc", "Svc", 8080, List.of("java", "-version"), List.of("echo", "stop"));
        assertEquals("svc", fullSvc.id());

        ShaftDashboardConfig.PresetConfig nullPreset = new ShaftDashboardConfig.PresetConfig(
                null, null, null, null, null, null, null);
        assertEquals("", nullPreset.id());
        assertTrue(nullPreset.groups().isEmpty());
        assertTrue(nullPreset.parameters().isEmpty());
        ShaftDashboardConfig.PresetConfig fullPreset = new ShaftDashboardConfig.PresetConfig(
                "p1", "P1", "all", "", List.of("smoke"), "immediate", Map.of("k", "v"));
        assertEquals("p1", fullPreset.id());

        ShaftDashboardConfig.OverviewDocConfig nullDoc = new ShaftDashboardConfig.OverviewDocConfig(null, null, null, null);
        assertEquals("", nullDoc.id());
        assertEquals("markdown-table", nullDoc.type());
        ShaftDashboardConfig.OverviewDocConfig fullDoc = new ShaftDashboardConfig.OverviewDocConfig(
                "d1", "Title", "docs/a.md", "issues-digest");
        assertEquals("issues-digest", fullDoc.type());

        ShaftDashboardConfig.SessionFileConfig nullSf = new ShaftDashboardConfig.SessionFileConfig(null, null, null);
        assertEquals("token", nullSf.field());
        ShaftDashboardConfig.SessionFileConfig blankFieldSf = new ShaftDashboardConfig.SessionFileConfig("a.json", "A", "   ");
        assertEquals("token", blankFieldSf.field());
        ShaftDashboardConfig.SessionFileConfig explicitSf = new ShaftDashboardConfig.SessionFileConfig("a.json", "A", "sid");
        assertEquals("sid", explicitSf.field());

        ShaftDashboardConfig.SecretKeyConfig nullKey = new ShaftDashboardConfig.SecretKeyConfig(null, null, null);
        assertEquals("", nullKey.key());
        ShaftDashboardConfig.SecretKeyConfig fullKey = new ShaftDashboardConfig.SecretKeyConfig("K", "cat", "Lbl");
        assertEquals("Lbl", fullKey.label());

        ShaftDashboardConfig.SecretsConfig nullSecrets = new ShaftDashboardConfig.SecretsConfig(null, null);
        assertTrue(nullSecrets.sessionFiles().isEmpty());
        assertTrue(nullSecrets.keys().isEmpty());
        ShaftDashboardConfig.SecretsConfig fullSecrets = new ShaftDashboardConfig.SecretsConfig(
                List.of(explicitSf), List.of(fullKey));
        assertEquals(1, fullSecrets.keys().size());

        ShaftDashboardConfig.RunnerConfig nullRunner = new ShaftDashboardConfig.RunnerConfig(null);
        assertTrue(nullRunner.postRunRestorePaths().isEmpty());
        ShaftDashboardConfig.RunnerConfig fullRunner = new ShaftDashboardConfig.RunnerConfig(List.of("a.properties"));
        assertEquals(1, fullRunner.postRunRestorePaths().size());

        ShaftDashboardConfig.TargetOverrideConfig nullTarget = new ShaftDashboardConfig.TargetOverrideConfig(null, null);
        assertEquals("", nullTarget.mavenProfile());
        assertTrue(nullTarget.systemProperties().isEmpty());
        ShaftDashboardConfig.TargetOverrideConfig fullTarget = new ShaftDashboardConfig.TargetOverrideConfig(
                "prof", Map.of("k", "v"));
        assertEquals("prof", fullTarget.mavenProfile());

        // ShaftDashboardConfig constructor with null ExtendedMeta and null fields inside ExtendedMeta
        ShaftDashboardConfig.ProjectMeta projMeta = new ShaftDashboardConfig.ProjectMeta(
                1, false, "Proj", "auto", List.of(), List.of());
        ShaftDashboardConfig.ClassificationMeta emptyClass = new ShaftDashboardConfig.ClassificationMeta(
                List.of(), List.of(), List.of(), List.of());
        ShaftDashboardConfig withNullExt = new ShaftDashboardConfig(
                projMeta, BrandPack.defaults(), emptyClass, List.of(), List.of(), null);
        assertTrue(withNullExt.services().isEmpty());
        assertTrue(withNullExt.targets().isEmpty());

        ShaftDashboardConfig withNullExtFields = new ShaftDashboardConfig(
                projMeta, BrandPack.defaults(), emptyClass, List.of(), List.of(),
                new ShaftDashboardConfig.ExtendedMeta(null, null, null, null, null, null, null));
        assertEquals("", withNullExtFields.mobile().androidPackageId());
        assertTrue(withNullExtFields.presets().isEmpty());
        assertTrue(withNullExtFields.overviewDocs().isEmpty());
        assertTrue(withNullExtFields.secrets().keys().isEmpty());
        assertTrue(withNullExtFields.runner().postRunRestorePaths().isEmpty());

        // withBrand with null and empty warnings
        assertTrue(withNullExt.withBrand(BrandPack.defaults(), null).configWarnings().isEmpty());
        assertTrue(withNullExt.withBrand(BrandPack.defaults(), List.of()).configWarnings().isEmpty());

        // Parameter resolvers: null map, empty defaults, select with empty options, comma-separated group blanks
        List<ShaftDashboardConfig.ParameterDef> params = List.of(
                new ShaftDashboardConfig.ParameterDef("emptySys", "Empty", "text", List.of(), "", "systemProperty", "emptySys"),
                new ShaftDashboardConfig.ParameterDef("openSel", "Open", "select", List.of(), "v1", "testParameter", "openSel"),
                new ShaftDashboardConfig.ParameterDef("strictSel", "Strict", "select", List.of("a", "b"), "a", "testFilter", "strictSel"),
                new ShaftDashboardConfig.ParameterDef("incEmpty", "IncEmpty", "text", List.of(), "", "includeGroups", "groups"),
                new ShaftDashboardConfig.ParameterDef("incList", "IncList", "text", List.of(), "smoke, ,regression,", "includeGroups", "groups"),
                new ShaftDashboardConfig.ParameterDef("excList", "ExcList", "text", List.of(), "", "excludeGroups", "excludedGroups"));
        ShaftDashboardConfig paramCfg = new ShaftDashboardConfig(
                projMeta, BrandPack.defaults(),
                new ShaftDashboardConfig.ClassificationMeta(List.of(), params, List.of(), List.of()),
                List.of(), List.of());

        assertTrue(paramCfg.resolveParameterSystemProperties(null).isEmpty());
        assertEquals(Map.of("openSel", "v1"), paramCfg.resolveTestParameters(null));
        assertEquals(Map.of("strictSel", "a"), paramCfg.resolveTestFilters(null));
        assertEquals(Map.of("strictSel", "b"), paramCfg.resolveTestFilters(Map.of("strictSel", "b")));
        assertTrue(paramCfg.resolveTestParameters(Map.of("openSel", "   ")).isEmpty());
        assertEquals(List.of("smoke", "regression"), paramCfg.resolveIncludeGroups(null));
        assertTrue(paramCfg.resolveExcludeGroups(null).isEmpty());
        assertEquals(List.of("wip"), paramCfg.resolveExcludeGroups(Map.of("excList", " , wip , ")));
        assertThrows(IllegalArgumentException.class,
                () -> paramCfg.resolveExcludeGroups(Map.of("excList", "bad group!")));

        // toPublicConfigMap branches for partial mobile build flags & empty/populated services
        ShaftDashboardConfig partialMobileCfg = new ShaftDashboardConfig(
                projMeta, BrandPack.defaults(), emptyClass, List.of(), List.of(),
                new ShaftDashboardConfig.ExtendedMeta(
                        new ShaftDashboardConfig.MobileConfig(
                                List.of(), "", List.of(), List.of(), "", "", "../ios/App.xcworkspace",
                                List.of(), "../android", ""),
                        List.of(nullSvc, fullSvc), List.of(), List.of(),
                        ShaftDashboardConfig.SecretsConfig.empty(), ShaftDashboardConfig.RunnerConfig.empty(), Map.of()));
        Map<?, ?> partialMobileMap = (Map<?, ?>) partialMobileCfg.toPublicConfigMap().get("mobile");
        assertEquals(false, partialMobileMap.get("canBuildAndroid"));
        assertEquals(false, partialMobileMap.get("canBuildIos"));

        ShaftDashboardConfig fullMobileCfg = new ShaftDashboardConfig(
                projMeta, BrandPack.defaults(), emptyClass, List.of(), List.of(),
                new ShaftDashboardConfig.ExtendedMeta(
                        fullMobile, List.of(fullSvc), List.of(fullPreset), List.of(fullDoc),
                        fullSecrets, fullRunner, Map.of("stage", fullTarget)));
        Map<?, ?> fullMobileMap = (Map<?, ?>) fullMobileCfg.toPublicConfigMap().get("mobile");
        assertEquals(true, fullMobileMap.get("canBuildAndroid"));
        assertEquals(true, fullMobileMap.get("canBuildIos"));
        assertEquals(true, fullMobileMap.get("hasAndroidAppPaths"));
        assertEquals(true, fullMobileMap.get("hasIosSimAppPaths"));
        assertNotNull(ShaftDashboardConfig.defaults(repo));
    }

    @Test
    void validatesStrictAndLenientExtendedYamlBranches(@TempDir Path repo) throws Exception {
        // Strict rejections across services, presets, overview, secrets, targets, and mobile
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "services:\n  - id: \"bad svc!\"\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "services:\n  - id: s1\n    tcpPort: 0\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "services:\n  - id: s1\n    tcpPort: \"not-a-port\"\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "services:\n  - id: s1\n    stopCommand: [\"sh\", \"-c\", \"echo;bad\"]\n"));

        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "presets:\n  - id: \"bad preset!\"\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "presets:\n  - id: p1\n    scope: invalid-scope\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "presets:\n  - id: p1\n    runType: invalid-type\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "presets:\n  - id: p1\n    scopeId: \"../escape\"\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "presets:\n  - id: p1\n    scopeId: \"bad;scope\"\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "presets:\n  - id: p1\n    groups: [\"bad group!\"]\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "presets:\n  - id: p1\n    parameters:\n      \"bad key!\": v\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "presets:\n  - id: p1\n    parameters:\n      okKey: \"bad;val\"\n"));

        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "overview:\n  docs:\n    - id: \"bad id!\"\n      path: docs/a.md\n"));
        assertThrows(SecurityException.class, () -> YamlConfigLoader.parseStrict(repo,
                "overview:\n  docs:\n    - id: d1\n      path: \"docs/bad\\u0007.md\"\n"));

        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "secrets:\n  sessionFiles:\n    - path: sessions/auth.txt\n      field: token\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "secrets:\n  sessionFiles:\n    - path: sessions/auth.json\n      field: \"bad field!\"\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "secrets:\n  keys:\n    - key: \"bad key!\"\n"));

        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "targets:\n  \"bad target!\":\n    mavenProfile: p1\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "targets:\n  stage:\n    mavenProfile: \"bad;prof\"\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "targets:\n  stage:\n    systemProperties:\n      \"bad key!\": v\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "targets:\n  stage:\n    systemProperties:\n      okKey: \"bad;val\"\n"));

        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "mobile:\n  androidPackageId: \"bad pkg!\"\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "mobile:\n  forbiddenPackageIds: [\"bad pkg!\"]\n"));
        assertTrue(YamlConfigLoader.parseStrict(repo,
                "mobile:\n  iosBuildSchemes: [\"\"]\n").mobile().iosBuildSchemes().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "mobile:\n  iosBuildSchemes: [\"../bad\"]\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "mobile:\n  iosBuildSchemes: [\"bad;scheme\"]\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "mobile:\n  androidBuildTask: \"..:app\"\n"));
        assertThrows(IllegalArgumentException.class, () -> YamlConfigLoader.parseStrict(repo,
                "mobile:\n  iosDerivedDataPrefix: \"bad\\\\path\"\n"));

        // Non-list / non-map containers return empty defaults cleanly
        ShaftDashboardConfig wrongShapes = YamlConfigLoader.parseStrict(repo, """
                version: 1
                overview:
                  docs: "not-a-list"
                secrets:
                  sessionFiles: "not-a-list"
                  keys: "not-a-list"
                runner: "not-a-map"
                targets: "not-a-map"
                """);
        assertTrue(wrongShapes.overviewDocs().isEmpty());
        assertTrue(wrongShapes.secrets().sessionFiles().isEmpty());
        assertTrue(wrongShapes.secrets().keys().isEmpty());
        assertTrue(wrongShapes.runner().postRunRestorePaths().isEmpty());
        assertTrue(wrongShapes.targets().isEmpty());

        // Lenient mode collects warnings & skips malformed entries across every extended block
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                mobile:
                  androidPackageId: "   "
                  iosBundleId: "bad bundle!"
                  forbiddenPackageIds: ["bad pkg!", "com.valid.pkg"]
                  iosDerivedDataPrefix: "   "
                  iosBuildWorkspace: "   "
                  androidBuildDir: "../../outside"
                  iosBuildSchemes: ["", "../bad", "bad;scheme", "Valid Scheme"]
                  androidBuildTask: "   "
                services:
                  - "not-a-map"
                  - id: "bad svc!"
                  - id: bad-port-zero
                    tcpPort: 0
                  - id: bad-port-str
                    tcpPort: "abc"
                  - id: bad-start
                    tcpPort: ""
                    startCommand: ["sh", "-c", "echo;bad"]
                  - id: bad-stop
                    tcpPort: "8085"
                    startCommand: ["java", "-version"]
                    stopCommand: ["sh", "-c", "echo;bad"]
                  - id: good-svc
                    label: "   "
                    tcpPort: "8090"
                  - id: ctrl-svc
                    label: "My\\u0007Service"
                  - id: only-ctrl
                    label: "\\u0007\\u0008"
                presets:
                  - "not-a-map"
                  - id: "bad preset!"
                  - id: bad-scope
                    scope: unknown
                  - id: bad-scope-id-dot
                    scopeId: "../esc"
                  - id: bad-scope-id-semi
                    scopeId: "bad;id"
                  - id: good-preset
                    groups: ["bad grp!", "smoke"]
                    parameters:
                      nullVal: null
                      "bad key!": ok
                      goodKey: "bad;val"
                      validKey: "validVal"
                overview:
                  docs:
                    - "not-a-map"
                    - id: "bad id!"
                      path: docs/a.md
                    - id: bad-type
                      path: docs/a.md
                      type: invalid
                    - id: bad-path-esc
                      path: ../escape.md
                    - id: bad-path-ctrl
                      path: "docs/bad\\u0007.md"
                    - id: bad-path-bs
                      path: "docs\\\\bad.md"
                    - id: bad-path-blank
                      path: "   "
                    - id: ok-doc
                      title: ""
                      path: docs/ok.md
                secrets:
                  sessionFiles:
                    - "not-a-map"
                    - path: ../escape.json
                      field: tok
                    - path: sessions/not-json.txt
                      field: tok
                    - path: sessions/bad-field.json
                      field: "bad field!"
                    - path: sessions/ok.json
                      field: tok
                  keys:
                    - "not-a-map"
                    - key: "bad key!"
                    - key: OK_KEY
                runner:
                  postRunRestorePaths:
                    - ../escape.properties
                    - "a\\\\b.properties"
                    - "   "
                    - src/test/resources/ok.properties
                targets:
                  "bad target!":
                    mavenProfile: p1
                  nonMapVal: "not-a-map"
                  blankProf:
                    mavenProfile: "   "
                    systemProperties: "not-a-map"
                  badProf:
                    mavenProfile: "bad;prof"
                    systemProperties:
                      nullProp: null
                      "bad key!": v
                      okProp: "bad;val"
                      cleanProp: cleanVal
                """, StandardCharsets.UTF_8);

        ShaftDashboardConfig lenient = YamlConfigLoader.loadOrDefault(repo);
        assertEquals(List.of("com.valid.pkg"), lenient.mobile().forbiddenPackageIds());
        assertEquals(List.of("Valid Scheme"), lenient.mobile().iosBuildSchemes());
        assertEquals(3, lenient.services().size());
        assertEquals("good-svc", lenient.services().getFirst().label());
        assertEquals("MyService", lenient.services().get(1).label());
        assertEquals("only-ctrl", lenient.services().get(2).label());
        assertEquals(1, lenient.presets().size());
        assertEquals(List.of("smoke"), lenient.presets().getFirst().groups());
        assertEquals("validVal", lenient.presets().getFirst().parameters().get("validKey"));
        assertEquals(1, lenient.overviewDocs().size());
        assertEquals(1, lenient.secrets().sessionFiles().size());
        assertEquals(1, lenient.secrets().keys().size());
        assertEquals(List.of("src/test/resources/ok.properties"), lenient.runner().postRunRestorePaths());
        assertTrue(lenient.targets().containsKey("blankProf"));
        assertEquals("cleanVal", lenient.targets().get("badProf").systemProperties().get("cleanProp"));
        assertTrue(lenient.configWarnings().size() >= 15);
    }

    @Test
    void coversCanonicalPathSymlinkAndSiblingEdgeCases(@TempDir Path parentDir, @TempDir Path outside) throws Exception {
        Path repo = Files.createDirectories(parentDir.resolve("main-repo"));
        Path extFile = outside.resolve("ext.apk");
        Files.writeString(extFile, "ext", StandardCharsets.UTF_8);

        // Edge cases in isSafeRepoOrSiblingPath
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, "target/a\0b.apk"));
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, "../a/../b.apk"));
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, "..//etc/passwd"));
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(repo, "../."));
        assertFalse(YamlConfigLoader.isSafeRepoOrSiblingPath(Path.of("/"), "../sibling/a.apk"));

        // Edge cases in resolveCanonicalRepoOrSiblingPath: "." equals boundary, missing repoRoot IOException
        assertNull(YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(repo, "."));
        assertNull(YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(parentDir.resolve("missing-root"), "a.apk"));

        // Symlinked file & symlinked directory escaping boundary
        try {
            Path symFile = repo.resolve("sym.apk");
            Files.createSymbolicLink(symFile, extFile);
            assertNull(YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(repo, "sym.apk"));

            Path symDir = repo.resolve("symdir");
            Files.createSymbolicLink(symDir, outside);
            assertNull(YamlConfigLoader.resolveCanonicalRepoOrSiblingPath(repo, "symdir/ext.apk"));
        } catch (UnsupportedOperationException | SecurityException ignored) {
            // Symlink creation restricted on some filesystems.
        }
    }

    @Test
    void supportsLightOnlyThemeLockingAllowedThemesAndNullDarkLogoUrlWhenAbsent(@TempDir Path repo) throws Exception {
        Path assets = Files.createDirectories(repo.resolve("assets"));
        Files.writeString(assets.resolve("light.svg"), "<svg/>", StandardCharsets.UTF_8);

        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                brand:
                  accentColor: "#005596"
                  logo: assets/light.svg
                  defaultTheme: light
                  lockTheme: true
                  allowedThemes:
                    - light
                """, StandardCharsets.UTF_8);

        ShaftDashboardConfig cfg = YamlConfigLoader.loadOrDefault(repo);
        BrandPack brand = cfg.brand();
        assertTrue(brand.lockTheme());
        assertEquals(List.of("light"), brand.allowedThemes());
        assertEquals(List.of("light"), brand.effectiveAllowedThemes());
        assertEquals("light", brand.effectiveDefaultTheme());

        Map<String, Object> pub = brand.toPublicMap();
        assertEquals(true, pub.get("hasLogo"));
        assertEquals("/api/brand/logo", pub.get("logoUrl"));
        assertEquals(false, pub.get("hasDarkLogo"));
        assertNull(pub.get("darkLogoUrl"), "darkLogoUrl must be null when hasDarkLogo is false");
        assertEquals(true, pub.get("lockTheme"));
        assertEquals(List.of("light"), pub.get("allowedThemes"));
        assertEquals("light", pub.get("defaultTheme"));

        // lockTheme=true with only defaultTheme locks effectiveAllowedThemes to [defaultTheme]
        Path lockOnlyJson = repo.resolve("lock-only.json");
        Files.writeString(lockOnlyJson, "{\"defaultTheme\":\"light\",\"lockTheme\":true}", StandardCharsets.UTF_8);
        BrandPack lockOnly = BrandPack.fromJsonFile(repo, lockOnlyJson);
        assertEquals(List.of("light"), lockOnly.effectiveAllowedThemes());

        // allowedThemes without explicit defaultTheme defaults effectiveDefaultTheme to first allowed entry
        Path allowedOnlyJson = repo.resolve("allowed-only.json");
        Files.writeString(allowedOnlyJson, "{\"allowedThemes\":[\"light\",\"system\"]}", StandardCharsets.UTF_8);
        BrandPack allowedOnly = BrandPack.fromJsonFile(repo, allowedOnlyJson);
        assertEquals("light", allowedOnly.effectiveDefaultTheme());
        assertEquals(List.of("light", "system"), allowedOnly.effectiveAllowedThemes());

        // Fail-closed strict validation on invalid lockTheme, invalid allowedThemes, or mismatched defaultTheme
        Path badLock = repo.resolve("bad-lock.json");
        Files.writeString(badLock, "{\"lockTheme\":\"maybe\"}", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> BrandPack.fromJsonFile(repo, badLock));

        Path badAllowed = repo.resolve("bad-allowed.json");
        Files.writeString(badAllowed, "{\"allowedThemes\":[\"neon\"]}", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> BrandPack.fromJsonFile(repo, badAllowed));

        Path mismatch = repo.resolve("mismatch.json");
        Files.writeString(mismatch, "{\"defaultTheme\":\"dark\",\"allowedThemes\":[\"light\"]}", StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> BrandPack.fromJsonFile(repo, mismatch));

        // Direct BrandPack.validateAllowedThemes coverage (null, blank, mixed-case, dedup, invalid)
        assertEquals(List.of(), BrandPack.validateAllowedThemes(null));
        assertEquals(List.of(), BrandPack.validateAllowedThemes(List.of()));
        assertEquals(List.of("light", "system"), BrandPack.validateAllowedThemes(
                java.util.Arrays.asList(" LIGHT ", "", "   ", null, "System", "light")));
        assertThrows(IllegalArgumentException.class,
                () -> BrandPack.validateAllowedThemes(List.of("light", "ultraviolet")));

        // lockTheme=true with string boolean, defaultTheme=null, and canonical constructor mismatch guard
        Path lockTrueStrJson = repo.resolve("lock-str-true.json");
        Files.writeString(lockTrueStrJson, "{\"lockTheme\":\"true\"}", StandardCharsets.UTF_8);
        BrandPack lockDefault = BrandPack.fromJsonFile(repo, lockTrueStrJson);
        assertTrue(lockDefault.lockTheme());
        assertEquals("system", lockDefault.effectiveDefaultTheme());
        assertEquals(List.of("system"), lockDefault.effectiveAllowedThemes());

        Path lockFalseStrJson = repo.resolve("lock-str-false.json");
        Files.writeString(lockFalseStrJson, "{\"lockTheme\":\"false\",\"allowedThemes\":[\"light\",\"dark\"]}",
                StandardCharsets.UTF_8);
        BrandPack lockFalse = BrandPack.fromJsonFile(repo, lockFalseStrJson);
        assertFalse(lockFalse.lockTheme());
        assertEquals(List.of("light", "dark"), lockFalse.effectiveAllowedThemes());
        assertThrows(IllegalArgumentException.class, () -> new BrandPack(
                "#005596", null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, "dark",
                null, null, null, null, null, null, false, List.of("light")));

        // Lenient YAML falls back cleanly with warnings
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                brand:
                  defaultTheme: dark
                  lockTheme: notabool
                  allowedThemes:
                    - invalidMode
                """, StandardCharsets.UTF_8);
        ShaftDashboardConfig lenientBadAllowed = YamlConfigLoader.loadOrDefault(repo);
        assertFalse(lenientBadAllowed.brand().lockTheme());
        assertFalse(lenientBadAllowed.configWarnings().isEmpty());

        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                brand:
                  defaultTheme: dark
                  lockTheme: notabool
                  allowedThemes:
                    - light
                """, StandardCharsets.UTF_8);
        ShaftDashboardConfig lenient = YamlConfigLoader.loadOrDefault(repo);
        assertFalse(lenient.brand().lockTheme());
        assertEquals("light", lenient.brand().effectiveDefaultTheme());
        assertFalse(lenient.configWarnings().isEmpty());
    }
}
