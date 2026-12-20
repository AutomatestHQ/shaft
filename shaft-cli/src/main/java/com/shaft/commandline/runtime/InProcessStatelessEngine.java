package com.shaft.commandline.runtime;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.shaft.api.GraphQlRequestBuilder;
import com.shaft.api.RequestBuilder;
import com.shaft.api.SseEvent;
import com.shaft.capture.guardrail.GeneratedCodeGuardrails;
import com.shaft.capture.guardrail.GithubWorkflowScaffolder;
import com.shaft.capture.guardrail.GuardrailCheckResult;
import com.shaft.commandline.mcp.McpException;
import com.shaft.commandline.util.Json;
import com.shaft.driver.SHAFT;
import com.shaft.gui.internal.image.VisualBaselinesManager;
import com.shaft.properties.internal.PropertyCatalogService;
import com.shaft.tools.io.PdfFileManager;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * In-process direct execution engine for stateless SHAFT CLI commands (api, db, file, terminal,
 * tools_search) that bypasses spawning a Spring Boot child JVM for sub-second CLI turnaround.
 */
public final class InProcessStatelessEngine {
    private static final Map<String, Function<ObjectNode, ExecutionResult>> TOOL_HANDLERS = Map.ofEntries(
            Map.entry("api_request", InProcessStatelessEngine::apiRequest),
            Map.entry("api_graphql", InProcessStatelessEngine::apiGraphql),
            Map.entry("api_grpc_unary", InProcessStatelessEngine::apiGrpcUnary),
            Map.entry("api_compare_json", InProcessStatelessEngine::apiCompareJson),
            Map.entry("api_assert_schema", InProcessStatelessEngine::apiAssertSchema),
            Map.entry("api_sse_sample", InProcessStatelessEngine::apiSseSample),
            Map.entry("db_query", args -> dbQuery(args, false)),
            Map.entry("db_assert_query", args -> dbQuery(args, true)),
            Map.entry("file_read", InProcessStatelessEngine::fileRead),
            Map.entry("file_write", InProcessStatelessEngine::fileWrite),
            Map.entry("file_assert", InProcessStatelessEngine::fileAssert),
            Map.entry("terminal_exec", InProcessStatelessEngine::terminalExec),
            Map.entry("tools_search", InProcessStatelessEngine::toolsSearch),
            Map.entry("properties_list", InProcessStatelessEngine::propertiesList),
            Map.entry("properties_validate", InProcessStatelessEngine::propertiesValidate),
            Map.entry("properties_effective", InProcessStatelessEngine::propertiesEffective),
            Map.entry("properties_profiles", InProcessStatelessEngine::propertiesProfiles),
            Map.entry("properties_init_secrets", InProcessStatelessEngine::propertiesInitSecrets),
            Map.entry("visual_baselines_list", InProcessStatelessEngine::visualBaselinesList),
            Map.entry("visual_baselines_resolve", InProcessStatelessEngine::visualBaselinesResolve),
            Map.entry("test_code_guardrails_check", InProcessStatelessEngine::testCodeGuardrailsCheck),
            Map.entry("shaft_project_init_ci", InProcessStatelessEngine::projectInitCi));

    private static final Pattern SECRET_PATTERN = Pattern.compile(
            "(?i)(password|passwd|token|secret|api[-_]?key|access[-_]?token|authorization)\\s*[=:]\\s*(?!Bearer\\s+\\*\\*\\*)\\S+");
    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)authorization\\s*:\\s*bearer\\s+\\S+");
    private static final Pattern SENSITIVE_HEADER = Pattern.compile("(?i).*(authorization|cookie|token|secret|passwd|password|api[-_.]?key).*");
    private static final int MAX_BODY_CHARS = 16_000;
    private static final com.fasterxml.jackson.databind.ObjectMapper SCHEMA_MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();
    private static final String SUPPORTED_DIALECTS =
            "MY_SQL, SQL_SERVER, POSTGRES_SQL, ORACLE, ORACLE_SERVICE_NAME, IBM_DB2, SQLITE, H2";
    private static final DialectSpec MY_SQL_SPEC = hostSpec("3306", "jdbc:mysql://", "/");
    private static final DialectSpec POSTGRES_SPEC = hostSpec("5432", "jdbc:postgresql://", "/");
    private static final DialectSpec SQL_SERVER_SPEC = hostSpec("1433", "jdbc:sqlserver://", ";databaseName=");
    private static final DialectSpec ORACLE_SPEC = hostSpec("1521", "jdbc:oracle:thin:@", ":");
    private static final DialectSpec ORACLE_SERVICE_SPEC = hostSpec("1521", "jdbc:oracle:thin:@//", "/");
    private static final DialectSpec DB2_SPEC = hostSpec("50000", "jdbc:db2://", "/");
    private static final DialectSpec SQLITE_SPEC = embeddedSpec("jdbc:sqlite:", "");
    private static final DialectSpec H2_SPEC = embeddedSpec("jdbc:h2:mem:", ";DB_CLOSE_DELAY=-1");
    private static final Map<String, DialectSpec> JDBC_DIALECTS = Map.ofEntries(
            Map.entry("MY_SQL", MY_SQL_SPEC),
            Map.entry("MYSQL", MY_SQL_SPEC),
            Map.entry("POSTGRES_SQL", POSTGRES_SPEC),
            Map.entry("POSTGRESQL", POSTGRES_SPEC),
            Map.entry("POSTGRES", POSTGRES_SPEC),
            Map.entry("SQL_SERVER", SQL_SERVER_SPEC),
            Map.entry("SQLSERVER", SQL_SERVER_SPEC),
            Map.entry("MSSQL", SQL_SERVER_SPEC),
            Map.entry("ORACLE", ORACLE_SPEC),
            Map.entry("ORACLE_SERVICE_NAME", ORACLE_SERVICE_SPEC),
            Map.entry("IBM_DB2", DB2_SPEC),
            Map.entry("DB2", DB2_SPEC),
            Map.entry("SQLITE", SQLITE_SPEC),
            Map.entry("H2", H2_SPEC));

    private InProcessStatelessEngine() {
    }

    /** Returns {@code true} if {@code toolName} is supported in-process without booting an MCP server. */
    public static boolean supports(String toolName) {
        return toolName != null && TOOL_HANDLERS.containsKey(toolName);
    }

    /** Executes the given stateless tool in-process using the supplied JSON arguments. */
    public static ExecutionResult execute(String toolName, ObjectNode args) {
        Function<ObjectNode, ExecutionResult> handler = toolName == null ? null : TOOL_HANDLERS.get(toolName);
        if (handler == null) {
            throw new McpException("Unsupported in-process stateless tool: " + toolName);
        }
        return handler.apply(args == null ? Json.newObject() : args);
    }

    private static ExecutionResult apiRequest(ObjectNode args) {
        String baseUrl = requireText(args, "baseUrl");
        String endpoint = optText(args, "endpoint", "");
        String method = optText(args, "method", "GET").toUpperCase(Locale.ROOT);
        int assertStatus = args.path("assertStatus").asInt(0);
        String assertJson = optText(args, "assertJson", "");
        boolean emitJava = args.path("emitJava").asBoolean(false);
        String body = optText(args, "body", "");
        String contentType = optText(args, "contentType", "");
        SHAFT.API client = new SHAFT.API(baseUrl);
        RequestBuilder builder = createBuilder(client, method, endpoint);
        Map<String, String> headers = parseMapArg(args.get("headersJson"));
        headers.forEach(builder::addHeader);
        if (!body.isBlank()) {
            builder.setContentType(contentType.isBlank() ? ContentType.JSON.toString() : contentType);
            builder.setRequestBody(body);
        }
        if (assertStatus >= 100 && assertStatus <= 999) {
            builder.setTargetStatusCode(assertStatus);
        }
        AssertionError performErr = performQuietly(builder);
        return finalizeApi(client, client.getResponse(), performErr, baseUrl, endpoint, method,
                headers, body, contentType, assertStatus, assertJson, emitJava);
    }

    private static ExecutionResult finalizeApi(
            SHAFT.API client, @Nullable Response resp, @Nullable AssertionError performErr,
            String baseUrl, String endpoint, String method, Map<String, String> headers,
            String body, String contentType, int assertStatus, String assertJson, boolean emitJava) {
        int code = resp == null ? 0 : resp.getStatusCode();
        String respBody = extractBody(resp);
        ObjectNode out = Json.newObject().put("statusCode", code)
                .put("responseTimeMs", resp == null ? 0L : resp.getTime()).put("body", respBody);
        List<String> errors = evaluateApiAssertions(client, resp, respBody, code, assertStatus, assertJson, performErr, out);
        if (emitJava) {
            out.put("javaSnippet", renderApiJava(baseUrl, endpoint, method, headers, body, contentType,
                    assertStatus > 0 ? assertStatus : code, assertJson));
        }
        return toApiResult(out, errors, assertStatus > 0 || !assertJson.isBlank());
    }

    private static String extractBody(@Nullable Response resp) {
        return (resp == null || resp.getBody() == null) ? "" : resp.getBody().asString();
    }

    private static ExecutionResult toApiResult(ObjectNode out, List<String> errors, boolean asserted) {
        if (!errors.isEmpty()) {
            out.put("status", "FAIL").put("assertionError", errors.getFirst());
            errors.forEach(out.putArray("assertionErrors")::add);
            return ExecutionResult.assertionFailure(out);
        }
        if (asserted) {
            out.put("status", "PASS");
        }
        return ExecutionResult.ok(out);
    }

    private static RequestBuilder createBuilder(SHAFT.API client, String method, String endpoint) {
        return switch (method) {
            case "POST" -> client.post(endpoint);
            case "PUT" -> client.put(endpoint);
            case "PATCH" -> client.patch(endpoint);
            case "DELETE" -> client.delete(endpoint);
            default -> client.get(endpoint);
        };
    }

    private static @Nullable AssertionError performQuietly(RequestBuilder builder) {
        try {
            builder.performRequest();
            return null;
        } catch (AssertionError err) {
            return err;
        }
    }

    private static List<String> evaluateApiAssertions(
            SHAFT.API client, @Nullable Response resp, String respBody, int code,
            int assertStatus, String assertJson, @Nullable AssertionError performErr, ObjectNode out) {
        List<String> errors = new ArrayList<>();
        if (assertStatus > 0 && code != assertStatus) {
            errors.add("Expected status " + assertStatus + " got " + code);
        } else if (assertStatus == 0 && performErr != null) {
            errors.add(performErr.getMessage() == null ? "HTTP status assertion failed" : performErr.getMessage());
        }
        if (!assertJson.isBlank()) {
            int eq = assertJson.indexOf('=');
            if (eq <= 0) {
                throw new McpException("Invalid assertJson (expected jsonPath=expectedValue): " + assertJson);
            }
            String jp = assertJson.substring(0, eq).trim();
            String exp = assertJson.substring(eq + 1).trim();
            String act = extractJsonVal(client, resp, respBody, jp);
            out.put("assertJsonPath", jp).put("assertJsonExpected", exp);
            if (act == null) {
                out.putNull("assertJsonActual");
            } else {
                out.put("assertJsonActual", act);
            }
            if (!exp.equals(act)) {
                errors.add("Expected " + jp + "=" + exp + " got " + act);
            }
        }
        return errors;
    }

    private static @Nullable String extractJsonVal(SHAFT.API client, @Nullable Response resp, String body, String jp) {
        try {
            if (resp != null) {
                Object v = client.getResponseJSONValue(jp);
                if (v != null) {
                    return String.valueOf(v);
                }
            }
        } catch (RuntimeException | AssertionError ignored) {
            // Fall back to direct tree walk.
        }
        return walkJsonTree(body, jp);
    }

    private static @Nullable String walkJsonTree(String body, String jp) {
        if (body.isBlank()) {
            return null;
        }
        try {
            JsonNode n = Json.MAPPER.readTree(body);
            String p = jp.startsWith("$.") ? jp.substring(2) : ("$".equals(jp) ? "" : jp);
            if (!p.isEmpty()) {
                for (String seg : p.split("\\.", -1)) {
                    if (n != null) {
                        n = n.get(seg);
                    }
                }
            }
            return formatScalarOrJson(n);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static @Nullable String formatScalarOrJson(@Nullable JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) {
            return null;
        }
        return n.isValueNode() ? n.asText() : n.toString();
    }

    private static String renderApiJava(
            String baseUrl, String endpoint, String method, Map<String, String> headers,
            String body, String contentType, int status, String assertJson) {
        String verb = List.of("POST", "PUT", "PATCH", "DELETE").contains(method) ? method.toLowerCase(Locale.ROOT) : "get";
        StringBuilder sb = new StringBuilder("SHAFT.API api = new SHAFT.API(\"")
                .append(escJava(baseUrl)).append("\");\napi.").append(verb).append("(\"").append(escJava(endpoint)).append("\")");
        if (!contentType.isBlank()) {
            sb.append("\n        .setContentType(\"").append(escJava(contentType)).append("\")");
        }
        headers.forEach((k, v) -> sb.append("\n        .addHeader(\"").append(escJava(k)).append("\", \"")
                .append(escJava(SENSITIVE_HEADER.matcher(k).matches() ? "[REDACTED]" : v)).append("\")"));
        if (!body.isBlank()) {
            sb.append("\n        .setRequestBody(\"").append(escJava(body)).append("\")");
        }
        if (status > 0) {
            sb.append("\n        .setTargetStatusCode(").append(status).append(")");
        }
        sb.append("\n        .perform();");
        int eq = assertJson.indexOf('=');
        if (eq > 0) {
            sb.append("\napi.assertThatResponse().extractedJsonValue(\"").append(escJava(assertJson.substring(0, eq).trim()))
                    .append("\").isEqualTo(\"").append(escJava(assertJson.substring(eq + 1).trim())).append("\").perform();");
        }
        return sb.toString();
    }

    private static String escJava(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static Map<String, String> parseMapArg(@Nullable JsonNode node) {
        if (node == null || node.isNull()) {
            return Map.of();
        }
        JsonNode tree = node.isObject() ? node : (node.asText("").isBlank() ? null : Json.MAPPER.readTree(node.asText("")));
        if (tree == null) {
            return Map.of();
        }
        if (!tree.isObject()) {
            throw new McpException("Expected JSON object but got: " + tree.getNodeType());
        }
        Map<String, String> out = new LinkedHashMap<>();
        tree.properties().forEach(e -> out.put(e.getKey(), e.getValue().asText("")));
        return out;
    }

    private static ExecutionResult apiGraphql(ObjectNode args) {
        String baseUrl = requireText(args, "baseUrl");
        String endpoint = optText(args, "endpoint", "/graphql");
        String query = requireText(args, "query");
        SHAFT.API client = new SHAFT.API(baseUrl);
        GraphQlRequestBuilder gql = new GraphQlRequestBuilder(client, endpoint).query(query);
        String op = optText(args, "operationName", "");
        if (!op.isBlank()) {
            gql.operationName(op);
        }
        String vars = optText(args, "variablesJson", "");
        if (!vars.isBlank()) {
            gql.variables(Json.MAPPER.readValue(vars, Map.class));
        }
        gql.perform();
        Response resp = client.getResponse();
        ObjectNode out = Json.newObject();
        out.put("statusCode", resp.getStatusCode());
        out.put("body", resp.getBody() == null ? "" : resp.getBody().asString());
        return ExecutionResult.ok(out);
    }

    private static ExecutionResult apiGrpcUnary(ObjectNode args) {
        String trimmedTarget = requireGrpcTarget(args);
        URI uri = parseGrpcUri(trimmedTarget);
        String probeError = probeTcpPort(stripIpv6Brackets(uri.getHost()), resolveGrpcPort(uri));
        boolean reachable = probeError == null;
        String resolvedMethod = optText(args, "methodPath", "").trim();
        ObjectNode out = buildGrpcOutput(trimmedTarget, resolvedMethod, reachable, probeError);
        if (isHttpTarget(trimmedTarget)) {
            out.set("response", invokeGrpcHttp(args, trimmedTarget, resolvedMethod));
        } else {
            out.put("note", grpcRawNote(reachable));
        }
        return ExecutionResult.ok(out);
    }

    private static String requireGrpcTarget(ObjectNode args) {
        String rawTarget = optText(args, "target", "");
        if (rawTarget.isBlank()) {
            throw new IllegalArgumentException("gRPC target (host:port or https://host:port) must not be blank.");
        }
        return rawTarget.trim();
    }

    private static boolean isHttpTarget(String target) {
        return target.startsWith("http://") || target.startsWith("https://");
    }

    private static int resolveGrpcPort(URI uri) {
        if (uri.getPort() > 0) {
            return uri.getPort();
        }
        return "http".equalsIgnoreCase(uri.getScheme()) ? 80 : 443;
    }

    private static ObjectNode buildGrpcOutput(
            String trimmedTarget, String resolvedMethod, boolean reachable, @Nullable String probeError) {
        ObjectNode out = Json.newObject()
                .put("target", trimmedTarget)
                .put("methodPath", resolvedMethod)
                .put("channelReachable", reachable);
        if (probeError != null && !probeError.isBlank()) {
            out.put("probeError", probeError);
        }
        return out;
    }

    private static ObjectNode invokeGrpcHttp(ObjectNode args, String target, String methodPath) {
        String requestJson = optText(args, "requestJson", "");
        SHAFT.API client = new SHAFT.API(target);
        RequestBuilder req = client.post(methodPath)
                .setContentType(ContentType.JSON)
                .setRequestBody(requestJson.isBlank() ? "{}" : requestJson);
        parseMapArg(args.get("headersJson")).forEach(req::addHeader);
        req.performRequest();
        return summarizeGrpcResponse("grpc-http", client.getResponse());
    }

    private static String grpcRawNote(boolean reachable) {
        return reachable
                ? "Raw TCP/HTTP2 gRPC socket reachable; supply an HTTP/2/gRPC-JSON transcode URL (https://...) or generated stub for binary protobuf framing."
                : "gRPC endpoint unreachable from local host.";
    }

    private static URI parseGrpcUri(String trimmedTarget) {
        String withScheme = isHttpTarget(trimmedTarget) ? trimmedTarget : "https://" + trimmedTarget;
        URI uri = URI.create(withScheme);
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("Unable to parse hostname from gRPC target: " + trimmedTarget);
        }
        return uri;
    }

    private static String stripIpv6Brackets(String hostname) {
        if (hostname.startsWith("[") && hostname.endsWith("]") && hostname.length() > 2) {
            return hostname.substring(1, hostname.length() - 1);
        }
        return hostname;
    }

    private static @Nullable String probeTcpPort(String hostname, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(hostname, port), 3000);
            return null;
        } catch (Exception ex) {
            return ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        }
    }

    private static ObjectNode summarizeGrpcResponse(String sessionId, @Nullable Response response) {
        ObjectNode out = Json.newObject().put("sessionId", sessionId);
        if (response == null) {
            out.put("statusCode", 0).put("responseTimeMs", 0L);
            out.putObject("headers");
            return out.put("body", "").put("truncated", false);
        }
        ObjectNode headers = out.put("statusCode", response.getStatusCode())
                .put("responseTimeMs", response.getTime())
                .putObject("headers");
        if (response.getHeaders() != null) {
            response.getHeaders().forEach(h -> {
                String name = h.getName() == null ? "" : h.getName();
                String val = h.getValue() == null ? "" : h.getValue();
                headers.put(name, SENSITIVE_HEADER.matcher(name).matches() ? "***" : val);
            });
        }
        String rawBody = extractBody(response);
        String body = rawBody.length() <= MAX_BODY_CHARS ? rawBody : rawBody.substring(0, MAX_BODY_CHARS);
        return out.put("body", body).put("truncated", rawBody.length() > MAX_BODY_CHARS);
    }

    private static ExecutionResult apiAssertSchema(ObjectNode args) {
        String rawPayload = resolveJsonText(optText(args, "payloadJson", ""), optText(args, "payloadPath", ""), "payload");
        String rawSchema = resolveJsonText(optText(args, "schemaJson", ""), optText(args, "schemaPath", ""), "schema");
        com.fasterxml.jackson.databind.JsonNode payloadNode;
        com.fasterxml.jackson.databind.JsonNode schemaNode;
        try {
            payloadNode = SCHEMA_MAPPER.readTree(rawPayload);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return ExecutionResult.usageError("Invalid payload JSON: " + ex.getOriginalMessage());
        }
        try {
            schemaNode = SCHEMA_MAPPER.readTree(rawSchema);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return ExecutionResult.usageError("Invalid schema JSON: " + ex.getOriginalMessage());
        }
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
        Schema schema = registry.getSchema(schemaNode);
        List<com.networknt.schema.Error> errors = schema.validate(payloadNode);
        ObjectNode out = Json.newObject()
                .put("valid", errors.isEmpty())
                .put("errorCount", errors.size());
        ArrayNode messages = out.putArray("errors");
        for (com.networknt.schema.Error err : errors) {
            messages.add(err.getInstanceLocation() + ": " + err.getMessage());
        }
        return errors.isEmpty() ? ExecutionResult.ok(out) : ExecutionResult.assertionFailure(out);
    }

    private static String resolveJsonText(String inlineJson, String relativePath, String label) {
        if (!inlineJson.isBlank()) {
            return inlineJson;
        }
        if (relativePath.isBlank()) {
            throw new IllegalArgumentException(label + "Json or " + label + "Path must be provided.");
        }
        Path path = resolveWorkspacePath(relativePath);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Unable to read " + label + " file inside workspace.", ex);
        }
    }

    private static ExecutionResult apiCompareJson(ObjectNode args) {
        JsonNode expected = Json.MAPPER.readTree(requireText(args, "expectedJson"));
        JsonNode actual = Json.MAPPER.readTree(requireText(args, "actualJson"));
        boolean strict = "strict".equalsIgnoreCase(optText(args, "mode", "contains"));
        List<String> diffs = new ArrayList<>();
        diffNodes("$", expected, actual, strict, diffs);
        ObjectNode out = Json.newObject();
        out.put("matched", diffs.isEmpty());
        ArrayNode arr = out.putArray("differences");
        diffs.forEach(arr::add);
        return diffs.isEmpty() ? ExecutionResult.ok(out) : ExecutionResult.assertionFailure(out);
    }

    private static ExecutionResult apiSseSample(ObjectNode args) {
        String baseUrl = requireText(args, "baseUrl");
        String endpoint = optText(args, "endpoint", "");
        int cap = args.path("maxEvents").asInt(20);
        SHAFT.API client = new SHAFT.API(baseUrl);
        RequestBuilder req = "POST".equalsIgnoreCase(optText(args, "method", "GET"))
                ? client.post(endpoint)
                : client.get(endpoint);
        List<SseEvent> events = req.performStream(Math.max(1, Math.min(cap, 500)));
        ObjectNode out = Json.newObject();
        out.put("eventCount", events.size());
        ArrayNode arr = out.putArray("events");
        for (SseEvent evt : events) {
            ObjectNode n = arr.addObject();
            n.put("id", evt.id() == null ? "" : evt.id());
            n.put("event", evt.event() == null ? "message" : evt.event());
            n.put("data", evt.data() == null ? "" : evt.data());
        }
        return ExecutionResult.ok(out);
    }

    private static ExecutionResult dbQuery(ObjectNode args, boolean assertMode) {
        String sql = requireText(args, "sql").trim();
        ExecutionResult validation = validateReadOnlySql(sql);
        if (validation != null) {
            return validation;
        }
        String jdbcUrl = resolveJdbcUrl(args);
        String user = optText(args, "username", "");
        String pass = optText(args, "password", "");
        int limit = Math.max(1, Math.min(args.path("limit").asInt(100), 500));
        try (Connection conn = openJdbcConnection(jdbcUrl, user, pass)) {
            conn.setReadOnly(true);
            List<Map<String, Object>> rows = executeReadQuery(conn, sql, optText(args, "paramsJson", ""), limit);
            return buildDbResult(rows, args, assertMode);
        } catch (Exception ex) {
            return ExecutionResult.envError("Database query failed: " + ex.getMessage());
        }
    }

    private static @Nullable ExecutionResult validateReadOnlySql(String sql) {
        String stripped = stripSqlCommentsAndLiterals(sql);
        if (stripped.contains(";")) {
            return ExecutionResult.usageError("Stacked SQL statements are rejected in read-only db queries.");
        }
        String upper = stripped.trim().toUpperCase(Locale.ROOT);
        if (!upper.startsWith("SELECT") && !upper.startsWith("WITH")
                && !upper.startsWith("SHOW") && !upper.startsWith("PRAGMA")) {
            return ExecutionResult.usageError("Stateless db queries only allow read-only SELECT/WITH/SHOW/PRAGMA.");
        }
        if (upper.matches("(?s).*\\b(INSERT|UPDATE|DELETE|DROP|ALTER|TRUNCATE|CREATE|MERGE|REPLACE|CALL|EXEC|EXECUTE|GRANT|REVOKE|COPY|VACUUM)\\b.*")) {
            return ExecutionResult.usageError("Write or DDL keywords inside CTE/subquery are rejected in read-only db queries.");
        }
        return null;
    }

    private static Connection openJdbcConnection(String jdbcUrl, String user, String pass) throws Exception {
        return user.isBlank()
                ? DriverManager.getConnection(jdbcUrl)
                : DriverManager.getConnection(jdbcUrl, user, pass);
    }

    private static List<Map<String, Object>> executeReadQuery(
            Connection conn, String sql, String paramsJson, int limit) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            if (!paramsJson.isBlank()) {
                @SuppressWarnings("unchecked")
                List<Object> params = Json.MAPPER.readValue(paramsJson, List.class);
                for (int i = 0; i < params.size(); i++) {
                    stmt.setObject(i + 1, params.get(i));
                }
            }
            stmt.setMaxRows(limit);
            try (ResultSet rs = stmt.executeQuery()) {
                collectRows(rs, rows);
            }
        }
        return rows;
    }

    private static void collectRows(ResultSet rs, List<Map<String, Object>> rows) throws Exception {
        ResultSetMetaData meta = rs.getMetaData();
        int cols = meta.getColumnCount();
        while (rs.next()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= cols; i++) {
                row.put(meta.getColumnLabel(i), rs.getObject(i));
            }
            rows.add(row);
        }
    }

    private static ExecutionResult buildDbResult(List<Map<String, Object>> rows, ObjectNode args, boolean assertMode) {
        ObjectNode out = Json.newObject();
        out.put("rowCount", rows.size());
        out.set("rows", Json.MAPPER.valueToTree(rows));
        if (assertMode && args.hasNonNull("expectedRowCount")) {
            int expected = args.path("expectedRowCount").asInt();
            out.put("passed", rows.size() == expected);
            return rows.size() == expected ? ExecutionResult.ok(out) : ExecutionResult.assertionFailure(out);
        }
        return ExecutionResult.ok(out);
    }

    private static ExecutionResult fileRead(ObjectNode args) {
        Path path = resolveWorkspacePath(requireText(args, "path"));
        String mode = optText(args, "mode", "text").toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(args.path("maxChars").asInt(16_000), 64_000));
        try {
            ObjectNode out = Json.newObject();
            out.put("path", path.toString());
            out.put("mode", mode);
            if ("checksum".equals(mode) || "sha256".equals(mode)) {
                out.put("sha256", sha256Hex(path));
            } else if ("pdf".equals(mode)) {
                String text = redact(PdfFileManager.readFileContent(path.toString()));
                out.put("content", text.length() <= cap ? text : text.substring(0, cap));
            } else {
                String text = redact(Files.readString(path, StandardCharsets.UTF_8));
                out.put("content", text.length() <= cap ? text : text.substring(0, cap));
            }
            return ExecutionResult.ok(out);
        } catch (IOException ex) {
            return ExecutionResult.usageError("Failed to read file: " + ex.getMessage());
        }
    }

    private static ExecutionResult fileWrite(ObjectNode args) {
        Path path = resolveWorkspacePath(requireText(args, "path"));
        String content = optText(args, "content", "");
        boolean append = args.path("append").asBoolean(false);
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (append) {
                Files.writeString(path, content, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } else {
                Files.writeString(path, content, StandardCharsets.UTF_8);
            }
            ObjectNode out = Json.newObject();
            out.put("path", path.toString());
            out.put("bytesWritten", content.getBytes(StandardCharsets.UTF_8).length);
            return ExecutionResult.ok(out);
        } catch (IOException ex) {
            return ExecutionResult.usageError("Failed to write file: " + ex.getMessage());
        }
    }

    private static ExecutionResult fileAssert(ObjectNode args) {
        Path path = resolveWorkspacePath(requireText(args, "path"));
        String cond = optText(args, "condition", "exists").toLowerCase(Locale.ROOT);
        String expected = optText(args, "expected", "");
        try {
            boolean passed = switch (cond) {
                case "not_exists" -> !Files.exists(path);
                case "exists" -> Files.exists(path);
                case "contains" -> Files.exists(path) && Files.readString(path, StandardCharsets.UTF_8).contains(expected);
                case "matches_regex" -> Files.exists(path)
                        && Pattern.compile(expected, Pattern.DOTALL).matcher(Files.readString(path, StandardCharsets.UTF_8)).find();
                case "checksum_equals" -> Files.exists(path) && expected.equalsIgnoreCase(sha256Hex(path));
                default -> throw new McpException("Unsupported file assert condition: " + cond);
            };
            ObjectNode out = Json.newObject();
            out.put("passed", passed);
            out.put("condition", cond);
            out.put("path", path.toString());
            return passed ? ExecutionResult.ok(out) : ExecutionResult.assertionFailure(out);
        } catch (IOException ex) {
            return ExecutionResult.usageError("Failed file assert: " + ex.getMessage());
        }
    }

    private static ExecutionResult terminalExec(ObjectNode args) {
        String cmd = requireText(args, "command");
        String wd = optText(args, "workingDir", ".");
        Path cwd = resolveWorkspacePath(wd);
        int timeoutSec = Math.max(1, Math.min(args.path("timeoutSeconds").asInt(30), 300));
        boolean win = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> argv = win ? List.of("cmd", "/c", cmd) : List.of("bash", "-c", cmd);
        try {
            Process proc = new ProcessBuilder(argv).directory(cwd.toFile()).start();
            CompletableFuture<byte[]> stdoutFuture = CompletableFuture.supplyAsync(() -> readStreamQuietly(proc.getInputStream()));
            CompletableFuture<byte[]> stderrFuture = CompletableFuture.supplyAsync(() -> readStreamQuietly(proc.getErrorStream()));
            boolean done = proc.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                proc.descendants().toList().forEach(ProcessHandle::destroyForcibly);
                proc.destroyForcibly();
                return ExecutionResult.envError("Command timed out after " + timeoutSec + "s");
            }
            String stdout = redact(new String(stdoutFuture.get(5, java.util.concurrent.TimeUnit.SECONDS), StandardCharsets.UTF_8));
            String stderr = redact(new String(stderrFuture.get(5, java.util.concurrent.TimeUnit.SECONDS), StandardCharsets.UTF_8));
            ObjectNode out = Json.newObject();
            out.put("exitCode", proc.exitValue());
            out.put("stdout", stdout);
            out.put("stderr", stderr);
            return proc.exitValue() == 0 ? ExecutionResult.ok(out) : ExecutionResult.assertionFailure(out);
        } catch (Exception ex) {
            return ExecutionResult.envError("Terminal execution error: " + ex.getMessage());
        }
    }

    private static ExecutionResult toolsSearch(ObjectNode args) {
        String query = optText(args, "query", "").toLowerCase(Locale.ROOT);
        String surface = optText(args, "surface", "").toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(args.path("limit").asInt(20), 100));
        try (InputStream stream = InProcessStatelessEngine.class.getResourceAsStream("/tool-index-cache.json")) {
            if (stream == null) {
                return ExecutionResult.envError("Bundled tool-index-cache.json missing.");
            }
            JsonNode root = Json.MAPPER.readTree(stream);
            ArrayNode matches = Json.MAPPER.createArrayNode();
            for (JsonNode entry : root.path("tools")) {
                String name = entry.path("name").asText();
                String desc = entry.path("description").asText();
                String service = entry.path("service").asText();
                if (!surface.isEmpty() && !name.toLowerCase(Locale.ROOT).startsWith(surface)
                        && !service.toLowerCase(Locale.ROOT).contains(surface)) {
                    continue;
                }
                if (!query.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(query)
                        && !desc.toLowerCase(Locale.ROOT).contains(query)) {
                    continue;
                }
                ObjectNode match = matches.addObject();
                match.put("name", name);
                match.put("service", service);
                match.put("description", desc);
                if (matches.size() >= cap) {
                    break;
                }
            }
            ObjectNode out = Json.newObject();
            out.put("matchCount", matches.size());
            out.set("matches", matches);
            return ExecutionResult.ok(out);
        } catch (IOException ex) {
            return ExecutionResult.envError("Failed reading tool-index-cache.json: " + ex.getMessage());
        }
    }

    private static ExecutionResult propertiesList(ObjectNode args) {
        List<PropertyCatalogService.PropertyEntry> entries = PropertyCatalogService.list(
                optText(args, "category", ""),
                optText(args, "query", ""));
        ObjectNode out = Json.newObject();
        out.put("schemaVersion", "1.0");
        out.put("count", entries.size());
        out.set("properties", Json.MAPPER.valueToTree(entries));
        return ExecutionResult.ok(out);
    }

    private static ExecutionResult propertiesValidate(ObjectNode args) {
        Path root = resolveWorkspacePath(optText(args, "projectDir", "."));
        Map<String, Object> result = PropertyCatalogService.validate(
                root,
                optText(args, "profile", ""),
                optText(args, "platform", ""),
                optText(args, "execution", ""),
                optText(args, "deviceOs", ""),
                optText(args, "appAlias", ""));
        ObjectNode node = (ObjectNode) Json.MAPPER.valueToTree(result);
        return Boolean.TRUE.equals(result.get("passed"))
                ? ExecutionResult.ok(node)
                : ExecutionResult.assertionFailure(node);
    }

    private static ExecutionResult propertiesEffective(ObjectNode args) {
        Path root = resolveWorkspacePath(optText(args, "projectDir", "."));
        Map<String, String> overrides = parseMapArg(args.get("jvmOverridesJson"));
        return ExecutionResult.ok((ObjectNode) Json.MAPPER.valueToTree(
                PropertyCatalogService.effective(root, optText(args, "profile", ""), overrides)));
    }

    private static ExecutionResult propertiesProfiles(ObjectNode args) {
        Path root = resolveWorkspacePath(optText(args, "projectDir", "."));
        return ExecutionResult.ok((ObjectNode) Json.MAPPER.valueToTree(PropertyCatalogService.profiles(root)));
    }

    private static ExecutionResult propertiesInitSecrets(ObjectNode args) {
        Path root = resolveWorkspacePath(optText(args, "projectDir", "."));
        return ExecutionResult.ok((ObjectNode) Json.MAPPER.valueToTree(PropertyCatalogService.initSecrets(root)));
    }

    private static ExecutionResult visualBaselinesList(ObjectNode args) {
        Path root = resolveWorkspacePath(optText(args, "projectDir", "."));
        List<VisualBaselinesManager.VisualDiffEntry> diffs = VisualBaselinesManager.listDiffs(root);
        ObjectNode out = Json.newObject();
        out.put("schemaVersion", "1.0");
        out.put("diffCount", diffs.size());
        out.set("diffs", Json.MAPPER.valueToTree(diffs));
        return ExecutionResult.ok(out);
    }

    private static ExecutionResult visualBaselinesResolve(ObjectNode args) {
        Path root = resolveWorkspacePath(optText(args, "projectDir", "."));
        String action = optText(args, "action", "accept");
        boolean all = args.path("all").asBoolean(false);
        List<String> keys = new ArrayList<>();
        if (args.has("keys") && args.get("keys").isArray()) {
            args.get("keys").forEach(k -> keys.add(k.asText("")));
        }
        return ExecutionResult.ok((ObjectNode) Json.MAPPER.valueToTree(
                VisualBaselinesManager.resolve(root, action, keys, all)));
    }

    private static ExecutionResult testCodeGuardrailsCheck(ObjectNode args) {
        String pathArg = optText(args, "path", "");
        GuardrailCheckResult res = pathArg.isBlank()
                ? GeneratedCodeGuardrails.check(optText(args, "code", ""))
                : GeneratedCodeGuardrails.checkPath(resolveWorkspacePath(pathArg));
        ObjectNode out = Json.newObject();
        out.put("schemaVersion", "1.0");
        out.put("language", optText(args, "language", "java"));
        out.put("passed", res.passed());
        out.set("violations", Json.MAPPER.valueToTree(res.violations()));
        return res.passed() ? ExecutionResult.ok(out) : ExecutionResult.assertionFailure(out);
    }

    private static ExecutionResult projectInitCi(ObjectNode args) {
        Path root = resolveWorkspacePath(optText(args, "projectDir", "."));
        List<String> browsers = new ArrayList<>();
        if (args.has("browsers") && args.get("browsers").isArray()) {
            args.get("browsers").forEach(b -> browsers.add(b.asText("")));
        }
        Map<String, Object> result = GithubWorkflowScaffolder.initCi(
                root,
                browsers,
                optText(args, "javaVersion", "25"),
                optText(args, "buildTool", "auto"),
                optText(args, "os", "ubuntu-latest"),
                args.path("overwrite").asBoolean(false));
        return ExecutionResult.ok((ObjectNode) Json.MAPPER.valueToTree(result));
    }

    private record DialectSpec(String defaultPort, String prefix, String separator, String suffix, boolean embedded) {
        String format(String host, String port, String db) {
            if (embedded) {
                return db.startsWith("jdbc:") ? db : prefix + db + suffix;
            }
            return prefix + host + ":" + (port.isBlank() ? defaultPort : port) + separator + db;
        }
    }

    private static DialectSpec hostSpec(String defaultPort, String prefix, String separator) {
        return new DialectSpec(defaultPort, prefix, separator, "", false);
    }

    private static DialectSpec embeddedSpec(String prefix, String suffix) {
        return new DialectSpec("", prefix, "", suffix, true);
    }

    static String resolveJdbcUrl(ObjectNode args) {
        String direct = optText(args, "jdbcUrl", "");
        if (!direct.isBlank()) {
            return direct;
        }
        String rawDialect = optText(args, "dialect", "");
        String dialect = rawDialect.isBlank() ? "H2" : rawDialect.trim().toUpperCase(Locale.ROOT).replace("-", "_");
        DialectSpec spec = JDBC_DIALECTS.get(dialect);
        if (spec == null) {
            throw new IllegalArgumentException(
                    "Unsupported database dialect '" + rawDialect + "'. Supported dialects: " + SUPPORTED_DIALECTS + ".");
        }
        String host = optTextOrDefault(args, "host", "localhost");
        String port = optText(args, "port", "").trim();
        String db = optTextOrDefault(args, "databaseName", "test");
        return spec.format(host, port, db);
    }

    private static String optTextOrDefault(ObjectNode args, String field, String fallback) {
        String value = optText(args, field, "");
        return value.isBlank() ? fallback : value.trim();
    }

    private static Path resolveWorkspacePath(String raw) {
        try {
            Path root = Path.of("").toAbsolutePath().toRealPath();
            Path resolved = root.resolve((raw == null || raw.isBlank()) ? "." : raw).normalize();
            if (!resolved.startsWith(root)) {
                throw new McpException("Path escapes working directory: " + raw);
            }
            Path probe = resolved;
            while (probe != null && !Files.exists(probe)) {
                probe = probe.getParent();
            }
            if (probe == null || !probe.toRealPath().startsWith(root)) {
                throw new McpException("Symlink path escapes working directory: " + raw);
            }
            return resolved;
        } catch (IOException ex) {
            throw new McpException("Unable to verify workspace path: " + raw, ex);
        }
    }

    private static byte[] readStreamQuietly(InputStream in) {
        try (in) {
            return in.readAllBytes();
        } catch (IOException ex) {
            return new byte[0];
        }
    }

    static String stripSqlCommentsAndLiterals(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int mode = 0; // 0=normal, 1=lineComment, 2=blockComment, 3=singleQuote, 4=doubleQuote
        for (int i = 0, n = sql.length(); i < n; i++) {
            char c = sql.charAt(i), nx = (i + 1 < n) ? sql.charAt(i + 1) : '\0';
            if (mode == 0) {
                mode = classifySqlStart(c, nx);
                out.append(mode == 0 ? c : ' ');
                if (mode == 1 || mode == 2) {
                    i++;
                }
            } else if (mode == 1 && (c == '\n' || c == '\r')) {
                out.append(c);
                mode = 0;
            } else if (mode == 2 && c == '*' && nx == '/') {
                i++;
                mode = 0;
            } else if ((mode == 3 && c == '\'') || (mode == 4 && c == '"')) {
                if (nx == c) {
                    i++;
                } else {
                    mode = 0;
                }
            }
        }
        return out.toString().replaceFirst(";\\s*$", "");
    }

    private static int classifySqlStart(char c, char nx) {
        if (c == '-' && nx == '-') return 1;
        if (c == '/' && nx == '*') return 2;
        return c == '\'' ? 3 : (c == '"' ? 4 : 0);
    }

    private static void diffNodes(String path, JsonNode expected, JsonNode actual, boolean strict, List<String> diffs) {
        if (actual == null) {
            diffs.add(path + ": missing");
            return;
        }
        if (expected.isObject() && actual.isObject()) {
            expected.properties().forEach(e -> diffNodes(path + "." + e.getKey(), e.getValue(), actual.get(e.getKey()), strict, diffs));
            if (strict) {
                actual.properties().forEach(e -> {
                    if (!expected.has(e.getKey())) {
                        diffs.add(path + "." + e.getKey() + ": unexpected");
                    }
                });
            }
            return;
        }
        if (expected.isArray() && actual.isArray()) {
            diffArray(path, expected, actual, strict, diffs);
            return;
        }
        if (!expected.equals(actual)) {
            diffs.add(path + ": expected " + expected + " got " + actual);
        }
    }

    private static void diffArray(String path, JsonNode expected, JsonNode actual, boolean strict, List<String> diffs) {
        if (strict && expected.size() != actual.size()) {
            diffs.add(path + ": expected size " + expected.size() + " got " + actual.size());
        } else if (!strict && actual.size() < expected.size()) {
            diffs.add(path + ": expected at least " + expected.size() + " got " + actual.size());
        }
        for (int i = 0, lim = Math.min(expected.size(), actual.size()); i < lim; i++) {
            diffNodes(path + "[" + i + "]", expected.get(i), actual.get(i), strict, diffs);
        }
    }

    private static String sha256Hex(Path path) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new McpException("SHA-256 unavailable", e);
        }
    }

    private static String redact(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String s = BEARER_PATTERN.matcher(text).replaceAll("Authorization: Bearer ***");
        return SECRET_PATTERN.matcher(s).replaceAll("$1=***");
    }

    private static String requireText(ObjectNode args, String field) {
        String val = optText(args, field, "");
        if (val.isBlank()) {
            throw new McpException("Missing required argument: " + field);
        }
        return val;
    }

    private static String optText(ObjectNode args, String field, String fallback) {
        JsonNode node = args.get(field);
        return (node == null || node.isNull()) ? fallback : (node.isValueNode() ? node.asText() : Json.MAPPER.writeValueAsString(node));
    }

    /** Result of executing a stateless tool in-process with deterministic CLI exit code. */
    public record ExecutionResult(int exitCode, ObjectNode payload) {
        static ExecutionResult ok(ObjectNode payload) {
            return new ExecutionResult(0, payload);
        }

        static ExecutionResult assertionFailure(ObjectNode payload) {
            return new ExecutionResult(1, payload);
        }

        static ExecutionResult usageError(String msg) {
            ObjectNode n = Json.newObject();
            n.put("error", msg);
            return new ExecutionResult(2, n);
        }

        static ExecutionResult envError(String msg) {
            ObjectNode n = Json.newObject();
            n.put("error", msg);
            return new ExecutionResult(3, n);
        }
    }
}
