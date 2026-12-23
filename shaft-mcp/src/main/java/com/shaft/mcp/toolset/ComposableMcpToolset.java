package com.shaft.mcp.toolset;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Immutable composable toolset supporting {@code filtered}, {@code prefixed}, and collision-rejecting
 * {@code combine} operations ahead of manifest digest computation (#8577).
 */
public final class ComposableMcpToolset {
    private final Map<String, Object> tools;

    private ComposableMcpToolset(Map<String, Object> tools) {
        this.tools = Map.copyOf(tools);
    }

    /** Creates an immutable toolset from a name-to-descriptor map. */
    public static ComposableMcpToolset of(Map<String, ?> tools) {
        Map<String, Object> copy = new LinkedHashMap<>();
        java.util.Objects.requireNonNull(tools, "tools").forEach((k, v) -> {
            if (k != null && v != null) {
                copy.put(k, v);
            }
        });
        return new ComposableMcpToolset(copy);
    }

    /** Returns a new toolset keeping only names matching {@code predicate}. */
    public ComposableMcpToolset filtered(Predicate<String> predicate) {
        Map<String, Object> out = new LinkedHashMap<>();
        tools.forEach((name, descriptor) -> {
            if (predicate.test(name)) {
                out.put(name, descriptor);
            }
        });
        return new ComposableMcpToolset(out);
    }

    /** Returns a new toolset with every tool name prefixed by {@code prefix}. */
    public ComposableMcpToolset prefixed(String prefix) {
        String p = Objects.requireNonNull(prefix, "prefix");
        Map<String, Object> out = new LinkedHashMap<>();
        tools.forEach((name, descriptor) -> out.put(p + name, descriptor));
        return new ComposableMcpToolset(out);
    }

    /** Combines multiple toolsets, failing closed on any tool-name collision. */
    public static ComposableMcpToolset combine(ComposableMcpToolset... toolsets) {
        Map<String, Object> merged = new LinkedHashMap<>();
        for (ComposableMcpToolset ts : toolsets) {
            if (ts == null) {
                continue;
            }
            for (Map.Entry<String, Object> entry : ts.tools.entrySet()) {
                if (merged.containsKey(entry.getKey())) {
                    throw new IllegalArgumentException("Duplicate MCP tool name collision: " + entry.getKey());
                }
                merged.put(entry.getKey(), entry.getValue());
            }
        }
        return new ComposableMcpToolset(merged);
    }

    /** Returns immutable view of exposed tool names. */
    public Set<String> names() {
        return tools.keySet();
    }

    /** Returns immutable descriptor map. */
    public Map<String, Object> asMap() {
        return tools;
    }
}
