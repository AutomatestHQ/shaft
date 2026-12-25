package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.awt.Rectangle;
import java.io.InputStream;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves HUD/overlay window bounds on Wayland compositors (env override -> Sway {@code swaymsg}
 * -> Hyprland {@code hyprctl clients -j} -> GNOME Shell {@code Introspect.GetWindows}),
 * falling back to {@code null} when compositor geometry cannot be queried.
 */
public final class WaylandWindowBoundsLookup implements WindowBoundsLookup {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final int MAX_SWAY_JSON_BYTES = 4 * 1024 * 1024;
    private static final int MAX_JSON_DEPTH = 64;
    private static final Pattern GVARIANT_KEY_PREFIX = Pattern.compile("(?:uint64\\s+)?(\\d+)\\s*:\\s*\\{");
    private static final Pattern GVARIANT_INT_FIELD = Pattern.compile(
            "'(x|y|width|height)'\\s*:\\s*<(?:int32\\s+|uint32\\s+)?(-?\\d+)>");

    enum CompositorQuery {
        SWAY, HYPRLAND, GNOME
    }

    @FunctionalInterface
    interface CommandRunner {
        @Nullable String run(CompositorQuery query);
    }

    private final CommandRunner runner;

    /** Creates a lookup backed by host Wayland compositor CLIs. */
    public WaylandWindowBoundsLookup() {
        this(WaylandWindowBoundsLookup::runCompositorQuery);
    }

    WaylandWindowBoundsLookup(CommandRunner runner) {
        this.runner = runner;
    }

    @Override
    public @Nullable Rectangle bounds(long windowId) {
        if (!WaylandPipeWireFrameSource.isWaylandSession() || windowId == 0L) {
            return null;
        }
        return resolveChain(windowId, System.getenv("SHAFT_WAYLAND_HUD_RECT_" + windowId), runner);
    }

    static @Nullable Rectangle resolveWithOverride(long windowId, @Nullable String override) {
        return resolveChain(windowId, override, WaylandWindowBoundsLookup::runCompositorQuery);
    }

    static @Nullable Rectangle resolveChain(long windowId, @Nullable String override, CommandRunner runner) {
        Rectangle envRect = parseRectCsv(override);
        if (envRect != null) {
            return envRect;
        }
        Rectangle sway = parseSwayTree(runner.run(CompositorQuery.SWAY), windowId);
        if (sway != null) {
            return sway;
        }
        Rectangle hypr = parseHyprctlClients(runner.run(CompositorQuery.HYPRLAND), windowId);
        if (hypr != null) {
            return hypr;
        }
        return parseGnomeWindows(runner.run(CompositorQuery.GNOME), windowId);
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
    public static @Nullable Rectangle parseSwayTree(@Nullable String json, long windowId) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return findNodeRect(MAPPER.readTree(json), windowId, 0);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Extracts window bounds for {@code windowId} from {@code hyprctl clients -j} JSON, matching
     * either the client's hex/decimal {@code address} or numeric {@code pid}.
     *
     * @param json raw {@code hyprctl clients -j} JSON array
     * @param windowId numeric window address or pid
     * @return matched rectangle or {@code null}
     */
    public static @Nullable Rectangle parseHyprctlClients(@Nullable String json, long windowId) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode root = MAPPER.readTree(json);
            return root.isArray() ? findHyprClientRect(root, windowId) : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static @Nullable Rectangle findHyprClientRect(JsonNode clients, long windowId) {
        Rectangle byPid = null;
        for (JsonNode client : clients) {
            Rectangle rect = client.isObject() ? extractHyprRect(client) : null;
            if (rect == null) {
                continue;
            }
            if (matchesHyprAddress(client, windowId)) {
                return rect;
            }
            if (byPid == null && matchesHyprPid(client, windowId)) {
                byPid = rect;
            }
        }
        return byPid;
    }

    private static boolean matchesHyprAddress(JsonNode client, long windowId) {
        Long addr = parseHexOrDecimal(client.path("address").asString(null));
        return addr != null && addr == windowId;
    }

    private static boolean matchesHyprPid(JsonNode client, long windowId) {
        return client.has("pid") && client.path("pid").asLong(Long.MIN_VALUE) == windowId;
    }

    /**
     * Extracts window bounds for {@code windowId} from GNOME Shell {@code Introspect.GetWindows}
     * GVariant output (using a quote- and brace-aware scanner immune to titles containing
     * closing braces or spoofed dicts) or a GNOME window-list JSON fallback.
     *
     * @param raw GVariant or JSON output
     * @param windowId numeric GNOME window id
     * @return matched rectangle or {@code null}
     */
    public static @Nullable Rectangle parseGnomeWindows(@Nullable String raw, long windowId) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            return parseGnomeJson(trimmed, windowId);
        }
        String body = extractGVariantWindowDict(trimmed, windowId);
        return body == null ? null : parseTopLevelGVariantRect(body);
    }

    static @Nullable String extractGVariantWindowDict(String text, long windowId) {
        int outerOpen = findOuterDictOpen(text);
        if (outerOpen < 0) {
            return null;
        }
        int i = outerOpen + 1;
        int len = text.length();
        while (i < len) {
            i = skipWhitespaceAndCommas(text, i);
            if (i >= len || text.charAt(i) == '}') {
                return null;
            }
            Matcher keyMatcher = GVARIANT_KEY_PREFIX.matcher(text);
            keyMatcher.region(i, len);
            if (!keyMatcher.lookingAt()) {
                return null;
            }
            int dictStart = keyMatcher.end() - 1;
            int dictEnd = findMatchingBrace(text, dictStart);
            if (dictEnd < 0) {
                return null;
            }
            if (matchesWindowKey(keyMatcher.group(1), windowId)) {
                return text.substring(dictStart + 1, dictEnd);
            }
            i = dictEnd + 1;
        }
        return null;
    }

    /** Skips optional leading {@code (} and {@code @type} GVariant annotation before the outer dict opening brace. */
    private static int findOuterDictOpen(String text) {
        int i = 0;
        int len = text.length();
        while (i < len && (Character.isWhitespace(text.charAt(i)) || text.charAt(i) == '(')) {
            i++;
        }
        if (i < len && text.charAt(i) == '@') {
            while (i < len && !Character.isWhitespace(text.charAt(i))) {
                i++;
            }
            while (i < len && Character.isWhitespace(text.charAt(i))) {
                i++;
            }
        }
        return (i < len && text.charAt(i) == '{') ? i : -1;
    }

    private static boolean matchesWindowKey(String rawKey, long windowId) {
        try {
            return Long.parseUnsignedLong(rawKey) == windowId;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static int skipWhitespaceAndCommas(String text, int index) {
        int i = index;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == ',') {
                i++;
            } else {
                break;
            }
        }
        return i;
    }

    private static int findMatchingBrace(String text, int openIndex) {
        int depth = 0;
        char quote = 0;
        for (int i = openIndex; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\' && i + 1 < text.length()) {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * Parses only top-level {@code 'x'|'y'|'width'|'height': <int>} entries at brace/bracket
     * depth 0, skipping all quoted strings and nested dict/array values.
     */
    private static @Nullable Rectangle parseTopLevelGVariantRect(String body) {
        StringBuilder topLevel = new StringBuilder(body.length());
        int braceDepth = 0;
        int bracketDepth = 0;
        int i = 0;
        while (i < body.length()) {
            char c = body.charAt(i);
            if (isTopLevelQuotedVariant(body, i, braceDepth, bracketDepth)) {
                topLevel.append("<>");
                i = skipTopLevelQuotedVariant(body, i);
            } else if (isNestedQuote(c, braceDepth, bracketDepth)) {
                i = skipQuoted(body, i + 1, c);
            } else if (c == '{' || c == '}') {
                braceDepth = Math.max(0, braceDepth + (c == '{' ? 1 : -1));
                i++;
            } else if (c == '[' || c == ']') {
                bracketDepth = Math.max(0, bracketDepth + (c == '[' ? 1 : -1));
                i++;
            } else {
                appendIfTopLevel(topLevel, c, braceDepth, bracketDepth);
                i++;
            }
        }
        return parseGVariantRect(topLevel.toString());
    }

    private static boolean isQuote(char c) {
        return c == '\'' || c == '"';
    }

    private static boolean isTopLevelQuotedVariant(String body, int i, int braceDepth, int bracketDepth) {
        return braceDepth == 0 && bracketDepth == 0
                && body.charAt(i) == '<'
                && i + 1 < body.length()
                && isQuote(body.charAt(i + 1));
    }

    private static boolean isNestedQuote(char c, int braceDepth, int bracketDepth) {
        return isQuote(c) && (braceDepth > 0 || bracketDepth > 0);
    }

    private static int skipTopLevelQuotedVariant(String body, int i) {
        int next = skipQuoted(body, i + 2, body.charAt(i + 1));
        return (next < body.length() && body.charAt(next) == '>') ? next + 1 : next;
    }

    private static void appendIfTopLevel(StringBuilder out, char c, int braceDepth, int bracketDepth) {
        if (braceDepth == 0 && bracketDepth == 0) {
            out.append(c);
        }
    }

    private static int skipQuoted(String text, int start, char quote) {
        int i = start;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                i += 2;
            } else if (c == quote) {
                return i + 1;
            } else {
                i++;
            }
        }
        return i;
    }

    private static @Nullable Rectangle parseGnomeJson(String json, long windowId) {
        try {
            JsonNode root = MAPPER.readTree(json);
            if (root.isObject()) {
                return extractGnomeJsonWindow(root, windowId);
            }
            if (!root.isArray()) {
                return null;
            }
            for (JsonNode item : root) {
                Rectangle found = extractGnomeJsonWindow(item, windowId);
                if (found != null) {
                    return found;
                }
            }
            return null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static @Nullable Rectangle extractGnomeJsonWindow(JsonNode node, long windowId) {
        if (!node.isObject() || !node.has("id") || node.path("id").asLong(Long.MIN_VALUE) != windowId) {
            return null;
        }
        JsonNode rect = node.has("rect") && node.path("rect").isObject() ? node.path("rect") : node;
        int w = rect.path("width").asInt(0);
        int h = rect.path("height").asInt(0);
        return (w > 0 && h > 0) ? new Rectangle(rect.path("x").asInt(0), rect.path("y").asInt(0), w, h) : null;
    }

    private static @Nullable Rectangle parseGVariantRect(String sanitizedBody) {
        Integer x = null;
        Integer y = null;
        Integer w = null;
        Integer h = null;
        Matcher fields = GVARIANT_INT_FIELD.matcher(sanitizedBody);
        while (fields.find()) {
            int val;
            try {
                val = Integer.parseInt(fields.group(2));
            } catch (NumberFormatException ex) {
                return null;
            }
            switch (fields.group(1)) {
                case "x" -> x = val;
                case "y" -> y = val;
                case "width" -> w = val;
                case "height" -> h = val;
                default -> { }
            }
        }
        if (x != null && y != null && w != null && h != null && w > 0 && h > 0) {
            return new Rectangle(x, y, w, h);
        }
        return null;
    }

    private static @Nullable Rectangle extractHyprRect(JsonNode client) {
        JsonNode at = client.path("at");
        JsonNode size = client.path("size");
        if (!at.isArray() || at.size() < 2 || !size.isArray() || size.size() < 2) {
            return null;
        }
        int w = size.get(0).asInt(0);
        int h = size.get(1).asInt(0);
        return (w > 0 && h > 0) ? new Rectangle(at.get(0).asInt(0), at.get(1).asInt(0), w, h) : null;
    }

    static @Nullable Long parseHexOrDecimal(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        try {
            if (trimmed.startsWith("0x") || trimmed.startsWith("0X")) {
                return Long.parseUnsignedLong(trimmed.substring(2), 16);
            }
            return Long.parseLong(trimmed);
        } catch (NumberFormatException ex) {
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

    private static @Nullable String runCompositorQuery(CompositorQuery query) {
        ProcessBuilder pb = switch (query) {
            case SWAY -> new ProcessBuilder("swaymsg", "-t", "get_tree");
            case HYPRLAND -> new ProcessBuilder("hyprctl", "clients", "-j");
            case GNOME -> new ProcessBuilder(
                    "gdbus", "call", "--session",
                    "--dest", "org.gnome.Shell.Introspect",
                    "--object-path", "/org/gnome/Shell/Introspect",
                    "--method", "org.gnome.Shell.Introspect.GetWindows");
        };
        BoundedProcessRunner.Outcome out = BoundedProcessRunner.run(pb, 2_000L, MAX_SWAY_JSON_BYTES);
        return out.exitCode() == 0 ? out.stdout() : null;
    }

    static byte[] readBounded(InputStream in) {
        return BoundedProcessRunner.drainBounded(in, MAX_SWAY_JSON_BYTES);
    }
}
