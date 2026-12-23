package com.shaft.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * Deterministic SHA-256 manifest digest over sorted {@code (name, description, inputSchema)} tool
 * definitions so clients detect mid-session shadowing or tampering (#8574, cline#9786).
 */
public final class ToolManifestDigest {
    /** Canonical projection of one MCP tool definition. */
    public record ToolEntry(String name, String description, String inputSchemaJson) {
    }

    private ToolManifestDigest() {
        throw new IllegalStateException("Utility class");
    }

    /** Computes lowercase hex SHA-256 over the canonically sorted tool catalog entries. */
    public static String sha256(List<ToolEntry> entries) {
        List<ToolEntry> sorted = (entries == null ? List.<ToolEntry>of() : entries).stream()
                .sorted(Comparator.comparing(ToolEntry::name))
                .toList();
        StringBuilder canonical = new StringBuilder("[");
        for (int i = 0; i < sorted.size(); i++) {
            ToolEntry e = sorted.get(i);
            if (i > 0) {
                canonical.append(',');
            }
            canonical.append("{\"description\":").append(quote(e.description()))
                    .append(",\"inputSchema\":").append(e.inputSchemaJson() == null || e.inputSchemaJson().isBlank() ? "{}" : e.inputSchemaJson().trim())
                    .append(",\"name\":").append(quote(e.name())).append('}');
        }
        canonical.append(']');
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String quote(String raw) {
        if (raw == null) {
            return "\"\"";
        }
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
