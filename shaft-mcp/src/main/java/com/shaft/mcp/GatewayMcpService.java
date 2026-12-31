package com.shaft.mcp;


import com.shaft.mcp.guard.McpSessionStuckDetector;
import com.shaft.mcp.guard.ObservationTaintTagger;
import com.shaft.mcp.toolset.ComposableMcpToolset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * 4-tool lazy MCP gateway exposed when {@code SHAFT_MCP_TOOLSETS=gateway} (#8340).
 * Keeps {@code tools/list} under 2,048 bytes and avoids mid-session schema mutations.
 */
@Service
public final class GatewayMcpService {
    private static final String TOOL_INDEX_RESOURCE = "/META-INF/shaft-mcp/tool-index.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> GATEWAY_TOOL_NAMES = Set.of(
            "shaft_list_toolsets", "shaft_find_tools", "shaft_describe_tool", "shaft_call_tool");

    @Autowired(required = false)
    private @Nullable ApplicationContext applicationContext;

    private static final int MAX_STUCK_SESSIONS = 1_024;
    private final @Nullable List<Object> explicitServices;
    private final BooleanSupplier readOnlyMode;
    private final Set<String> stageAllowedTools;
    private final Map<String, McpSessionStuckDetector> stuckBySession = Collections.synchronizedMap(
            new LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, McpSessionStuckDetector> eldest) {
                    return size() > MAX_STUCK_SESSIONS;
                }
            });
    private volatile @Nullable Map<String, ToolCallback> cachedCallbacks;
    private final Map<String, ToolCallback> lazyCallbacks = new ConcurrentHashMap<>();
    private final Set<Class<?>> resolvedServiceTypes = ConcurrentHashMap.newKeySet();
    private volatile @Nullable CaptureService cachedCaptureService;
    private volatile @Nullable Map<String, JsonNode> cachedIndexByName;

    /** Creates the Spring-managed gateway service resolving domain beans lazily on dispatch. */
    public GatewayMcpService() {
        this.explicitServices = null;
        this.readOnlyMode = McpToolsets::isReadOnlyModeActive;
        this.stageAllowedTools = parseStageAllowedTools();
    }

    /** Creates an isolated gateway instance backed by explicit domain service instances for tests. */
    GatewayMcpService(@Nullable List<Object> targetServices) {
        this(targetServices, McpToolsets::isReadOnlyModeActive, Set.of());
    }

    GatewayMcpService(@Nullable List<Object> targetServices, BooleanSupplier readOnlyMode) {
        this(targetServices, readOnlyMode, Set.of());
    }

    GatewayMcpService(
            @Nullable List<Object> targetServices,
            BooleanSupplier readOnlyMode,
            @Nullable Set<String> stageAllowedTools) {
        this.explicitServices = targetServices == null ? List.of() : List.copyOf(targetServices);
        this.readOnlyMode = readOnlyMode;
        this.stageAllowedTools = normalizeStageTools(stageAllowedTools);
    }

    /** Lists registered domain toolsets, counts, and presets without loading tool schemas. */
    @Tool(name = "shaft_list_toolsets", description = "Lists SHAFT MCP toolsets, counts, and presets.")
    public Map<String, Object> listToolsets() {
        Set<String> activeStage = activeStageAllowedTools();
        Map<String, JsonNode> byName = filterByStage(toolIndexByName(), activeStage);
        Map<String, Integer> serviceCounts = new LinkedHashMap<>();
        for (JsonNode entry : byName.values()) {
            String svc = entry.path("service").asText("");
            if (!svc.isBlank() && !"GatewayMcpService".equals(svc)) {
                serviceCounts.merge(svc, 1, Integer::sum);
            }
        }
        List<Map<String, Object>> toolsets = new ArrayList<>();
        for (Map.Entry<String, Class<?>> entry : McpToolsets.registeredServiceTypes().entrySet()) {
            if ("gateway".equals(entry.getKey())) {
                continue;
            }
            String className = entry.getValue().getSimpleName();
            int count = serviceCounts.getOrDefault(className, 0);
            if (!activeStage.isEmpty() && count == 0) {
                continue;
            }
            toolsets.add(Map.of(
                    "toolset", entry.getKey(),
                    "service", className,
                    "toolCount", count));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schemaVersion", "1.0");
        out.put("totalDomainTools", byName.values().stream()
                .filter(n -> !"GatewayMcpService".equals(n.path("service").asText("")))
                .count());
        out.put("toolsManifestSha256", computeToolsManifestSha256(byName));
        out.put("presets", McpToolsets.presetDefinitions());
        out.put("toolsets", toolsets);
        return out;
    }

    /** Searches domain tools by keyword, service group, or preset via {@link McpToolCatalogSearch}. */
    public Map<String, Object> findTools(
            @Nullable String query,
            @Nullable String toolset,
            @Nullable Integer limit) {
        return findTools(query, toolset, limit, null);
    }

    /** Searches domain tools by keyword, service group, or preset with optional cursor pagination. */
    @Tool(name = "shaft_find_tools", description = "Finds SHAFT MCP tools by query or toolset.")
    public Map<String, Object> findTools(
            @ToolParam(required = false, description = "Search query") @Nullable String query,
            @ToolParam(required = false, description = "Optional toolset") @Nullable String toolset,
            @ToolParam(required = false, description = "Max results") @Nullable Integer limit,
            @ToolParam(required = false, description = "Next page cursor") @Nullable String cursor) {
        int bounded = limit == null ? 10 : Math.max(1, Math.min(limit, 50));
        return McpToolCatalogSearch.searchPage(query, toolset, bounded, cursor, activeStageAllowedTools());
    }

    /** Returns parameter schema, description, and CLI syntax for a single tool name. */
    @Tool(name = "shaft_describe_tool", description = "Describes parameters and CLI form for one tool.")
    public Map<String, Object> describeTool(
            @ToolParam(description = "Exact tool name") String name) {
        String target = requireToolName(name);
        Set<String> activeStage = activeStageAllowedTools();
        if (!activeStage.isEmpty()) {
            StreamableHttpPingCoordinator.requireAllowedStageTool(target, activeStage);
        }
        JsonNode entry = toolIndexByName().get(target);
        if (entry == null) {
            throw new IllegalArgumentException("Unknown SHAFT MCP tool: `" + target + "`" + didYouMean(target, toolIndexByName().keySet()) + ".");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> converted = MAPPER.convertValue(entry, Map.class);
        return converted == null ? Map.of() : converted;
    }

    /** Validates arguments against tool-index metadata and dispatches to the registered service method. */
    @Tool(name = "shaft_call_tool", description = "Validates args and runs any SHAFT MCP tool.")
    public Object callTool(
            @ToolParam(description = "Exact tool name") String name,
            @ToolParam(required = false, description = "Tool argument map") @Nullable Map<String, Object> arguments) {
        String target = requireToolName(name);
        if (GATEWAY_TOOL_NAMES.contains(target)) {
            throw new IllegalArgumentException("Gateway tools cannot invoke `" + target + "` recursively.");
        }
        Set<String> activeStage = activeStageAllowedTools();
        if (!activeStage.isEmpty()) {
            StreamableHttpPingCoordinator.requireAllowedStageTool(target, activeStage);
        }
        if (readOnlyMode.getAsBoolean() && !McpToolsets.isToolReadOnly(target)) {
            return Map.of(
                    "status", "failed",
                    "error", Map.of(
                            "kind", "policy",
                            "reason", "read_only_mutation_refused",
                            "tool", target));
        }
        Map<String, Object> safeArgs = arguments == null ? Collections.emptyMap() : arguments;
        validateArguments(target, safeArgs);
        if ("capture_generate_replay".equals(target)) {
            return applySessionGuards(target, safeArgs, dispatchCaptureReplay(safeArgs));
        }
        ToolCallback callback = resolveCallbackForTool(target);
        if (callback == null) {
            throw new IllegalArgumentException("No active handler registered for tool `" + target + "`.");
        }
        Object result = dispatchCallback(target, callback, safeArgs);
        return applySessionGuards(target, safeArgs, result);
    }

    void resetStuckDetector() {
        McpSessionStuckDetector detector = stuckBySession.get(McpSessionRegistry.currentSessionId());
        if (detector != null) {
            detector.reset();
        }
    }

    private McpSessionStuckDetector sessionStuckDetector() {
        String sessionKey = McpSessionRegistry.currentSessionId();
        synchronized (stuckBySession) {
            return stuckBySession.computeIfAbsent(sessionKey, k -> new McpSessionStuckDetector());
        }
    }

    private Object applySessionGuards(String target, Map<String, Object> safeArgs, Object result) {
        if (isInteractiveLoopAction(target)) {
            String argsDigest = shortSha256(String.valueOf(safeArgs));
            String resultDigest = shortSha256(String.valueOf(result));
            if (sessionStuckDetector().recordAndCheckStuck(
                    new McpSessionStuckDetector.StepSignature(target, argsDigest, resultDigest))) {
                return Map.of(
                        "status", "failed",
                        "error", Map.of(
                                "kind", "loop_breaker",
                                "reason", "stuck_oscillation_detected",
                                "tool", target));
            }
        }
        return annotateTaintIfMatched(result);
    }

    private static boolean isInteractiveLoopAction(String toolName) {
        return toolName.startsWith("element_")
                || toolName.equals("browser_navigate")
                || toolName.startsWith("mobile_click")
                || toolName.startsWith("mobile_tap")
                || toolName.startsWith("desktop_click");
    }

    private static Object annotateTaintIfMatched(Object result) {
        if (result == null) {
            return Map.of();
        }
        ObservationTaintTagger.TaintAnnotation taint = ObservationTaintTagger.tag(String.valueOf(result));
        if (taint.atrMatches().isEmpty()) {
            return result;
        }
        Map<String, Object> taintBlock = Map.of(
                "untrustedSource", taint.untrustedSource(),
                "atrMatches", taint.atrMatches());
        if (result instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> copy.put(String.valueOf(k), v));
            copy.put("_observationTaint", taintBlock);
            return copy;
        }
        return Map.of("result", result, "_observationTaint", taintBlock);
    }

    private static Map<String, JsonNode> filterByStage(Map<String, JsonNode> byName, Set<String> activeStage) {
        if (activeStage.isEmpty()) {
            return byName;
        }
        Map<String, JsonNode> filtered = new LinkedHashMap<>();
        byName.forEach((k, v) -> {
            if (activeStage.contains(k.toLowerCase(Locale.ROOT))) {
                filtered.put(k, v);
            }
        });
        return filtered;
    }

    private static Set<String> normalizeStageTools(@Nullable Set<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String name : raw) {
            if (name != null && !name.isBlank()) {
                normalized.add(name.trim().toLowerCase(Locale.ROOT));
            }
        }
        return Set.copyOf(normalized);
    }

    private Set<String> activeStageAllowedTools() {
        return stageAllowedTools.isEmpty() ? parseStageAllowedTools() : stageAllowedTools;
    }

    private static Set<String> parseStageAllowedTools() {
        String raw = System.getProperty("shaft.mcp.stageTools");
        if (raw == null || raw.isBlank()) {
            raw = System.getenv("SHAFT_MCP_STAGE_TOOLS");
        }
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> allowed = new LinkedHashSet<>();
        for (String token : raw.split(",", -1)) {
            String trimmed = token.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                allowed.add(trimmed);
            }
        }
        return Set.copyOf(allowed);
    }

    private static String computeToolsManifestSha256(Map<String, JsonNode> byName) {
        ComposableMcpToolset domainToolset = ComposableMcpToolset.of(byName)
                .filtered(name -> {
                    JsonNode entry = byName.get(name);
                    return entry != null && !"GatewayMcpService".equals(entry.path("service").asText(""));
                });
        List<ToolManifestDigest.ToolEntry> entries = new ArrayList<>();
        for (String name : domainToolset.names()) {
            JsonNode node = byName.get(name);
            if (node != null) {
                entries.add(new ToolManifestDigest.ToolEntry(
                        name, node.path("description").asText(""), node.path("params").toString()));
            }
        }
        return ToolManifestDigest.sha256(entries);
    }

    private static String shortSha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8))).substring(0, 16);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static Object dispatchCallback(
            String target, ToolCallback callback, Map<String, Object> safeArgs) {
        try {
            String argsJson = MAPPER.writeValueAsString(safeArgs);
            return parseCallbackResponse(target, callback.call(argsJson));
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Gateway dispatch failed for `" + target + "`: " + ex.getMessage(), ex);
        }
    }

    private static Object parseCallbackResponse(String target, @Nullable String rawResult) throws Exception {
        if (rawResult == null || rawResult.isBlank()) {
            return Map.of("tool", target, "status", "ok");
        }
        String trimmed = rawResult.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            Object parsed = MAPPER.readValue(trimmed, Object.class);
            return parsed == null ? Map.of("tool", target, "status", "ok") : parsed;
        }
        return Map.of("tool", target, "result", rawResult);
    }

    private Object dispatchCaptureReplay(Map<String, Object> args) {
        CaptureService cs = resolveCaptureService();
        if (cs == null) {
            throw new IllegalStateException("CaptureService bean is unavailable for `capture_generate_replay`.");
        }
        String sessionPath = asBlankableText(args.get("sessionPath"));
        String outputDirectory = asBlankableText(args.get("outputDirectory"));
        String packageName = asBlankableText(args.get("packageName"));
        String className = asBlankableText(args.get("className"));
        String driverVariableName = asBlankableText(args.get("driverVariableName"));
        String backend = asBlankableText(args.get("backend"));
        boolean overwrite = asBoolean(args.get("overwrite"));
        boolean replay = asBoolean(args.get("replay"));
        boolean useAi = asBoolean(args.get("useAi"));
        boolean allowLocalAi = asBoolean(args.get("allowLocalAi"));
        boolean allowRemoteAi = asBoolean(args.get("allowRemoteAi"));
        boolean emitPageObject = asBoolean(args.get("emitPageObject"));
        String pagesPackage = asBlankableText(args.get("pagesPackage"));
        String targetSource = asBlankableText(args.get("targetSource"));
        String insertAfter = asBlankableText(args.get("insertAfter"));
        if (backend.isBlank() && !emitPageObject && pagesPackage.isBlank() && targetSource.isBlank() && insertAfter.isBlank()) {
            return cs.generateReplay(sessionPath, outputDirectory, packageName, className,
                    overwrite, replay, useAi, allowLocalAi, allowRemoteAi, driverVariableName);
        }
        McpSyncServerExchange exchange = null;
        return cs.generateReplay(sessionPath, outputDirectory, packageName, className,
                overwrite, replay, useAi, allowLocalAi, allowRemoteAi, driverVariableName,
                backend, emitPageObject, pagesPackage, targetSource, insertAfter, "", exchange);
    }

    private void validateArguments(String toolName, Map<String, Object> safeArgs) {
        ToolCallback live = resolveCallbackForTool(toolName);
        JsonNode meta = toolIndexByName().get(toolName);
        if (meta == null && live == null && !"capture_generate_replay".equals(toolName)) {
            throw new IllegalArgumentException("Unknown SHAFT MCP tool: `" + toolName + "`"
                    + didYouMean(toolName, toolIndexByName().keySet()) + ".");
        }
        Map<String, String> types = new LinkedHashMap<>();
        Set<String> required = new LinkedHashSet<>();
        collectRules(toolName, meta, live, types, required);
        if (types.isEmpty() && meta == null) {
            return;
        }
        checkUnknownKeys(toolName, safeArgs, types.keySet());
        checkRequiredAndTypes(toolName, safeArgs, types, required);
    }

    private static void collectRules(
            String toolName, @Nullable JsonNode meta, @Nullable ToolCallback live,
            Map<String, String> types, Set<String> required) {
        if (meta != null) {
            for (JsonNode p : meta.path("params")) {
                String n = p.path("name").asText("");
                if (!n.isBlank()) {
                    types.put(n, p.path("type").asText(""));
                    if (p.path("required").asBoolean(false)) {
                        required.add(n);
                    }
                }
            }
        }
        if (live != null) {
            JsonNode schema = MAPPER.readTree(live.getToolDefinition().inputSchema());
            required.clear();
            schema.path("required").forEach(r -> required.add(r.asText("")));
            schema.path("properties").properties().forEach(e -> types.put(e.getKey(), e.getValue().path("type").asText("")));
        }
        if ("capture_generate_replay".equals(toolName)) {
            types.putIfAbsent("emitPageObject", "boolean");
            types.putIfAbsent("pagesPackage", "string");
            types.putIfAbsent("targetSource", "string");
            types.putIfAbsent("insertAfter", "string");
        }
    }

    private static void checkUnknownKeys(String toolName, Map<String, Object> safeArgs, Set<String> allowed) {
        List<String> unknown = safeArgs.keySet().stream().filter(k -> !allowed.contains(k)).sorted()
                .map(k -> k + didYouMean(k, allowed)).toList();
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("Unknown parameter(s) for `" + toolName + "`: " + String.join(", ", unknown));
        }
    }

    private static void checkRequiredAndTypes(
            String toolName, Map<String, Object> safeArgs, Map<String, String> types, Set<String> required) {
        List<String> missing = new ArrayList<>();
        for (Map.Entry<String, String> e : types.entrySet()) {
            String k = e.getKey();
            Object v = safeArgs.get(k);
            if (required.contains(k) && (!safeArgs.containsKey(k) || v == null || (v instanceof String s && s.isBlank()))) {
                missing.add(k);
            } else if (v != null && !e.getValue().isBlank() && !matchesType(e.getValue(), v)) {
                throw new IllegalArgumentException("Invalid type for `" + k + "` on `" + toolName
                        + "`: expected " + e.getValue() + " got " + v.getClass().getSimpleName());
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Missing or blank required parameter(s) for `" + toolName + "`: " + String.join(", ", missing));
        }
    }

    private static boolean matchesType(String expected, Object v) {
        return switch (expected.toLowerCase(Locale.ROOT)) {
            case "string" -> v instanceof String;
            case "boolean" -> v instanceof Boolean;
            case "integer" -> isIntegralValue(v);
            case "number" -> isFiniteNumber(v);
            case "array" -> v instanceof Collection<?> || v.getClass().isArray();
            case "object" -> v instanceof Map<?, ?>;
            default -> true;
        };
    }

    private static boolean isIntegralValue(Object v) {
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) {
            return true;
        }
        return v instanceof Number n && Double.isFinite(n.doubleValue())
                && n.doubleValue() == Math.rint(n.doubleValue());
    }

    private static boolean isFiniteNumber(Object v) {
        return v instanceof Number n && Double.isFinite(n.doubleValue());
    }

    static String didYouMean(String input, Collection<String> candidates) {
        String needle = input.toLowerCase(Locale.ROOT);
        int maxDist = Math.max(2, needle.length() / 2);
        String best = null;
        int bestDist = maxDist + 1;
        for (String c : candidates) {
            int d = levenshtein(needle, c.toLowerCase(Locale.ROOT));
            if (d < bestDist) {
                bestDist = d;
                best = c;
            }
        }
        return best == null ? "" : " (didYouMean: `" + best + "`)";
    }

    static int levenshtein(String a, String b) {
        int[] dp = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            dp[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            int prev = dp[0];
            dp[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int tmp = dp[j];
                dp[j] = Math.min(Math.min(dp[j] + 1, dp[j - 1] + 1), prev + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                prev = tmp;
            }
        }
        return dp[b.length()];
    }

    private @Nullable ToolCallback resolveCallbackForTool(String target) {
        if (explicitServices != null) {
            return callbackMap().get(target);
        }
        ToolCallback cached = lazyCallbacks.get(target);
        if (cached != null) {
            return cached;
        }
        Class<?> targetType = resolveServiceTypeForTool(target);
        if (targetType != null) {
            registerLazyService(targetType);
            return lazyCallbacks.get(target);
        }
        return toolIndexByName().isEmpty() ? callbackMap().get(target) : null;
    }

    private @Nullable Class<?> resolveServiceTypeForTool(String target) {
        JsonNode meta = toolIndexByName().get(target);
        if (meta == null) {
            return null;
        }
        String serviceName = meta.path("service").asText("");
        for (Map.Entry<String, Class<?>> entry : McpToolsets.registeredServiceTypes().entrySet()) {
            if (!"gateway".equals(entry.getKey()) && entry.getValue().getSimpleName().equals(serviceName)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private synchronized void registerLazyService(Class<?> serviceType) {
        if (resolvedServiceTypes.contains(serviceType)) {
            return;
        }
        ApplicationContext ctx = applicationContext;
        if (ctx == null) {
            return;
        }
        try {
            Object service = ctx.getBean(serviceType);
            registerServiceCallbacks(service, lazyCallbacks);
            resolvedServiceTypes.add(serviceType);
        } catch (NoSuchBeanDefinitionException ignored) {
            // Skip optional/unregistered beans in sliced test contexts.
            resolvedServiceTypes.add(serviceType);
        }
    }

    private @Nullable CaptureService resolveCaptureService() {
        CaptureService current = cachedCaptureService;
        if (current != null) {
            return current;
        }
        if (explicitServices != null) {
            ensureCallbackCache();
            return cachedCaptureService;
        }
        registerLazyService(CaptureService.class);
        return cachedCaptureService;
    }

    private void registerServiceCallbacks(Object service, Map<String, ToolCallback> target) {
        if (service instanceof GatewayMcpService) {
            return;
        }
        if (service instanceof CaptureService cs
                && service.getClass().isAnonymousClass()
                && java.util.Arrays.stream(service.getClass().getDeclaredMethods())
                        .noneMatch(m -> m.isAnnotationPresent(Tool.class))) {
            cachedCaptureService = cs;
            return;
        }
        for (ToolCallback cb : ToolCallbacks.from(service)) {
            target.put(cb.getToolDefinition().name(), cb);
        }
        if (service instanceof CaptureService cs) {
            cachedCaptureService = cs;
        }
    }

    private Map<String, ToolCallback> callbackMap() {
        Map<String, ToolCallback> current = cachedCallbacks;
        if (current != null) {
            return current;
        }
        return ensureCallbackCache();
    }

    private synchronized Map<String, ToolCallback> ensureCallbackCache() {
        Map<String, ToolCallback> current = cachedCallbacks;
        if (current != null) {
            return current;
        }
        Map<String, ToolCallback> map = new LinkedHashMap<>();
        for (Object service : resolveTargetServices()) {
            registerServiceCallbacks(service, map);
        }
        Map<String, ToolCallback> frozen = Collections.unmodifiableMap(map);
        cachedCallbacks = frozen;
        return frozen;
    }

    private List<Object> resolveTargetServices() {
        if (explicitServices != null) {
            return explicitServices;
        }
        ApplicationContext ctx = applicationContext;
        if (ctx == null) {
            return List.of();
        }
        List<Object> resolved = new ArrayList<>();
        for (Map.Entry<String, Class<?>> entry : McpToolsets.registeredServiceTypes().entrySet()) {
            if ("gateway".equals(entry.getKey())) {
                continue;
            }
            try {
                resolved.add(ctx.getBean(entry.getValue()));
            } catch (RuntimeException ignored) {
                // Skip optional/unregistered beans in sliced test contexts.
            }
        }
        return resolved;
    }

    private Map<String, JsonNode> toolIndexByName() {
        Map<String, JsonNode> index = cachedIndexByName;
        if (index != null) {
            return index;
        }
        Map<String, JsonNode> loaded = new LinkedHashMap<>();
        try (InputStream in = GatewayMcpService.class.getResourceAsStream(TOOL_INDEX_RESOURCE)) {
            if (in != null) {
                JsonNode root = MAPPER.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                for (JsonNode tool : root.path("tools")) {
                    String name = tool.path("name").asText("");
                    if (!name.isBlank()) {
                        loaded.put(name, tool);
                    }
                }
            }
        } catch (IOException ignored) {
            // Fall back to empty index; live callback resolution still guards unknown names.
        }
        Map<String, JsonNode> frozen = Collections.unmodifiableMap(loaded);
        cachedIndexByName = frozen;
        return frozen;
    }

    private static String requireToolName(@Nullable String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Tool name is required.");
        }
        return name.trim().toLowerCase(Locale.ROOT);
    }

    private static String asBlankableText(@Nullable Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static boolean asBoolean(@Nullable Object value) {
        return value instanceof Boolean b ? b : (value != null && Boolean.parseBoolean(String.valueOf(value)));
    }
}
