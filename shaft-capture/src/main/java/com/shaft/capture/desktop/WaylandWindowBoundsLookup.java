package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.awt.Rectangle;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Resolves HUD/overlay window bounds on Wayland compositors (Sway/Hyprland/env override),
 * falling back to {@code null} when compositor geometry cannot be queried.
 */
public final class WaylandWindowBoundsLookup implements WindowBoundsLookup {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final int MAX_SWAY_JSON_BYTES = 4 * 1024 * 1024;
    private static final int MAX_JSON_DEPTH = 64;

    @Override
    public @Nullable Rectangle bounds(long windowId) {
        if (!WaylandPipeWireFrameSource.isWaylandSession() || windowId == 0L) {
            return null;
        }
        return resolveWithOverride(windowId, System.getenv("SHAFT_WAYLAND_HUD_RECT_" + windowId));
    }

    static @Nullable Rectangle resolveWithOverride(long windowId, @Nullable String override) {
        Rectangle envRect = parseRectCsv(override);
        return envRect != null ? envRect : querySwayTree(windowId);
    }

    /**
     * Parses a {@code x,y,width,height} rectangle string.
     *
     * @param csv rectangle text
     * @return parsed rectangle or {@code null}
     */
    public static @Nullable Rectangle parseRectCsv(@Nullable String csv) {
        if (csv == null || csv.isBlank()) {
            return null;
        }
        String[] parts = csv.split(",", -1);
        if (parts.length != 4) {
            return null;
        }
        try {
            int x = Integer.parseInt(parts[0].trim());
            int y = Integer.parseInt(parts[1].trim());
            int w = Integer.parseInt(parts[2].trim());
            int h = Integer.parseInt(parts[3].trim());
            return (w > 0 && h > 0) ? new Rectangle(x, y, w, h) : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /**
     * Extracts window bounds for {@code windowId} from {@code swaymsg -t get_tree} JSON using
     * exact structural traversal (immune to nested/sibling {@code rect} mis-binding).
     *
     * @param json raw sway tree JSON
     * @param windowId numeric window id
     * @return matched rectangle or {@code null}
     */
    public static @Nullable Rectangle parseSwayTree(String json, long windowId) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return findNodeRect(MAPPER.readTree(json), windowId, 0);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static @Nullable Rectangle findNodeRect(@Nullable JsonNode node, long windowId, int depth) {
        if (node == null || !node.isObject() || depth > MAX_JSON_DEPTH) {
            return null;
        }
        Rectangle direct = extractDirectRect(node, windowId);
        return direct != null ? direct : searchChildNodes(node, windowId, depth + 1);
    }

    private static @Nullable Rectangle extractDirectRect(JsonNode node, long windowId) {
        if (!node.has("id") || node.path("id").asLong(Long.MIN_VALUE) != windowId || !node.has("rect")) {
            return null;
        }
        JsonNode rect = node.path("rect");
        int w = rect.path("width").asInt(0);
        int h = rect.path("height").asInt(0);
        return (w > 0 && h > 0) ? new Rectangle(rect.path("x").asInt(0), rect.path("y").asInt(0), w, h) : null;
    }

    private static @Nullable Rectangle searchChildNodes(JsonNode node, long windowId, int depth) {
        for (String childField : List.of("nodes", "floating_nodes")) {
            Rectangle found = searchArray(node.path(childField), windowId, depth);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static @Nullable Rectangle searchArray(JsonNode children, long windowId, int depth) {
        if (!children.isArray()) {
            return null;
        }
        for (JsonNode child : children) {
            Rectangle found = findNodeRect(child, windowId, depth);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static @Nullable Rectangle querySwayTree(long windowId) {
        try {
            Process proc = new ProcessBuilder(List.of("swaymsg", "-t", "get_tree")).redirectErrorStream(false).start();
            CompletableFuture<byte[]> stdout = CompletableFuture.supplyAsync(() -> readBounded(proc.getInputStream()));
            CompletableFuture<byte[]> stderr = CompletableFuture.supplyAsync(() -> readBounded(proc.getErrorStream()));
            if (!proc.waitFor(2, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                return null;
            }
            byte[] outBytes = stdout.get(1, TimeUnit.SECONDS);
            byte[] ignoredErr = stderr.get(1, TimeUnit.SECONDS);
            if (proc.exitValue() != 0 || ignoredErr == null) {
                return null;
            }
            return parseSwayTree(new String(outBytes, StandardCharsets.UTF_8), windowId);
        } catch (IOException | InterruptedException | ExecutionException | TimeoutException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return null;
        }
    }

    static byte[] readBounded(InputStream in) {
        try {
            return in.readNBytes(MAX_SWAY_JSON_BYTES);
        } catch (IOException ignored) {
            return new byte[0];
        }
    }
}
