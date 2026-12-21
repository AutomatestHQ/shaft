package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpToolSecurityAndLeastPrivilegeAuditTest {
    private static final Pattern HOMOGLYPH = Pattern.compile("[\u0400-\u04FF\u0370-\u03FF]");
    private static final Pattern ZERO_WIDTH = Pattern.compile("[\u200B-\u200D\uFEFF]");
    private static final Set<String> MUTATING = Set.of("terminal_exec", "ssh_exec", "file_write", "browser_navigate");

    @Test
    void allToolsPassLpAndTpHygiene() throws Exception {
        Path digest = Path.of("..", "shaft-skills", "cache", "mcp-tool-schemas.digest.json");
        if (!Files.isRegularFile(digest)) {
            digest = Path.of("shaft-skills", "cache", "mcp-tool-schemas.digest.json");
        }
        JsonNode root = new ObjectMapper().readTree(Files.readString(digest));
        int toolCount = root.path("toolCount").asInt();
        assertTrue(toolCount >= 215, "toolCount=" + toolCount);
        JsonNode tools = root.path("tools");
        Set<String> names = new HashSet<>();
        tools.properties().forEach(entry -> names.add(entry.getKey()));
        if (names.isEmpty() && tools.isArray()) {
            tools.forEach(node -> names.add(node.path("name").asText()));
        }
        assertTrue(names.size() >= 215);
        for (String name : names) {
            assertFalse(HOMOGLYPH.matcher(name).find(), name);
            assertFalse(ZERO_WIDTH.matcher(name).find(), name);
            assertFalse(name.toLowerCase(Locale.ROOT).contains("ignore previous"), name);
        }
        JsonNode presets = root.path("presets");
        assertTrue(presets.has("triage") || presets.toString().contains("triage"));
        for (String mutating : MUTATING) {
            if (presets.has("triage")) {
                assertFalse(presets.path("triage").toString().contains(mutating), mutating);
            }
        }
    }
}
