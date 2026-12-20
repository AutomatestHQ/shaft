package com.shaft.commandline.runtime;

import com.shaft.commandline.mcp.McpException;
import com.shaft.commandline.util.Json;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InProcessStatelessEngineParityTest {

    @Test
    void resolveJdbcUrlSupportsAllEightDialectsAliasesDefaultsAndRejectsUnknown() {
        assertEquals("jdbc:mysql://localhost:3306/test",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "MY_SQL")));
        assertEquals("jdbc:mysql://db.local:3307/shop",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject()
                        .put("dialect", "mysql").put("host", "db.local").put("port", "3307").put("databaseName", "shop")));

        assertEquals("jdbc:postgresql://localhost:5432/test",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "POSTGRES_SQL")));
        assertEquals("jdbc:postgresql://pg.local:5433/app",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject()
                        .put("dialect", "postgresql").put("host", "pg.local").put("port", "5433").put("databaseName", "app")));
        assertEquals("jdbc:postgresql://localhost:5432/test",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "POSTGRES")));

        assertEquals("jdbc:sqlserver://localhost:1433;databaseName=test",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "SQL_SERVER")));
        assertEquals("jdbc:sqlserver://ms.local:1434;databaseName=app",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject()
                        .put("dialect", "sqlserver").put("host", "ms.local").put("port", "1434").put("databaseName", "app")));
        assertEquals("jdbc:sqlserver://localhost:1433;databaseName=test",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "mssql")));
        assertEquals("jdbc:sqlserver://localhost:1433;databaseName=test",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "sql-server")));

        assertEquals("jdbc:oracle:thin:@localhost:1521:test",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "ORACLE")));
        assertEquals("jdbc:oracle:thin:@ora.local:1522:ORCL",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject()
                        .put("dialect", "oracle").put("host", "ora.local").put("port", "1522").put("databaseName", "ORCL")));

        assertEquals("jdbc:oracle:thin:@//localhost:1521/test",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "ORACLE_SERVICE_NAME")));
        assertEquals("jdbc:oracle:thin:@//ora.local:1522/FREEPDB1",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject()
                        .put("dialect", "oracle-service-name").put("host", "ora.local").put("port", "1522").put("databaseName", "FREEPDB1")));

        assertEquals("jdbc:db2://localhost:50000/test",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "IBM_DB2")));
        assertEquals("jdbc:db2://db2.local:50001/BLUDB",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject()
                        .put("dialect", "db2").put("host", "db2.local").put("port", "50001").put("databaseName", "BLUDB")));

        assertEquals("jdbc:sqlite:local.db",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "SQLITE").put("databaseName", "local.db")));
        assertEquals("jdbc:sqlite::memory:",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "SQLITE").put("databaseName", "jdbc:sqlite::memory:")));

        assertEquals("jdbc:h2:mem:test;DB_CLOSE_DELAY=-1",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject()));
        assertEquals("jdbc:h2:mem:test;DB_CLOSE_DELAY=-1",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "   ").put("host", " ").put("databaseName", " ")));
        assertEquals("jdbc:h2:file:./data/test",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", "H2").put("databaseName", "jdbc:h2:file:./data/test")));
        assertEquals("jdbc:custom://override/db",
                InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("jdbcUrl", "jdbc:custom://override/db").put("dialect", "UNKNOWN")));

        for (String bad : List.of("SNOWFLAKE", "postgres_typo")) {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> InProcessStatelessEngine.resolveJdbcUrl(Json.newObject().put("dialect", bad)));
            for (String supported : List.of("MY_SQL", "SQL_SERVER", "POSTGRES_SQL", "ORACLE",
                    "ORACLE_SERVICE_NAME", "IBM_DB2", "SQLITE", "H2")) {
                assertTrue(ex.getMessage().contains(supported), "Missing dialect " + supported + " in: " + ex.getMessage());
            }
        }
        assertThrows(IllegalArgumentException.class, () -> InProcessStatelessEngine.execute("db_query",
                Json.newObject().put("dialect", "UNKNOWN_DB").put("sql", "SELECT 1")));
    }

    @Test
    void apiAssertSchemaValidatesInlineWorkspaceFilesAndMalformedInputs() throws Exception {
        assertTrue(InProcessStatelessEngine.supports("api_assert_schema"));
        String schema = """
                {
                  "$schema": "https://json-schema.org/draft/2020-12/schema",
                  "type": "object",
                  "required": ["id", "status"],
                  "properties": {
                    "id": { "type": "integer" },
                    "status": { "type": "string" }
                  }
                }
                """;
        var valid = InProcessStatelessEngine.execute("api_assert_schema", Json.newObject()
                .put("payloadJson", "{\"id\":42,\"status\":\"READY\"}")
                .put("schemaJson", schema));
        assertEquals(0, valid.exitCode());
        assertTrue(valid.payload().path("valid").asBoolean());
        assertEquals(0, valid.payload().path("errorCount").asInt());
        assertEquals(0, valid.payload().path("errors").size());

        var invalid = InProcessStatelessEngine.execute("api_assert_schema", Json.newObject()
                .put("payloadJson", "{\"id\":\"bad\"}")
                .put("schemaJson", schema));
        assertEquals(1, invalid.exitCode());
        assertFalse(invalid.payload().path("valid").asBoolean());
        assertTrue(invalid.payload().path("errorCount").asInt() >= 1);
        assertEquals(invalid.payload().path("errorCount").asInt(), invalid.payload().path("errors").size());

        var draft7Valid = InProcessStatelessEngine.execute("api_assert_schema", Json.newObject()
                .put("payloadJson", "{\"n\":7}")
                .put("schemaJson", "{\"$schema\":\"http://json-schema.org/draft-07/schema#\",\"type\":\"object\",\"required\":[\"n\"],\"properties\":{\"n\":{\"type\":\"integer\"}}}"));
        assertEquals(0, draft7Valid.exitCode());
        assertTrue(draft7Valid.payload().path("valid").asBoolean());

        Path dir = Files.createTempDirectory(Files.createDirectories(Path.of("target")), "schema-parity-");
        Path payloadFile = dir.resolve("payload.json");
        Path schemaFile = dir.resolve("schema.json");
        try {
            Files.writeString(payloadFile, "{\"id\":7,\"status\":\"OK\"}", StandardCharsets.UTF_8);
            Files.writeString(schemaFile, schema, StandardCharsets.UTF_8);
            Path root = Path.of("").toAbsolutePath();
            var fromFiles = InProcessStatelessEngine.execute("api_assert_schema", Json.newObject()
                    .put("payloadPath", root.relativize(payloadFile.toAbsolutePath()).toString())
                    .put("schemaPath", root.relativize(schemaFile.toAbsolutePath()).toString()));
            assertEquals(0, fromFiles.exitCode());
            assertTrue(fromFiles.payload().path("valid").asBoolean());
        } finally {
            Files.deleteIfExists(payloadFile);
            Files.deleteIfExists(schemaFile);
            Files.deleteIfExists(dir);
        }

        IllegalArgumentException missingPayload = assertThrows(IllegalArgumentException.class,
                () -> InProcessStatelessEngine.execute("api_assert_schema", Json.newObject().put("schemaJson", "{}")));
        assertTrue(missingPayload.getMessage().contains("payloadJson or payloadPath must be provided."));

        IllegalArgumentException missingSchema = assertThrows(IllegalArgumentException.class,
                () -> InProcessStatelessEngine.execute("api_assert_schema", Json.newObject().put("payloadJson", "{}")));
        assertTrue(missingSchema.getMessage().contains("schemaJson or schemaPath must be provided."));

        IllegalArgumentException missingFile = assertThrows(IllegalArgumentException.class,
                () -> InProcessStatelessEngine.execute("api_assert_schema", Json.newObject()
                        .put("payloadPath", "target/missing-schema-payload-" + System.nanoTime() + ".json")
                        .put("schemaJson", "{}")));
        assertTrue(missingFile.getMessage().contains("Unable to read payload file inside workspace."));

        assertThrows(McpException.class, () -> InProcessStatelessEngine.execute("api_assert_schema", Json.newObject()
                .put("payloadPath", "../../escape.json").put("schemaJson", "{}")));

        var badPayload = InProcessStatelessEngine.execute("api_assert_schema", Json.newObject()
                .put("payloadJson", "{bad").put("schemaJson", "{}"));
        assertEquals(2, badPayload.exitCode());
        assertTrue(badPayload.payload().path("error").asText().contains("Invalid payload JSON"));

        var badSchema = InProcessStatelessEngine.execute("api_assert_schema", Json.newObject()
                .put("payloadJson", "{}").put("schemaJson", "{bad"));
        assertEquals(2, badSchema.exitCode());
        assertTrue(badSchema.payload().path("error").asText().contains("Invalid schema JSON"));
    }

    @Test
    void apiGrpcUnaryValidatesProbesTcpAndCallsHttpTranscode() throws Exception {
        assertTrue(InProcessStatelessEngine.supports("api_grpc_unary"));

        IllegalArgumentException blank = assertThrows(IllegalArgumentException.class,
                () -> InProcessStatelessEngine.execute("api_grpc_unary", Json.newObject().put("target", " ")));
        assertEquals("gRPC target (host:port or https://host:port) must not be blank.", blank.getMessage());

        assertThrows(IllegalArgumentException.class,
                () -> InProcessStatelessEngine.execute("api_grpc_unary", Json.newObject().put("target", ":::bad")));
        IllegalArgumentException noHost = assertThrows(IllegalArgumentException.class,
                () -> InProcessStatelessEngine.execute("api_grpc_unary", Json.newObject().put("target", "https:///nohost")));
        assertTrue(noHost.getMessage().contains("Unable to parse hostname from gRPC target:"));

        var unreachable = InProcessStatelessEngine.execute("api_grpc_unary", Json.newObject()
                .put("target", "127.0.0.1:1")
                .put("methodPath", " /ping.Svc/Echo ")
                .put("requestJson", "{}"));
        assertEquals(0, unreachable.exitCode());
        assertEquals("127.0.0.1:1", unreachable.payload().path("target").asText());
        assertEquals("/ping.Svc/Echo", unreachable.payload().path("methodPath").asText());
        assertFalse(unreachable.payload().path("channelReachable").asBoolean());
        assertFalse(unreachable.payload().path("probeError").asText().isBlank());
        assertEquals("gRPC endpoint unreachable from local host.", unreachable.payload().path("note").asText());

        var ipv6Unreachable = InProcessStatelessEngine.execute("api_grpc_unary", Json.newObject()
                .put("target", "[::1]:1"));
        assertEquals(0, ipv6Unreachable.exitCode());
        assertFalse(ipv6Unreachable.payload().path("channelReachable").asBoolean());

        try (ServerSocket sock = new ServerSocket(0)) {
            var reachable = InProcessStatelessEngine.execute("api_grpc_unary", Json.newObject()
                    .put("target", "127.0.0.1:" + sock.getLocalPort()));
            assertEquals(0, reachable.exitCode());
            assertTrue(reachable.payload().path("channelReachable").asBoolean());
            assertTrue(reachable.payload().path("probeError").isMissingNode());
            assertTrue(reachable.payload().path("note").asText().contains("Raw TCP/HTTP2 gRPC socket reachable"));
        }

        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String bigPayload = "x".repeat(16_100);
        srv.createContext("/pkg.Svc/Call", ex -> {
            byte[] b = ("{\"ok\":true,\"received\":" + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8) + "}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.getResponseHeaders().add("Authorization", "Bearer topsecret");
            ex.getResponseHeaders().add("X-Echo-Meta", ex.getRequestHeaders().getFirst("X-Meta"));
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        });
        srv.createContext("/pkg.Svc/Big", ex -> {
            byte[] b = bigPayload.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/plain");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        });
        srv.start();
        try {
            String baseUrl = "http://127.0.0.1:" + srv.getAddress().getPort();
            var call = InProcessStatelessEngine.execute("api_grpc_unary", Json.newObject()
                    .put("target", baseUrl)
                    .put("methodPath", "/pkg.Svc/Call")
                    .put("requestJson", "{\"msg\":\"hi\"}")
                    .put("headersJson", "{\"X-Meta\":\"ok\"}"));
            assertEquals(0, call.exitCode());
            assertTrue(call.payload().path("channelReachable").asBoolean());
            JsonNode resp = call.payload().path("response");
            assertEquals("grpc-http", resp.path("sessionId").asText());
            assertEquals(200, resp.path("statusCode").asInt());
            assertTrue(resp.path("responseTimeMs").asLong() >= 0L);
            assertEquals("***", resp.path("headers").path("Authorization").asText(), "Headers: " + resp.path("headers"));
            assertEquals("ok", findHeaderIgnoreCase(resp.path("headers"), "X-Echo-Meta"), "Headers: " + resp.path("headers"));
            assertTrue(resp.path("body").asText().contains("\"msg\":\"hi\""));
            assertFalse(resp.path("truncated").asBoolean());

            var big = InProcessStatelessEngine.execute("api_grpc_unary", Json.newObject()
                    .put("target", baseUrl)
                    .put("methodPath", "/pkg.Svc/Big"));
            assertEquals(0, big.exitCode());
            JsonNode bigResp = big.payload().path("response");
            assertTrue(bigResp.path("truncated").asBoolean());
            assertEquals(16_000, bigResp.path("body").asText().length());
        } finally {
            srv.stop(0);
        }
    }

    private static String findHeaderIgnoreCase(JsonNode headers, String name) {
        for (var entry : headers.properties()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue().asText("");
            }
        }
        return "";
    }
}
