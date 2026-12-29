package com.shaft.mcp;

import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.server.McpAsyncServer;
import io.modelcontextprotocol.server.McpStatelessAsyncServer;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpServerTransportProviderBase;
import io.modelcontextprotocol.spec.McpStatelessServerTransport;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerModernAutoConfiguration;
import org.springframework.ai.mcp.server.webmvc.autoconfigure.McpServerModernWebMvcAutoConfiguration;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.GenericBeanDefinition;
import org.springframework.boot.LazyInitializationExcludeFilter;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;

import java.lang.reflect.Method;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies MCP server lifecycle beans stay eager under {@code spring.main.lazy-initialization=true}
 * so stdio and HTTP transports serve requests immediately while unselected domain services stay
 * lazy (#8792, #8754).
 */
class ShaftMcpTransportLifecycleTest {

    @Test
    void lazyExcludeFilterExcludesMcpServersAndKeepsDomainServicesLazy() {
        LazyInitializationExcludeFilter filter = ShaftMcpApplication.shaftMcpServerEagerInitialization();
        GenericBeanDefinition def = new GenericBeanDefinition();

        assertTrue(filter.isExcluded("mcpSyncServer", def, McpSyncServer.class));
        assertTrue(filter.isExcluded("mcpAsyncServer", def, McpAsyncServer.class));
        assertTrue(filter.isExcluded("mcpStatelessSyncServer", def, McpStatelessSyncServer.class));
        assertTrue(filter.isExcluded("mcpStatelessAsyncServer", def, McpStatelessAsyncServer.class));
        assertTrue(filter.isExcluded("mcpModernServer", def, McpServer.class));
        assertTrue(filter.isExcluded("stdioServerTransport", def, McpServerTransportProviderBase.class));
        assertTrue(filter.isExcluded("webMvcStatelessServerTransport", def, McpStatelessServerTransport.class));
        assertTrue(filter.isExcluded("mcpModernStdioTransportLifecycle", def, SmartLifecycle.class));
        assertTrue(filter.isExcluded("webMvcModernServerTransportLifecycle", def, SmartLifecycle.class));

        assertFalse(filter.isExcluded("databaseMcpService", def, DatabaseMcpService.class));
        assertFalse(filter.isExcluded("mobileService", def, MobileService.class));
        assertFalse(filter.isExcluded("desktopMcpService", def, DesktopMcpService.class));
        assertFalse(filter.isExcluded("propertiesMcpService", def, PropertiesMcpService.class));

        // Pin Spring AI modern lifecycle @Bean method names (with no custom bean-name alias)
        // so upstream renames are caught immediately.
        assertBeanMethodWithDefaultName(McpServerModernAutoConfiguration.class, "mcpModernStdioTransportLifecycle");
        assertBeanMethodWithDefaultName(
                McpServerModernWebMvcAutoConfiguration.class, "webMvcModernServerTransportLifecycle");
    }

    private static void assertBeanMethodWithDefaultName(Class<?> configClass, String methodName) {
        Method method = Arrays.stream(configClass.getDeclaredMethods())
                .filter(candidate -> methodName.equals(candidate.getName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(configClass.getName() + " missing " + methodName));
        Bean bean = method.getAnnotation(Bean.class);
        assertTrue(bean != null, methodName + " must carry @Bean");
        assertEquals(0, bean.name().length, methodName + " must use its default method bean name");
        assertEquals(0, bean.value().length, methodName + " must not declare custom @Bean value alias");
    }

    @Test
    void statelessHttpProfileInitializesMcpServerEagerlyAndServesInitialize() throws Exception {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ShaftMcpApplication.class)
                .profiles("stateless")
                .properties(
                        "spring.main.lazy-initialization=true",
                        "server.address=127.0.0.1",
                        "server.port=0",
                        "spring.main.banner-mode=off",
                        "spring.main.log-startup-info=false",
                        "logging.level.root=ERROR")
                .run()) {
            ConfigurableListableBeanFactory bf = ctx.getBeanFactory();
            assertTrue(isSingletonInstantiated(bf, McpStatelessSyncServer.class),
                    "McpStatelessSyncServer must be eagerly instantiated under lazy-initialization=true");
            assertFalse(isSingletonInstantiated(bf, DatabaseMcpService.class),
                    "DatabaseMcpService must stay lazy in stateless gateway mode");
            assertFalse(isSingletonInstantiated(bf, DesktopMcpService.class),
                    "DesktopMcpService must stay lazy in stateless gateway mode");

            String port = ctx.getEnvironment().getProperty("local.server.port");
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Accept", "application/json, text/event-stream")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
                                    + "\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                                    + "\"clientInfo\":{\"name\":\"stateless-lifecycle-test\",\"version\":\"1.0\"}}}"))
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, resp.statusCode(), "Expected HTTP 200 on stateless /mcp initialize: " + resp.body());
            assertTrue(resp.body().contains("\"name\":\"shaft-mcp\""),
                    "Expected shaft-mcp serverInfo in stateless initialize response: " + resp.body());
        }
    }

    @Test
    void streamableHttpProfileInitializesMcpServerEagerlyAndServesInitialize() throws Exception {
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ShaftMcpApplication.class)
                .profiles("http")
                .properties(
                        "spring.main.lazy-initialization=true",
                        "server.address=127.0.0.1",
                        "server.port=0",
                        "spring.main.banner-mode=off",
                        "spring.main.log-startup-info=false",
                        "logging.level.root=ERROR")
                .run()) {
            ConfigurableListableBeanFactory bf = ctx.getBeanFactory();
            assertTrue(isSingletonInstantiated(bf, McpSyncServer.class),
                    "McpSyncServer must be eagerly instantiated under lazy-initialization=true");
            assertFalse(isSingletonInstantiated(bf, DatabaseMcpService.class),
                    "DatabaseMcpService must stay lazy in default gateway mode");
            assertFalse(isSingletonInstantiated(bf, DesktopMcpService.class),
                    "DesktopMcpService must stay lazy in default gateway mode");
            assertFalse(isSingletonInstantiated(bf, ApiMcpService.class),
                    "ApiMcpService must stay lazy in default gateway mode");
            assertFalse(isSingletonInstantiated(bf, PropertiesMcpService.class),
                    "PropertiesMcpService must stay lazy in default gateway mode");

            String port = ctx.getEnvironment().getProperty("local.server.port");
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                    .timeout(Duration.ofSeconds(15))
                    .header("Accept", "application/json, text/event-stream")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
                                    + "\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                                    + "\"clientInfo\":{\"name\":\"lifecycle-test\",\"version\":\"1.0\"}}}"))
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, resp.statusCode(), "Expected HTTP 200 on /mcp initialize: " + resp.body());
            assertTrue(resp.body().contains("\"name\":\"shaft-mcp\""),
                    "Expected shaft-mcp serverInfo in initialize response: " + resp.body());
        }
    }

    private static boolean isSingletonInstantiated(ConfigurableListableBeanFactory bf, Class<?> type) {
        for (String name : bf.getBeanNamesForType(type, true, false)) {
            if (bf.containsSingleton(name)) {
                return true;
            }
        }
        return false;
    }
}
