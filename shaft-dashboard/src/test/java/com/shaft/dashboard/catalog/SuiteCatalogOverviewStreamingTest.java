package com.shaft.dashboard.catalog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SuiteCatalogOverviewStreamingTest {

    @SuppressWarnings("unchecked")
    @Test
    void streamsLargeMarkdownTableOver256KbAndRespectsMaxRowsAndMaxBytes(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        StringBuilder largeMd = new StringBuilder();
        largeMd.append("# Matrix\n\n| Case | Module | Description |\n| --- | --- | --- |\n");
        String pad = "x".repeat(300);
        for (int i = 1; i <= 1100; i++) {
            largeMd.append("| TC-").append(i).append(" | core | ").append(pad).append(" |\n");
        }
        Path bigMatrix = repo.resolve("docs/matrix.md");
        Files.createDirectories(bigMatrix.getParent());
        Files.writeString(bigMatrix, largeMd.toString(), StandardCharsets.UTF_8);
        long fileSize = Files.size(bigMatrix);
        assertTrue(fileSize > 256L * 1024L, "Fixture must exceed old 256 KB silent skip threshold");

        StringBuilder digestMd = new StringBuilder("# Known Issues\n");
        for (int i = 1; i <= 25; i++) {
            digestMd.append("- Issue #").append(i).append(" details ").append("y".repeat(60)).append("\n");
        }
        Files.writeString(repo.resolve("docs/issues.md"), digestMd.toString(), StandardCharsets.UTF_8);

        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                overview:
                  docs:
                    - id: row-capped
                      title: Row Capped Matrix
                      path: docs/matrix.md
                      type: markdown-table
                      maxRows: 12
                      maxBytes: 1048576
                    - id: byte-capped
                      title: Byte Capped Matrix
                      path: docs/matrix.md
                      type: markdown-table
                      maxRows: 500
                      maxBytes: 2048
                    - id: digest-capped
                      title: Digest Capped
                      path: docs/issues.md
                      type: issues-digest
                      maxRows: 5
                      maxBytes: 65536
                """, StandardCharsets.UTF_8);

        Map<String, Object> catalog = new SuiteCatalog(repo).buildCatalog();
        List<Map<String, Object>> panels = (List<Map<String, Object>>) catalog.get("overviewPanels");
        assertEquals(3, panels.size());

        Map<String, Object> rowCapped = panels.get(0);
        assertEquals("row-capped", rowCapped.get("id"));
        assertEquals(true, rowCapped.get("truncated"));
        assertEquals(12, rowCapped.get("shownRows"));
        assertEquals(fileSize, ((Number) rowCapped.get("totalBytes")).longValue());
        assertEquals(12, ((List<?>) rowCapped.get("rows")).size());

        Map<String, Object> byteCapped = panels.get(1);
        assertEquals("byte-capped", byteCapped.get("id"));
        assertEquals(true, byteCapped.get("truncated"));
        int byteRows = ((Number) byteCapped.get("shownRows")).intValue();
        assertTrue(byteRows > 0 && byteRows < 15, "Expected byte cap to bound rows: " + byteRows);

        Map<String, Object> digestCapped = panels.get(2);
        assertEquals("digest-capped", digestCapped.get("id"));
        assertEquals(true, digestCapped.get("truncated"));
        assertEquals(5, digestCapped.get("shownRows"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void smallMarkdownTableReportsNotTruncated(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("coverage.md"),
                "| Area | Status |\n| --- | --- |\n| Auth | Pass |\n| Cart | Pass |\n",
                StandardCharsets.UTF_8);
        Files.writeString(repo.resolve("shaft-dashboard.yaml"), """
                version: 1
                overview:
                  docs:
                    - id: small
                      title: Small Table
                      path: coverage.md
                      type: markdown-table
                """, StandardCharsets.UTF_8);

        Map<String, Object> catalog = new SuiteCatalog(repo).buildCatalog();
        List<Map<String, Object>> panels = (List<Map<String, Object>>) catalog.get("overviewPanels");
        assertEquals(1, panels.size());
        assertFalse((Boolean) panels.get(0).get("truncated"));
        assertEquals(2, panels.get(0).get("shownRows"));
    }
}
