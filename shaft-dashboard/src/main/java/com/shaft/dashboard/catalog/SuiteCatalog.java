package com.shaft.dashboard.catalog;

import com.shaft.dashboard.config.ShaftDashboardConfig;
import com.shaft.dashboard.config.YamlConfigLoader;
import com.shaft.dashboard.internal.DashboardJson;
import com.shaft.dashboard.internal.DashboardRunValidator;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Dynamically scans any SHAFT, Maven, Gradle, TestNG, JUnit 5, or Cucumber repository
 * via {@link TestCatalogAdapter} plugins and optional {@code shaft-dashboard.yaml}.
 */
public final class SuiteCatalog {

    private static final Pattern MD_TABLE_SEP = Pattern.compile("^\\|?(\\s*:?-{2,}:?\\s*\\|)+(\\s*:?-{2,}:?\\s*)?\\|?$");

    private final Path repoRoot;
    private final List<TestCatalogAdapter> adapters;

    /** Creates a catalog scanner with built-in TestNG, JUnit 5, Cucumber, and group-constant adapters. */
    public SuiteCatalog(Path repoRoot) {
        this(repoRoot, List.of(
                new TestNgCatalogAdapter(),
                new JUnit5CatalogAdapter(),
                new CucumberCatalogAdapter(),
                new GroupConstantCatalogAdapter()));
    }

    /** Creates a catalog scanner with explicit adapters. */
    public SuiteCatalog(Path repoRoot, List<TestCatalogAdapter> adapters) {
        this.repoRoot = repoRoot.toAbsolutePath().normalize();
        this.adapters = List.copyOf(adapters);
    }

    /** Scans the repository on disk and builds the dynamic catalog payload. */
    public Map<String, Object> buildCatalog() {
        ShaftDashboardConfig config = YamlConfigLoader.loadOrDefault(repoRoot);
        String buildTool = DashboardRunValidator.detectBuildTool(repoRoot);

        List<Map<String, Object>> suites = new ArrayList<>();
        List<Map<String, Object>> classes = new ArrayList<>();
        List<Map<String, Object>> features = new ArrayList<>();
        Set<String> allGroups = new LinkedHashSet<>();

        for (TestCatalogAdapter adapter : adapters) {
            TestCatalogAdapter.CatalogContribution part = adapter.discover(repoRoot, config);
            suites.addAll(part.suites());
            classes.addAll(part.classes());
            features.addAll(part.features());
            allGroups.addAll(part.groups());
        }

        Map<String, Object> props = scanPropertiesProfiles();
        int totalMethods = classes.stream()
                .mapToInt(c -> c.get("methods") instanceof List<?> m ? m.size() : 0)
                .sum();
        List<Map<String, Object>> scopes = buildDynamicScopes(
                repoRoot, suites, classes, features, allGroups, totalMethods, config);

        Map<String, Object> catalog = new LinkedHashMap<>();
        catalog.put("repoRoot", repoRoot.toString());
        catalog.put("buildTool", buildTool);
        catalog.put("hasMavenWrapper", Files.isRegularFile(repoRoot.resolve("mvnw"))
                || Files.isRegularFile(repoRoot.resolve("mvnw.cmd")));
        catalog.put("hasGradleWrapper", Files.isRegularFile(repoRoot.resolve("gradlew"))
                || Files.isRegularFile(repoRoot.resolve("gradlew.bat")));
        catalog.put("scopes", scopes);
        catalog.put("suites", suites);
        catalog.put("classes", classes);
        catalog.put("features", features);
        catalog.put("groups", new ArrayList<>(allGroups));
        List<String> profiles = DashboardJson.asStringList(props.get("profiles"));
        catalog.put("profiles", profiles);
        catalog.put("propertyFiles", props.get("propertyFiles"));
        catalog.put("totalSuites", suites.size());
        catalog.put("totalTestClasses", classes.size());
        catalog.put("totalTestMethods", totalMethods);
        catalog.put("totalFeatures", features.size());
        catalog.put("totalGroups", allGroups.size());
        catalog.put("totalProfiles", profiles.size());
        catalog.put("taxonomy", config.toPublicConfigMap().get("taxonomy"));
        catalog.put("presets", buildPresetsPayload(config));
        catalog.put("overviewPanels", buildOverviewPanels(repoRoot, config));
        return catalog;
    }

    private static List<Map<String, Object>> buildDynamicScopes(
            Path repoRoot,
            List<Map<String, Object>> suites,
            List<Map<String, Object>> classes,
            List<Map<String, Object>> features,
            Set<String> groups,
            int totalMethods,
            ShaftDashboardConfig config) {
        List<Map<String, Object>> scopes = new ArrayList<>();
        if (!suites.isEmpty()) {
            scopes.add(scopeItem("suite",
                    "TestNG Suite XML (" + suites.size() + " suites)",
                    "Suite XML",
                    "Execute any TestNG XML suite under src/test/resources/.",
                    suites.size(), true, "suites"));
        }
        if (!features.isEmpty()) {
            scopes.add(scopeItem("feature",
                    "Cucumber Feature / @Tag (" + features.size() + " features)",
                    "Cucumber Feature",
                    "Execute Cucumber .feature files or filter by @tag expression.",
                    features.size(), true, "features"));
        }
        scopes.add(scopeItem("all",
                "All Project Tests (" + totalMethods + " tests across " + classes.size() + " classes)",
                "All Tests",
                "Run the full discovered project test suite.",
                totalMethods, false, "none"));
        scopes.add(scopeItem("class",
                "Single Test Class / Method (" + classes.size() + " classes)",
                "Class / Method",
                "Target an individual *Test* class or test method.",
                classes.size(), true, "classes"));
        if (!groups.isEmpty()) {
            scopes.add(scopeItem("group",
                    "Test Group / Tag (" + groups.size() + " groups)",
                    "Group / Tag",
                    "Filter tests by TestNG group, JUnit @Tag, or Cucumber @tag.",
                    groups.size(), true, "groups"));
        }
        addCustomTaxonomyScopes(repoRoot, scopes, suites, features, groups, config);
        scopes.add(scopeItem("failed",
                "Re-Run Failed Tests",
                "Failed Only",
                "Re-run failed tests from target/surefire-reports/testng-failed.xml or allure-results/.",
                0, false, "none"));
        return scopes;
    }

    private static void addCustomTaxonomyScopes(
            Path repoRoot,
            List<Map<String, Object>> scopes,
            List<Map<String, Object>> suites,
            List<Map<String, Object>> features,
            Set<String> groups,
            ShaftDashboardConfig config) {
        for (ShaftDashboardConfig.TaxonomyEntry tax : config.taxonomy()) {
            String taxScopeId = "tax:" + tax.id();
            if ("suite-file".equals(tax.source())) {
                if (resolveSafeExistingFile(repoRoot, tax.path()) != null) {
                    Map<String, Object> item = scopeItem(taxScopeId, tax.label(), tax.label(),
                            "Custom suite file: " + tax.path(), 1, false, "none");
                    item.put("taxonomyId", tax.id());
                    item.put("taxonomySource", tax.source());
                    item.put("taxonomyPath", tax.path());
                    item.put("suitePath", tax.path());
                    scopes.add(item);
                }
            } else if ("suite-dir".equals(tax.source())) {
                long matching = suites.stream()
                        .filter(s -> String.valueOf(s.getOrDefault("suitePath", "")).startsWith(tax.path()))
                        .count();
                Map<String, Object> item = scopeItem(taxScopeId, tax.label() + " (" + matching + ")",
                        tax.label(), "Custom suite taxonomy: " + tax.path(), (int) matching, true, "suites");
                item.put("taxonomyId", tax.id());
                item.put("taxonomySource", tax.source());
                item.put("taxonomyPath", tax.path());
                scopes.add(item);
            } else if ("feature-dir".equals(tax.source())) {
                long matching = features.stream()
                        .filter(f -> String.valueOf(f.getOrDefault("featurePath", "")).startsWith(tax.path()))
                        .count();
                Map<String, Object> item = scopeItem(taxScopeId, tax.label() + " (" + matching + ")",
                        tax.label(), "Custom feature taxonomy: " + tax.path(), (int) matching, true, "features");
                item.put("taxonomyId", tax.id());
                item.put("taxonomySource", tax.source());
                item.put("taxonomyPath", tax.path());
                scopes.add(item);
            } else if ("tag-prefix".equals(tax.source()) && !tax.path().isBlank()) {
                long matching = groups.stream().filter(g -> g.startsWith(tax.path())).count();
                Map<String, Object> item = scopeItem(taxScopeId, tax.label() + " (" + matching + ")",
                        tax.label(), "Tag prefix: " + tax.path(), (int) matching, true, "groups");
                item.put("taxonomyId", tax.id());
                item.put("taxonomySource", tax.source());
                item.put("taxonomyPath", tax.path());
                scopes.add(item);
            }
        }
    }

    private static List<Map<String, Object>> buildPresetsPayload(ShaftDashboardConfig config) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ShaftDashboardConfig.PresetConfig p : config.presets()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", p.id());
            row.put("label", p.label());
            row.put("scope", p.scope());
            row.put("scopeId", p.scopeId());
            row.put("groups", p.groups());
            row.put("runType", p.runType());
            row.put("parameters", p.parameters());
            out.add(row);
        }
        return out;
    }

    private static List<Map<String, Object>> buildOverviewPanels(Path repoRoot, ShaftDashboardConfig config) {
        List<Map<String, Object>> panels = new ArrayList<>();
        for (ShaftDashboardConfig.OverviewDocConfig doc : config.overviewDocs()) {
            Path safeFile = resolveSafeExistingFile(repoRoot, doc.path());
            if (safeFile == null) {
                continue;
            }
            try {
                Map<String, Object> panel = streamOverviewPanel(safeFile, doc);
                if (panel != null) {
                    panels.add(panel);
                }
            } catch (IOException ignored) {
                // Unreadable overview doc skipped safely.
            }
        }
        return panels;
    }

    private static @Nullable Map<String, Object> streamOverviewPanel(
            Path safeFile, ShaftDashboardConfig.OverviewDocConfig doc) throws IOException {
        long totalBytes = Files.size(safeFile);
        try (BoundedInputStream bounded = new BoundedInputStream(Files.newInputStream(safeFile), doc.maxBytes());
                BufferedReader reader = new BufferedReader(new InputStreamReader(bounded, StandardCharsets.UTF_8))) {
            if ("markdown-table".equals(doc.type())) {
                return streamMarkdownTablePanel(doc, reader, bounded, totalBytes);
            }
            if ("issues-digest".equals(doc.type())) {
                return streamIssuesDigestPanel(doc, reader, bounded, totalBytes);
            }
            return null;
        }
    }

    /** Byte-bounded stream capping total UTF-8 bytes read before BufferedReader can buffer a single long line (#8914). */
    private static final class BoundedInputStream extends FilterInputStream {
        private final long maxBytes;
        private long readCount;
        private boolean exceeded;

        BoundedInputStream(InputStream in, long maxBytes) {
            super(in);
            this.maxBytes = maxBytes;
        }

        boolean wasTruncated() {
            return exceeded;
        }

        @Override
        public int read() throws IOException {
            if (readCount >= maxBytes) {
                if (!exceeded && super.read() != -1) {
                    exceeded = true;
                }
                return -1;
            }
            int b = super.read();
            if (b != -1) {
                readCount++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len <= 0) {
                return 0;
            }
            if (readCount >= maxBytes) {
                if (!exceeded && super.read() != -1) {
                    exceeded = true;
                }
                return -1;
            }
            int allowed = (int) Math.min(len, maxBytes - readCount);
            int n = super.read(b, off, allowed);
            if (n > 0) {
                readCount += n;
            }
            return n;
        }
    }

    private static @Nullable Path resolveSafeExistingFile(Path repoRoot, @Nullable String relPath) {
        Path relative = parseSafeRelativePath(relPath);
        if (relative == null) {
            return null;
        }
        try {
            Path realRoot = repoRoot.toAbsolutePath().normalize().toRealPath();
            Path candidate = realRoot.resolve(relative).normalize();
            if (!isContainedRegularFile(realRoot, candidate)) {
                return null;
            }
            Path realFile = candidate.toRealPath();
            return isContainedRealFile(realRoot, realFile) ? realFile : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static @Nullable Path parseSafeRelativePath(@Nullable String relPath) {
        if (relPath == null || relPath.isBlank() || relPath.contains("..")
                || relPath.contains("\\") || relPath.indexOf('\0') >= 0) {
            return null;
        }
        Path p = Path.of(relPath.trim());
        return p.isAbsolute() ? null : p;
    }

    private static boolean isContainedRegularFile(Path realRoot, Path candidate) {
        return candidate.startsWith(realRoot)
                && !Files.isSymbolicLink(candidate)
                && Files.isRegularFile(candidate);
    }

    private static boolean isContainedRealFile(Path realRoot, Path realFile) {
        return realFile.startsWith(realRoot) && Files.isRegularFile(realFile);
    }

    private static @Nullable Map<String, Object> streamMarkdownTablePanel(
            ShaftDashboardConfig.OverviewDocConfig doc,
            BufferedReader reader,
            BoundedInputStream bounded,
            long totalBytes) throws IOException {
        long maxBytes = doc.maxBytes();
        int maxRows = doc.maxRows();
        boolean truncated = false;
        String prevLine = null;
        List<String> headers = List.of();
        List<List<String>> rows = new ArrayList<>();
        boolean inTable = false;

        String rawLine;
        while ((rawLine = reader.readLine()) != null) {
            String trimmed = rawLine.trim();
            if (!inTable) {
                if (prevLine != null && prevLine.contains("|") && MD_TABLE_SEP.matcher(trimmed).matches()) {
                    headers = splitMarkdownTableRow(prevLine);
                    if (!headers.isEmpty()) {
                        inTable = true;
                    }
                }
                prevLine = trimmed;
                continue;
            }
            if (trimmed.isEmpty() || !trimmed.contains("|")) {
                break;
            }
            if (rows.size() >= maxRows) {
                truncated = true;
                break;
            }
            rows.add(normalizeTableCells(splitMarkdownTableRow(trimmed), headers.size()));
        }
        if (!inTable) {
            return null;
        }
        if (bounded.wasTruncated()) {
            truncated = true;
        }
        Map<String, Object> panel = new LinkedHashMap<>();
        panel.put("id", doc.id());
        panel.put("title", doc.title());
        panel.put("type", "markdown-table");
        panel.put("headers", headers);
        panel.put("rows", rows);
        panel.put("truncated", truncated);
        panel.put("shownRows", rows.size());
        panel.put("totalBytes", totalBytes);
        panel.put("maxRows", maxRows);
        panel.put("maxBytes", maxBytes);
        return panel;
    }

    private static List<String> normalizeTableCells(List<String> cells, int width) {
        while (cells.size() < width) {
            cells.add("");
        }
        return cells.size() > width ? new ArrayList<>(cells.subList(0, width)) : cells;
    }

    private static List<String> splitMarkdownTableRow(String rawLine) {
        String line = rawLine.trim();
        if (line.startsWith("|")) {
            line = line.substring(1);
        }
        if (line.endsWith("|") && !line.endsWith("\\|")) {
            line = line.substring(0, line.length() - 1);
        }
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\' && i + 1 < line.length() && line.charAt(i + 1) == '|') {
                cur.append('|');
                i++;
            } else if (c == '|') {
                cells.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        cells.add(cur.toString().trim());
        return cells;
    }

    private static @Nullable Map<String, Object> streamIssuesDigestPanel(
            ShaftDashboardConfig.OverviewDocConfig doc,
            BufferedReader reader,
            BoundedInputStream bounded,
            long totalBytes) throws IOException {
        long maxBytes = doc.maxBytes();
        int maxRows = doc.maxRows();
        int shownItems = 0;
        boolean truncated = false;
        List<Map<String, Object>> sections = new ArrayList<>();
        String currentHeading = doc.title();
        List<String> currentItems = new ArrayList<>();

        String raw;
        while ((raw = reader.readLine()) != null) {
            String trimmed = raw.trim();
            if (trimmed.startsWith("#")) {
                if (!currentItems.isEmpty()) {
                    sections.add(digestSection(currentHeading, currentItems));
                    currentItems = new ArrayList<>();
                }
                String h = trimmed.replaceFirst("^#+\\s*", "").trim();
                currentHeading = h.isEmpty() ? doc.title() : h;
            } else if (trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ")) {
                String item = trimmed.substring(2).trim();
                if (!item.isEmpty()) {
                    if (shownItems >= maxRows) {
                        truncated = true;
                        break;
                    }
                    currentItems.add(item);
                    shownItems++;
                }
            }
        }
        if (!currentItems.isEmpty()) {
            sections.add(digestSection(currentHeading, currentItems));
        }
        if (sections.isEmpty()) {
            return null;
        }
        if (bounded.wasTruncated()) {
            truncated = true;
        }
        Map<String, Object> panel = new LinkedHashMap<>();
        panel.put("id", doc.id());
        panel.put("title", doc.title());
        panel.put("type", "issues-digest");
        panel.put("sections", sections);
        panel.put("truncated", truncated);
        panel.put("shownRows", shownItems);
        panel.put("totalBytes", totalBytes);
        panel.put("maxRows", maxRows);
        panel.put("maxBytes", maxBytes);
        return panel;
    }

    private static Map<String, Object> digestSection(String heading, List<String> items) {
        Map<String, Object> sec = new LinkedHashMap<>();
        sec.put("heading", heading);
        sec.put("items", items);
        return sec;
    }

    private static Map<String, Object> scopeItem(
            String id, String label, String shortLabel, String description,
            int count, boolean requiresPicker, String pickerType) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("label", label);
        m.put("shortLabel", shortLabel);
        m.put("description", description);
        m.put("count", count);
        m.put("requiresPicker", requiresPicker);
        m.put("pickerType", pickerType);
        return m;
    }

    private Map<String, Object> scanPropertiesProfiles() {
        Set<String> profiles = new LinkedHashSet<>();
        List<String> files = new ArrayList<>();
        for (String rel : List.of("src/main/resources/properties", "src/test/resources/properties")) {
            Path dir = repoRoot.resolve(rel);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            collectPropertiesDir(dir, profiles, files);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("profiles", new ArrayList<>(profiles));
        out.put("propertyFiles", files);
        return out;
    }

    private void collectPropertiesDir(Path dir, Set<String> profiles, List<String> files) {
        try (Stream<Path> s = Files.list(dir)) {
            for (Path entry : s.sorted().toList()) {
                if (Files.isSymbolicLink(entry)) {
                    continue;
                }
                String name = DashboardJson.fileNameOf(entry);
                if (Files.isDirectory(entry) && !"default".equals(name)) {
                    profiles.add(name);
                } else if (Files.isRegularFile(entry) && name.endsWith(".properties")) {
                    files.add(repoRoot.relativize(entry).toString().replace('\\', '/'));
                }
            }
        } catch (IOException ignored) {
            // Unreadable properties directory skipped.
        }
    }
}
