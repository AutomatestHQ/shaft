package com.shaft.mcp;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Selects which MCP service beans are exposed and strips the redundant JSON Schema
 * dialect URL from each exposed input schema. Blank or unset selectors default to the
 * 4-tool {@code gateway} toolset (&lt;2 KB), while {@code all} and {@code *} expose all
 * domain toolsets.
 */
final class McpToolsets {
    /** Compact tools/list UTF-8 size before issue #8152, measured with all 122 tools. */
    static final int PRE_8152_COMPACT_TOOLS_LIST_BYTES = 79_741;
    private static final String GATEWAY_KEY = "gateway";
    static final String CORE12_KEY = "core12";
    private static final String TOOL_INDEX_RESOURCE = "/META-INF/shaft-mcp/tool-index.json";

    /** Curated 12 highest-frequency SHAFT tools for {@code SHAFT_MCP_TOOLSETS=core12}. */
    static final Set<String> CORE12_TOOLS = Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
            "driver_initialize",
            "driver_quit",
            "browser_navigate",
            "browser_take_screenshot",
            "browser_aria_snapshot",
            "element_click",
            "element_type",
            "element_get_text",
            "doctor_env_preflight",
            "doctor_analyze_failed_allure",
            "allure_inspect_evidence",
            "api_request")));

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<ServiceGroup> GROUPS = List.of(
            new ServiceGroup("engine", EngineService.class, List.of("engine")),
            new ServiceGroup("browser", BrowserService.class, List.of("browser")),
            new ServiceGroup("element", ElementService.class, List.of("element")),
            new ServiceGroup("mobile", MobileService.class, List.of("mobile")),
            new ServiceGroup("capture", CaptureService.class, List.of("capture")),
            new ServiceGroup("doctor", DoctorService.class, List.of("doctor")),
            new ServiceGroup("trace", TraceService.class, List.of("trace", "retro")),
            new ServiceGroup("healer", HealerService.class, List.of("healer", "heal")),
            new ServiceGroup("guide", GuideService.class, List.of("guide")),
            new ServiceGroup("project", ShaftProjectService.class, List.of("project")),
            new ServiceGroup("test-automation", TestAutomationService.class, List.of("test-automation", "report")),
            new ServiceGroup("coding-partner", CodingPartnerService.class, List.of("coding-partner")),
            new ServiceGroup("autobot", AutobotService.class, List.of("autobot")),
            new ServiceGroup("planner", PlannerService.class, List.of("planner")),
            new ServiceGroup("infrastructure", InfrastructureMcpService.class, List.of("infrastructure", "setup")),
            new ServiceGroup("design", DesignService.class, List.of("design")),
            new ServiceGroup("api", ApiMcpService.class, List.of("api")),
            new ServiceGroup("db", DatabaseMcpService.class, List.of("db", "database")),
            new ServiceGroup("desktop", DesktopMcpService.class, List.of("desktop")),
            new ServiceGroup("cli", TerminalFileMcpService.class, List.of("cli", "terminal", "file")),
            new ServiceGroup("properties", PropertiesMcpService.class, List.of("properties")),
            new ServiceGroup("visual", VisualMcpService.class, List.of("visual")),
            new ServiceGroup(GATEWAY_KEY, GatewayMcpService.class, List.of(GATEWAY_KEY)));
    private static final Map<String, List<String>> PRESETS = Map.of(
            "web", List.of("engine", "browser", "element"),
            "mobile", List.of("engine", "mobile", "element"),
            "api-db", List.of("api", "db"),
            "desktop", List.of("engine", "desktop"),
            "cli-file", List.of("cli"),
            "triage", List.of("doctor", "trace", "healer"),
            "authoring", List.of("capture", "planner", "coding-partner", "design",
                    "test-automation", "project", "guide"),
            "config", List.of("properties", "visual"));
    private static final Map<String, String> ALIASES = aliases();
    private static final Map<String, String> MCP_TOOL_SERVICES = mcpToolServices();
    private static final Map<String, Boolean> TOOL_READ_ONLY_HINTS = loadReadOnlyHints();
    private static final String VALID_GROUPS = validGroupSummary();

    private McpToolsets() {
    }

    /**
     * Spring property first. When that value is missing or blank, use the raw
     * {@code SHAFT_MCP_TOOLSETS} environment variable so a caller outside Boot binding
     * still honors the opt-in filter.
     */
    static String resolve(@Nullable String springProperty) {
        return resolve(springProperty, System.getenv("SHAFT_MCP_TOOLSETS"));
    }

    static String resolve(@Nullable String springProperty, @Nullable String envValue) {
        if (springProperty != null && !springProperty.isBlank()) {
            return springProperty;
        }
        return envValue == null ? "" : envValue;
    }

    static Map<String, List<ToolCallback>> groupServices(List<?> services) {
        return groupServicesForKeys(services, serviceKeys(), McpToolsets::callbacksOf);
    }

    static Map<String, List<ToolCallback>> groupServicesForKeys(
            List<?> services,
            Set<String> selectedKeys,
            Function<Object, List<ToolCallback>> callbackFactory) {
        Map<String, List<ToolCallback>> grouped = new LinkedHashMap<>();
        for (ServiceGroup group : GROUPS) {
            if (!selectedKeys.contains(group.key())) {
                continue;
            }
            Object service = serviceFor(services, group.type());
            if (service != null) {
                grouped.put(group.key(), callbackFactory.apply(service));
            }
        }
        return grouped;
    }

    static List<ToolCallback> exposeCallbacksForServiceSuppliers(
            @Nullable String springProperty,
            @Nullable String readOnlySpringProperty,
            Map<String, Supplier<?>> serviceSuppliers) {
        boolean readOnly = isReadOnlyModeEnabled(readOnlySpringProperty, System.getenv("SHAFT_MCP_READ_ONLY"))
                || isReadOnlyModeActive();
        boolean fullAdvertisement = isFullModeEnabled(null, System.getenv("SHAFT_MCP_FULL"));
        String explicitToolsCsv = System.getenv("SHAFT_MCP_TOOLS");
        String resolved = resolve(springProperty);
        Set<String> keys = keysToReflect(resolved, fullAdvertisement, explicitToolsCsv);
        List<Object> selectedServices = new ArrayList<>(keys.size());
        for (ServiceGroup group : GROUPS) {
            if (!keys.contains(group.key())) {
                continue;
            }
            Supplier<?> supplier = serviceSuppliers.get(group.key());
            if (supplier != null) {
                Object service = supplier.get();
                if (service != null) {
                    selectedServices.add(service);
                }
            }
        }
        return exposeCallbacksForServices(
                springProperty,
                fullAdvertisement,
                explicitToolsCsv,
                readOnly,
                selectedServices,
                McpToolsets::callbacksOf);
    }

    static List<ToolCallback> exposeCallbacksForServices(
            @Nullable String springProperty,
            @Nullable String readOnlySpringProperty,
            List<?> services) {
        boolean readOnly = isReadOnlyModeEnabled(readOnlySpringProperty, System.getenv("SHAFT_MCP_READ_ONLY"))
                || isReadOnlyModeActive();
        return exposeCallbacksForServices(
                springProperty,
                isFullModeEnabled(null, System.getenv("SHAFT_MCP_FULL")),
                System.getenv("SHAFT_MCP_TOOLS"),
                readOnly,
                services,
                McpToolsets::callbacksOf);
    }

    static List<ToolCallback> exposeCallbacksForServices(
            @Nullable String springProperty,
            boolean fullAdvertisement,
            @Nullable String explicitToolsCsv,
            boolean readOnlyMode,
            List<?> services,
            Function<Object, List<ToolCallback>> callbackFactory) {
        String resolved = resolve(springProperty);
        Set<String> keysToReflect = keysToReflect(resolved, fullAdvertisement, explicitToolsCsv);
        Map<String, List<ToolCallback>> grouped = groupServicesForKeys(services, keysToReflect, callbackFactory);
        return exposeCallbacks(springProperty, fullAdvertisement, explicitToolsCsv, readOnlyMode, grouped);
    }

    private static Set<String> keysToReflect(
            String resolved, boolean fullAdvertisement, @Nullable String explicitToolsCsv) {
        boolean needsAll = (explicitToolsCsv != null && !explicitToolsCsv.isBlank())
                || (fullAdvertisement && resolved.isBlank())
                || CORE12_KEY.equalsIgnoreCase(resolved.trim());
        return needsAll ? serviceKeys() : selectedServiceKeys(resolved);
    }

    private static @Nullable Object serviceFor(List<?> services, Class<?> type) {
        if (services == null) {
            return null;
        }
        for (Object service : services) {
            if (type.isInstance(service)) {
                return service;
            }
        }
        return null;
    }

    static List<ToolCallback> exposeCallbacks(
            @Nullable String springProperty, Map<String, List<ToolCallback>> grouped) {
        return exposeCallbacks(springProperty, null, grouped);
    }

    static List<ToolCallback> exposeCallbacks(
            @Nullable String springProperty,
            @Nullable String readOnlySpringProperty,
            Map<String, List<ToolCallback>> grouped) {
        boolean readOnly = isReadOnlyModeEnabled(readOnlySpringProperty, System.getenv("SHAFT_MCP_READ_ONLY"))
                || isReadOnlyModeActive();
        return exposeCallbacks(
                springProperty,
                isFullModeEnabled(null, System.getenv("SHAFT_MCP_FULL")),
                System.getenv("SHAFT_MCP_TOOLS"),
                readOnly,
                grouped);
    }

    static List<ToolCallback> exposeCallbacks(
            @Nullable String springProperty,
            boolean fullAdvertisement,
            @Nullable String explicitToolsCsv,
            boolean readOnlyMode,
            Map<String, List<ToolCallback>> grouped) {
        List<ToolCallback> selected = selectCallbacks(
                springProperty, fullAdvertisement, explicitToolsCsv, grouped);
        List<ToolCallback> wrapped = new ArrayList<>(selected.size());
        for (ToolCallback callback : selected) {
            ToolCallback stripped = new StrippedCallback(callback);
            if (!readOnlyMode) {
                wrapped.add(stripped);
            } else if ("shaft_call_tool".equals(stripped.getToolDefinition().name())) {
                wrapped.add(new ReadOnlyGatewayCallToolCallback(stripped));
            } else {
                wrapped.add(new ReadOnlyGuardedCallback(stripped));
            }
        }
        return List.copyOf(wrapped);
    }

    private static List<ToolCallback> selectCallbacks(
            @Nullable String springProperty,
            boolean fullAdvertisement,
            @Nullable String explicitToolsCsv,
            Map<String, List<ToolCallback>> grouped) {
        if (explicitToolsCsv != null && !explicitToolsCsv.isBlank()) {
            return selectExplicitToolCallbacks(explicitToolsCsv, grouped);
        }
        String resolved = resolve(springProperty);
        if (fullAdvertisement && resolved.isBlank()) {
            return collectAllCallbacks(grouped);
        }
        if (CORE12_KEY.equalsIgnoreCase(resolved.trim())) {
            return selectByToolNames(CORE12_TOOLS, grouped);
        }
        return filter(resolved, grouped);
    }

    static boolean isFullModeEnabled(@Nullable String springProperty, @Nullable String envValue) {
        return isTruthyFlag(springProperty) || isTruthyFlag(envValue);
    }

    static boolean isReadOnlyModeEnabled(@Nullable String springProperty, @Nullable String envValue) {
        return isTruthyFlag(springProperty) || isTruthyFlag(envValue);
    }

    static boolean isReadOnlyModeActive() {
        return isReadOnlyModeEnabled(
                System.getProperty("shaft.mcp.readOnly"),
                System.getenv("SHAFT_MCP_READ_ONLY"));
    }

    static boolean isToolReadOnly(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(TOOL_READ_ONLY_HINTS.get(toolName.trim().toLowerCase(Locale.ROOT)));
    }

    static Set<String> parseExplicitTools(@Nullable String toolsCsv, Set<String> validToolNames) {
        if (toolsCsv == null || toolsCsv.isBlank()) {
            return Set.of();
        }
        LinkedHashSet<String> requested = new LinkedHashSet<>();
        for (String raw : toolsCsv.split(",", -1)) {
            String name = raw.trim().toLowerCase(Locale.ROOT);
            if (name.isEmpty()) {
                continue;
            }
            if (!validToolNames.contains(name)) {
                throw new IllegalArgumentException("Unknown SHAFT_MCP_TOOLS entry: `" + name + "`"
                        + GatewayMcpService.didYouMean(name, validToolNames) + ".");
            }
            requested.add(name);
        }
        return Collections.unmodifiableSet(requested);
    }

    private static List<ToolCallback> selectExplicitToolCallbacks(
            String toolsCsv, Map<String, List<ToolCallback>> grouped) {
        Set<String> validNames = new LinkedHashSet<>(MCP_TOOL_SERVICES.keySet());
        for (List<ToolCallback> list : grouped.values()) {
            for (ToolCallback cb : list) {
                validNames.add(cb.getToolDefinition().name());
            }
        }
        Set<String> allowed = parseExplicitTools(toolsCsv, validNames);
        return selectByToolNames(allowed, grouped);
    }

    private static List<ToolCallback> selectByToolNames(
            Set<String> allowedNames, Map<String, List<ToolCallback>> grouped) {
        List<ToolCallback> out = new ArrayList<>();
        for (ServiceGroup group : GROUPS) {
            List<ToolCallback> tools = grouped.get(group.key());
            if (tools == null) {
                continue;
            }
            for (ToolCallback cb : tools) {
                if (allowedNames.contains(cb.getToolDefinition().name())) {
                    out.add(cb);
                }
            }
        }
        return List.copyOf(out);
    }

    private static List<ToolCallback> collectAllCallbacks(Map<String, List<ToolCallback>> grouped) {
        List<ToolCallback> out = new ArrayList<>();
        for (ServiceGroup group : GROUPS) {
            List<ToolCallback> tools = grouped.get(group.key());
            if (tools != null) {
                out.addAll(tools);
            }
        }
        return List.copyOf(out);
    }

    private static boolean isTruthyFlag(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return "1".equals(normalized) || "true".equals(normalized) || "yes".equals(normalized);
    }

    static <T> List<T> filter(@Nullable String selector, Map<String, List<T>> toolsByService) {
        Set<String> selected = selectedServiceKeys(selector);
        List<T> result = new ArrayList<>();
        for (ServiceGroup group : GROUPS) {
            if (!selected.contains(group.key())) {
                continue;
            }
            List<T> tools = toolsByService.get(group.key());
            if (tools != null) {
                result.addAll(tools);
            }
        }
        return List.copyOf(result);
    }

    static Object exposeToolSpecs(@Nullable String springProperty, List<?> specs) {
        return exposeToolSpecs(springProperty, null, specs);
    }

    static Object exposeToolSpecs(
            @Nullable String springProperty, @Nullable String readOnlySpringProperty, List<?> specs) {
        boolean readOnly = isReadOnlyModeEnabled(readOnlySpringProperty, System.getenv("SHAFT_MCP_READ_ONLY"))
                || isReadOnlyModeActive();
        return exposeToolSpecs(
                springProperty,
                isFullModeEnabled(null, System.getenv("SHAFT_MCP_FULL")),
                System.getenv("SHAFT_MCP_TOOLS"),
                readOnly,
                specs);
    }

    static Object exposeToolSpecs(
            @Nullable String springProperty,
            boolean fullAdvertisement,
            @Nullable String explicitToolsCsv,
            boolean readOnlyMode,
            List<?> specs) {
        List<McpServerFeatures.SyncToolSpecification> typed = new ArrayList<>();
        for (Object spec : specs) {
            if (!(spec instanceof McpServerFeatures.SyncToolSpecification sync)) {
                return specs;
            }
            typed.add(sync);
        }
        List<McpServerFeatures.SyncToolSpecification> filtered = filterToolSpecs(
                resolve(springProperty), fullAdvertisement, explicitToolsCsv, typed);
        if (!readOnlyMode) {
            return filtered;
        }
        return filtered.stream().map(McpToolsets::guardReadOnlySpec).toList();
    }

    static List<ToolView> views(List<ToolCallback> callbacks, List<?> specs) {
        List<ToolView> views = new ArrayList<>();
        for (ToolCallback callback : callbacks) {
            ToolDefinition definition = callback.getToolDefinition();
            views.add(new ToolView(definition.name(), definition.description(), definition.inputSchema()));
        }
        for (Object spec : specs) {
            if (spec instanceof McpServerFeatures.SyncToolSpecification sync) {
                McpSchema.Tool tool = sync.tool();
                views.add(new ToolView(tool.name(), tool.description(), MAPPER.writeValueAsString(tool.inputSchema())));
            }
        }
        return views;
    }

    static int compactToolsListBytes(List<ToolView> tools) {
        ObjectNode root = MAPPER.createObjectNode();
        ArrayNode array = root.putArray("tools");
        List<ToolView> sorted = new ArrayList<>(tools);
        sorted.sort(Comparator.comparing(ToolView::name));
        for (ToolView tool : sorted) {
            ObjectNode entry = array.addObject();
            entry.put("name", tool.name());
            entry.put("description", tool.description() == null ? "" : tool.description());
            entry.set("inputSchema", readSchema(tool.inputSchema()));
        }
        return MAPPER.writeValueAsString(root).getBytes(StandardCharsets.UTF_8).length;
    }

    static String stripSchemaJson(String schemaJson) {
        JsonNode node = MAPPER.readTree(schemaJson);
        if (node instanceof ObjectNode object) {
            object.remove("$schema");
            return MAPPER.writeValueAsString(object);
        }
        return schemaJson;
    }

    static String validGroupNames() {
        return VALID_GROUPS;
    }

    private static List<McpServerFeatures.SyncToolSpecification> filterToolSpecs(
            @Nullable String selector,
            boolean fullAdvertisement,
            @Nullable String explicitToolsCsv,
            List<McpServerFeatures.SyncToolSpecification> specs) {
        if (explicitToolsCsv != null && !explicitToolsCsv.isBlank()) {
            Set<String> requested = parseRequestedNamesLenient(explicitToolsCsv);
            return stripMatchingSpecs(specs, requested);
        }
        if (fullAdvertisement && (selector == null || selector.isBlank())) {
            return specs.stream().map(McpToolsets::stripSchema).toList();
        }
        if (selector != null && CORE12_KEY.equalsIgnoreCase(selector.trim())) {
            return stripMatchingSpecs(specs, CORE12_TOOLS);
        }
        return filterSpecsByServiceKeys(selectedServiceKeys(selector), specs);
    }

    private static List<McpServerFeatures.SyncToolSpecification> stripMatchingSpecs(
            List<McpServerFeatures.SyncToolSpecification> specs, Set<String> names) {
        return specs.stream()
                .filter(spec -> names.contains(spec.tool().name()))
                .map(McpToolsets::stripSchema)
                .toList();
    }

    private static List<McpServerFeatures.SyncToolSpecification> filterSpecsByServiceKeys(
            Set<String> selected, List<McpServerFeatures.SyncToolSpecification> specs) {
        boolean everyService = selected.containsAll(defaultServiceKeys());
        List<McpServerFeatures.SyncToolSpecification> exposed = new ArrayList<>();
        for (McpServerFeatures.SyncToolSpecification spec : specs) {
            String service = MCP_TOOL_SERVICES.get(spec.tool().name());
            boolean include = service == null ? everyService : selected.contains(service);
            if (include) {
                exposed.add(stripSchema(spec));
            }
        }
        return List.copyOf(exposed);
    }

    private static Set<String> parseRequestedNamesLenient(String csv) {
        Set<String> names = new LinkedHashSet<>();
        for (String raw : csv.split(",", -1)) {
            String trimmed = raw.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                names.add(trimmed);
            }
        }
        return names;
    }

    private static McpServerFeatures.SyncToolSpecification guardReadOnlySpec(
            McpServerFeatures.SyncToolSpecification spec) {
        String name = spec.tool().name();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(spec.tool())
                .callHandler((exchange, request) -> {
                    if (!isToolReadOnly(name)) {
                        return McpSchema.CallToolResult.builder()
                                .addTextContent(readOnlyRefusalJson(name))
                                .isError(true)
                                .build();
                    }
                    return spec.callHandler().apply(exchange, request);
                })
                .build();
    }

    static String readOnlyRefusalJson(String toolName) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("status", "failed");
        ObjectNode err = root.putObject("error");
        err.put("kind", "policy");
        err.put("reason", "read_only_mutation_refused");
        err.put("tool", toolName);
        return MAPPER.writeValueAsString(root);
    }

    private static Map<String, Boolean> loadReadOnlyHints() {
        Map<String, Boolean> hints = new LinkedHashMap<>();
        try (InputStream in = McpToolsets.class.getResourceAsStream(TOOL_INDEX_RESOURCE)) {
            if (in != null) {
                JsonNode root = MAPPER.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                for (JsonNode tool : root.path("tools")) {
                    String name = tool.path("name").asText("");
                    if (!name.isBlank()) {
                        hints.put(name.trim().toLowerCase(Locale.ROOT),
                                tool.path("annotations").path("readOnlyHint").asBoolean(false));
                    }
                }
            }
        } catch (IOException ignored) {
            // Fail closed: missing index leaves hints empty so read-only mode blocks mutations.
        }
        return Map.copyOf(hints);
    }

    private static Set<String> selectedServiceKeys(@Nullable String selector) {
        if (selector == null || selector.isBlank()) {
            return Set.of(GATEWAY_KEY);
        }
        LinkedHashSet<String> selected = new LinkedHashSet<>();
        List<String> unknown = new ArrayList<>();
        for (String part : selector.split(",", -1)) {
            String entry = part.trim().toLowerCase(Locale.ROOT);
            if (!entry.isEmpty()) {
                resolveSelectorEntry(entry, selected, unknown);
            }
        }
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("Unknown SHAFT_MCP_TOOLSETS group(s): "
                    + String.join(", ", unknown) + ". Valid groups: " + VALID_GROUPS);
        }
        return selected.isEmpty() ? Set.of(GATEWAY_KEY) : selected;
    }

    private static void resolveSelectorEntry(
            String entry, Set<String> selected, List<String> unknown) {
        if ("all".equals(entry) || "*".equals(entry)) {
            selected.addAll(defaultServiceKeys());
            return;
        }
        List<String> presetGroups = PRESETS.get(entry);
        if (presetGroups != null) {
            selected.addAll(presetGroups);
            return;
        }
        String key = ALIASES.get(entry);
        if (key == null) {
            unknown.add(entry);
        } else {
            selected.add(key);
        }
    }

    static Map<String, Class<?>> registeredServiceTypes() {
        Map<String, Class<?>> types = new LinkedHashMap<>();
        for (ServiceGroup group : GROUPS) {
            types.put(group.key(), group.type());
        }
        return Map.copyOf(types);
    }

    static Map<String, List<String>> presetDefinitions() {
        return PRESETS;
    }

    private static String validGroupSummary() {
        TreeMap<String, String> all = new TreeMap<>(ALIASES);
        PRESETS.keySet().forEach(p -> all.put(p, p));
        all.put("all", "all");
        all.put("*", "*");
        return String.join(", ", all.keySet());
    }

    private static Set<String> defaultServiceKeys() {
        LinkedHashSet<String> keys = new LinkedHashSet<>(serviceKeys());
        keys.remove(GATEWAY_KEY);
        return keys;
    }

    private static Set<String> serviceKeys() {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (ServiceGroup group : GROUPS) {
            keys.add(group.key());
        }
        return keys;
    }

    private static Map<String, String> aliases() {
        Map<String, String> aliases = new LinkedHashMap<>();
        for (ServiceGroup group : GROUPS) {
            for (String alias : group.aliases()) {
                aliases.put(alias, group.key());
            }
        }
        return Map.copyOf(aliases);
    }

    private static Map<String, String> mcpToolServices() {
        Map<String, String> services = new LinkedHashMap<>();
        for (ServiceGroup group : GROUPS) {
            for (Method method : group.type().getDeclaredMethods()) {
                McpTool mcpTool = method.getAnnotation(McpTool.class);
                if (mcpTool != null && !mcpTool.name().isBlank()) {
                    services.put(mcpTool.name(), group.key());
                }
            }
        }
        return Map.copyOf(services);
    }

    private static List<ToolCallback> callbacksOf(Object service) {
        return List.of(ToolCallbacks.from(service));
    }

    private static McpServerFeatures.SyncToolSpecification stripSchema(
            McpServerFeatures.SyncToolSpecification spec) {
        McpSchema.Tool tool = spec.tool();
        Map<String, Object> schema = new LinkedHashMap<>(tool.inputSchema());
        schema.remove("$schema");
        McpSchema.Tool.Builder builder = McpSchema.Tool.builder(tool.name(), schema);
        applyToolMetadata(builder, tool);
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(builder.build())
                .callHandler(spec.callHandler())
                .build();
    }

    private static void applyToolMetadata(McpSchema.Tool.Builder builder, McpSchema.Tool tool) {
        if (tool.title() != null) {
            builder.title(tool.title());
        }
        if (tool.description() != null) {
            builder.description(tool.description());
        }
        if (tool.outputSchema() != null) {
            builder.outputSchema(tool.outputSchema());
        }
        if (tool.annotations() != null) {
            builder.annotations(tool.annotations());
        }
        if (tool.meta() != null) {
            builder.meta(tool.meta());
        }
        if (tool.icons() != null) {
            builder.icons(tool.icons());
        }
    }

    private static JsonNode readSchema(String schemaJson) {
        JsonNode node = MAPPER.readTree(stripSchemaJson(schemaJson));
        return node == null ? MAPPER.createObjectNode() : node;
    }

    record ToolView(String name, @Nullable String description, String inputSchema) {
    }

    private record ServiceGroup(String key, Class<?> type, List<String> aliases) {
    }

    private static final class StrippedCallback implements ToolCallback {
        private final ToolCallback delegate;
        private final ToolDefinition definition;

        private StrippedCallback(ToolCallback delegate) {
            this.delegate = delegate;
            ToolDefinition original = delegate.getToolDefinition();
            this.definition = DefaultToolDefinition.builder()
                    .name(original.name())
                    .description(original.description())
                    .inputSchema(stripSchemaJson(original.inputSchema()))
                    .build();
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return definition;
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return delegate.getToolMetadata();
        }

        @Override
        public String call(String toolInput) {
            return delegate.call(toolInput);
        }

        @Override
        public String call(String toolInput, @Nullable ToolContext toolContext) {
            return delegate.call(toolInput, toolContext);
        }
    }

    private static final class ReadOnlyGuardedCallback implements ToolCallback {
        private final ToolCallback delegate;

        private ReadOnlyGuardedCallback(ToolCallback delegate) {
            this.delegate = delegate;
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return delegate.getToolMetadata();
        }

        @Override
        public String call(String toolInput) {
            String name = delegate.getToolDefinition().name();
            if (!isToolReadOnly(name)) {
                return readOnlyRefusalJson(name);
            }
            return delegate.call(toolInput);
        }

        @Override
        public String call(String toolInput, @Nullable ToolContext toolContext) {
            String name = delegate.getToolDefinition().name();
            if (!isToolReadOnly(name)) {
                return readOnlyRefusalJson(name);
            }
            return delegate.call(toolInput, toolContext);
        }
    }

    private static final class ReadOnlyGatewayCallToolCallback implements ToolCallback {
        private final ToolCallback delegate;

        private ReadOnlyGatewayCallToolCallback(ToolCallback delegate) {
            this.delegate = delegate;
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return delegate.getToolMetadata();
        }

        @Override
        public String call(String toolInput) {
            String refusal = checkInnerTarget(toolInput);
            return refusal != null ? refusal : delegate.call(toolInput);
        }

        @Override
        public String call(String toolInput, @Nullable ToolContext toolContext) {
            String refusal = checkInnerTarget(toolInput);
            return refusal != null ? refusal : delegate.call(toolInput, toolContext);
        }

        private static @Nullable String checkInnerTarget(@Nullable String toolInput) {
            if (toolInput == null || toolInput.isBlank()) {
                return readOnlyRefusalJson("shaft_call_tool");
            }
            try {
                JsonNode root = MAPPER.readTree(toolInput);
                JsonNode nameNode = root.path("name");
                if (!nameNode.isString()) {
                    return readOnlyRefusalJson("shaft_call_tool");
                }
                String inner = nameNode.asText("").trim().toLowerCase(Locale.ROOT);
                if (inner.isEmpty() || "shaft_call_tool".equals(inner) || !isToolReadOnly(inner)) {
                    return readOnlyRefusalJson(inner.isEmpty() ? "shaft_call_tool" : inner);
                }
                return null;
            } catch (RuntimeException ignored) {
                return readOnlyRefusalJson("shaft_call_tool");
            }
        }
    }
}
