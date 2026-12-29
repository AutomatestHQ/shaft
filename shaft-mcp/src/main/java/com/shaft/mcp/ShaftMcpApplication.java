package com.shaft.mcp;

import com.shaft.capture.cli.CaptureCli;
import com.shaft.doctor.cli.DoctorCli;
import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.server.McpAsyncServer;
import io.modelcontextprotocol.server.McpStatelessAsyncServer;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpServerTransportProviderBase;
import io.modelcontextprotocol.spec.McpStatelessServerTransport;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.LazyInitializationExcludeFilter;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@SpringBootApplication
public class ShaftMcpApplication {

    /**
     * Blank when unset so {@link McpToolsets#resolve} still honors {@code SHAFT_MCP_TOOLSETS}.
     * {@code new ShaftMcpApplication()} leaves this unset and exposes every toolset.
     */
    @Autowired(required = false)
    private @Nullable Environment environment;

    /**
     * The main entry point for the ShaftMcpApplication.
     * @param args command-line arguments
     */
	public static void main(String[] args) throws IOException {
        // Logback prints version status before logback-spring.xml is read.
        if (System.getProperty("logback.statusListenerClass") == null) {
            System.setProperty(
                    "logback.statusListenerClass",
                    "ch.qos.logback.core.status.NopStatusListener");
        }
        if (args.length > 0 && ("--appcds-warmup".equals(args[0]) || "--version".equals(args[0]))) {
            String ver = ShaftMcpApplication.class.getPackage().getImplementationVersion();
            System.out.println("shaft-mcp " + (ver == null ? "dev" : ver));
            return;
        }
        if (args.length > 0 && "doctor".equalsIgnoreCase(args[0])) {
            int exitCode = DoctorCli.run(Arrays.copyOfRange(args, 1, args.length));
            if (exitCode != 0) {
                System.exit(exitCode);
            }
            return;
        }
        if (args.length > 0 && "capture".equalsIgnoreCase(args[0])) {
            int exitCode = CaptureCli.run(
                    Arrays.copyOfRange(args, 1, args.length),
                    captureLaunchPrefix());
            if (exitCode != 0) {
                System.exit(exitCode);
            }
            return;
        }
        new SpringApplication(ShaftMcpApplication.class).run(args);
	}

    /**
     * Registers the ShaftService tool callbacks ({@code shaft.mcp.toolsets} / {@code SHAFT_MCP_TOOLSETS}).
     * for japicmp while Spring injects the full 19-service {@code @Bean} overload below.
     *
     * @param engineService core engine lifecycle service
     * @param browserService browser actions service
     * @param elementService element actions service
     * @param mobileService mobile actions service
     * @param captureService recording/capture service
     * @param doctorService diagnostics service
     * @param traceService trace/report service
     * @param healerService healer service
     * @param guideService user-guide service
     * @param shaftProjectService project scaffolding service
     * @param testAutomationService codegen and test automation service
     * @param codingPartnerService coding-partner service
     * @param autobotService autobot service
     * @param plannerService explorer/planner service
     * @param infrastructureMcpService infrastructure provisioning service
     * @param designService design-stage service
     * @return filtered Spring AI tool callbacks across all 20 services
     */
    public List<ToolCallback> shaftTools(
            EngineService engineService,
            BrowserService browserService,
            ElementService elementService,
            MobileService mobileService,
            CaptureService captureService,
            DoctorService doctorService,
            TraceService traceService,
            HealerService healerService,
            GuideService guideService,
            ShaftProjectService shaftProjectService,
            TestAutomationService testAutomationService,
            CodingPartnerService codingPartnerService,
            AutobotService autobotService,
            PlannerService plannerService,
            InfrastructureMcpService infrastructureMcpService,
            DesignService designService) {
        return shaftTools(
                engineService,
                browserService,
                elementService,
                mobileService,
                captureService,
                doctorService,
                traceService,
                healerService,
                guideService,
                shaftProjectService,
                testAutomationService,
                codingPartnerService,
                autobotService,
                plannerService,
                infrastructureMcpService,
                designService,
                new ApiMcpService(),
                new DatabaseMcpService(),
                new DesktopMcpService(),
                new TerminalFileMcpService());
    }

    /**
     * Registers all 20 SHAFT MCP service callbacks across the 6 supported surfaces (compatibility overload).
     *
     * @return filtered Spring AI tool callbacks
     */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    public List<ToolCallback> shaftTools(
            EngineService engineService,
            BrowserService browserService,
            ElementService elementService,
            MobileService mobileService,
            CaptureService captureService,
            DoctorService doctorService,
            TraceService traceService,
            HealerService healerService,
            GuideService guideService,
            ShaftProjectService shaftProjectService,
            TestAutomationService testAutomationService,
            CodingPartnerService codingPartnerService,
            AutobotService autobotService,
            PlannerService plannerService,
            InfrastructureMcpService infrastructureMcpService,
            DesignService designService,
            ApiMcpService apiMcpService,
            DatabaseMcpService databaseMcpService,
            DesktopMcpService desktopMcpService,
            TerminalFileMcpService terminalFileMcpService) {
        return shaftTools(
                engineService,
                browserService,
                elementService,
                mobileService,
                captureService,
                doctorService,
                traceService,
                healerService,
                guideService,
                shaftProjectService,
                testAutomationService,
                codingPartnerService,
                autobotService,
                plannerService,
                infrastructureMcpService,
                designService,
                apiMcpService,
                databaseMcpService,
                desktopMcpService,
                terminalFileMcpService,
                new PropertiesMcpService(),
                new VisualMcpService());
    }

    /**
     * 22-arg compatibility overload bridging Wave 2 callers to the 23-service Spring Boot bean.
     *
     * @return filtered Spring AI tool callbacks
     */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    public List<ToolCallback> shaftTools(
            EngineService engineService,
            BrowserService browserService,
            ElementService elementService,
            MobileService mobileService,
            CaptureService captureService,
            DoctorService doctorService,
            TraceService traceService,
            HealerService healerService,
            GuideService guideService,
            ShaftProjectService shaftProjectService,
            TestAutomationService testAutomationService,
            CodingPartnerService codingPartnerService,
            AutobotService autobotService,
            PlannerService plannerService,
            InfrastructureMcpService infrastructureMcpService,
            DesignService designService,
            ApiMcpService apiMcpService,
            DatabaseMcpService databaseMcpService,
            DesktopMcpService desktopMcpService,
            TerminalFileMcpService terminalFileMcpService,
            PropertiesMcpService propertiesMcpService,
            VisualMcpService visualMcpService) {
        return shaftTools(
                engineService,
                browserService,
                elementService,
                mobileService,
                captureService,
                doctorService,
                traceService,
                healerService,
                guideService,
                shaftProjectService,
                testAutomationService,
                codingPartnerService,
                autobotService,
                plannerService,
                infrastructureMcpService,
                designService,
                apiMcpService,
                databaseMcpService,
                desktopMcpService,
                terminalFileMcpService,
                propertiesMcpService,
                visualMcpService,
                new GatewayMcpService());
    }

    /**
     * Registers all 23 SHAFT MCP service callbacks (22 domain services + lazy gateway),
     * preserving this direct-instance overload for binary compatibility while Spring wires
     * the lazy {@link ObjectProvider} {@code @Bean} overload below.
     *
     * @return filtered Spring AI tool callbacks
     */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    public List<ToolCallback> shaftTools(
            EngineService engineService,
            BrowserService browserService,
            ElementService elementService,
            MobileService mobileService,
            CaptureService captureService,
            DoctorService doctorService,
            TraceService traceService,
            HealerService healerService,
            GuideService guideService,
            ShaftProjectService shaftProjectService,
            TestAutomationService testAutomationService,
            CodingPartnerService codingPartnerService,
            AutobotService autobotService,
            PlannerService plannerService,
            InfrastructureMcpService infrastructureMcpService,
            DesignService designService,
            ApiMcpService apiMcpService,
            DatabaseMcpService databaseMcpService,
            DesktopMcpService desktopMcpService,
            TerminalFileMcpService terminalFileMcpService,
            PropertiesMcpService propertiesMcpService,
            VisualMcpService visualMcpService,
            GatewayMcpService gatewayMcpService) {
        return McpToolsets.exposeCallbacksForServices(
                selectedToolsets(),
                environment == null ? null : environment.getProperty("shaft.mcp.readOnly"),
                List.of(
                engineService,
                browserService,
                elementService,
                mobileService,
                captureService,
                doctorService,
                traceService,
                healerService,
                guideService,
                shaftProjectService,
                testAutomationService,
                codingPartnerService,
                autobotService,
                plannerService,
                infrastructureMcpService,
                designService,
                apiMcpService,
                databaseMcpService,
                desktopMcpService,
                terminalFileMcpService,
                propertiesMcpService,
                visualMcpService,
                gatewayMcpService));
	}

    /**
     * Registers selected SHAFT MCP service callbacks lazily via {@link ObjectProvider},
     * avoiding eager instantiation of unselected domain {@code @Service} beans in default
     * {@code gateway} mode while preserving the public direct-instance overloads for {@code japicmp}.
     *
     * @return filtered Spring AI tool callbacks
     */
    @Bean
    @SuppressWarnings("PMD.ExcessiveParameterList")
    public List<ToolCallback> shaftTools(
            ObjectProvider<EngineService> engineService,
            ObjectProvider<BrowserService> browserService,
            ObjectProvider<ElementService> elementService,
            ObjectProvider<MobileService> mobileService,
            ObjectProvider<CaptureService> captureService,
            ObjectProvider<DoctorService> doctorService,
            ObjectProvider<TraceService> traceService,
            ObjectProvider<HealerService> healerService,
            ObjectProvider<GuideService> guideService,
            ObjectProvider<ShaftProjectService> shaftProjectService,
            ObjectProvider<TestAutomationService> testAutomationService,
            ObjectProvider<CodingPartnerService> codingPartnerService,
            ObjectProvider<AutobotService> autobotService,
            ObjectProvider<PlannerService> plannerService,
            ObjectProvider<InfrastructureMcpService> infrastructureMcpService,
            ObjectProvider<DesignService> designService,
            ObjectProvider<ApiMcpService> apiMcpService,
            ObjectProvider<DatabaseMcpService> databaseMcpService,
            ObjectProvider<DesktopMcpService> desktopMcpService,
            ObjectProvider<TerminalFileMcpService> terminalFileMcpService,
            ObjectProvider<PropertiesMcpService> propertiesMcpService,
            ObjectProvider<VisualMcpService> visualMcpService,
            GatewayMcpService gatewayMcpService) {
        Map<String, Supplier<?>> suppliers = Map.ofEntries(
                Map.entry("engine", engineService::getObject),
                Map.entry("browser", browserService::getObject),
                Map.entry("element", elementService::getObject),
                Map.entry("mobile", mobileService::getObject),
                Map.entry("capture", captureService::getObject),
                Map.entry("doctor", doctorService::getObject),
                Map.entry("trace", traceService::getObject),
                Map.entry("healer", healerService::getObject),
                Map.entry("guide", guideService::getObject),
                Map.entry("project", shaftProjectService::getObject),
                Map.entry("test-automation", testAutomationService::getObject),
                Map.entry("coding-partner", codingPartnerService::getObject),
                Map.entry("autobot", autobotService::getObject),
                Map.entry("planner", plannerService::getObject),
                Map.entry("infrastructure", infrastructureMcpService::getObject),
                Map.entry("design", designService::getObject),
                Map.entry("api", apiMcpService::getObject),
                Map.entry("db", databaseMcpService::getObject),
                Map.entry("desktop", desktopMcpService::getObject),
                Map.entry("cli", terminalFileMcpService::getObject),
                Map.entry("properties", propertiesMcpService::getObject),
                Map.entry("visual", visualMcpService::getObject),
                Map.entry("gateway", () -> gatewayMcpService));
        return McpToolsets.exposeCallbacksForServiceSuppliers(
                selectedToolsets(),
                environment == null ? null : environment.getProperty("shaft.mcp.readOnly"),
                suppliers);
    }

    private String selectedToolsets() {
        if (environment == null) {
            return "all";
        }
        String configured = environment.getProperty("shaft.mcp.toolsets");
        return configured == null ? "" : configured;
    }

    /**
     * Drops {@code @McpTool} specs whose service is outside {@code shaft.mcp.toolsets} and removes
     * the top-level {@code $schema} dialect URL from every exposed input schema.
     */
    @Bean
    static BeanPostProcessor shaftMcpExposedToolSpecs(Environment environment) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (!"toolSpecs".equals(beanName) || !(bean instanceof List<?> specs)) {
                    return bean;
                }
                return McpToolsets.exposeToolSpecs(
                        environment.getProperty("shaft.mcp.toolsets"),
                        environment.getProperty("shaft.mcp.readOnly"),
                        specs);
            }
        };
    }

    /**
     * Keeps Spring AI MCP server and transport lifecycle beans eager when
     * {@code spring.main.lazy-initialization=true} is active (#8792): stdio mode needs
     * {@link McpSyncServer}/{@link McpAsyncServer} instantiated to start its non-daemon stdin
     * reader thread, and Streamable/Stateless HTTP transports need the server bean instantiated to
     * bind their session factory before the first request, while unselected domain {@code @Service}
     * beans stay lazy (#8754).
     */
    @Bean
    static LazyInitializationExcludeFilter shaftMcpServerEagerInitialization() {
        LazyInitializationExcludeFilter byType = LazyInitializationExcludeFilter.forBeanTypes(
                McpSyncServer.class,
                McpAsyncServer.class,
                McpStatelessSyncServer.class,
                McpStatelessAsyncServer.class,
                McpServer.class,
                McpServerTransportProviderBase.class,
                McpStatelessServerTransport.class);
        return (beanName, beanDefinition, beanType) ->
                byType.isExcluded(beanName, beanDefinition, beanType)
                        || "mcpModernStdioTransportLifecycle".equals(beanName)
                        || "webMvcModernServerTransportLifecycle".equals(beanName);
    }

    private static List<String> captureLaunchPrefix() throws IOException {
        return captureLaunchPrefix(
                ProcessHandle.current().info().arguments().orElse(new String[0]),
                ManagementFactory.getRuntimeMXBean().getClassPath());
    }

    /**
     * Builds the relaunch command from explicit launch inputs: the current JVM's launch shape is
     * not a reliable signal inside tests, where Surefire forks through a manifest-only booter jar
     * ({@code -jar surefirebooter*.jar}) instead of the multi-entry classpath dev/IDE runs use.
     */
    private static List<String> captureLaunchPrefix(String[] processArguments, String classPath) throws IOException {
        String javaCommand = ProcessHandle.current().info().command().orElse("java");
        for (int index = 0; index + 1 < processArguments.length; index++) {
            if ("-jar".equals(processArguments[index])) {
                return List.of(javaCommand, "-jar", processArguments[index + 1], "capture");
            }
        }
        String[] classPathEntries = classPath.split(Pattern.quote(File.pathSeparator), -1);
        if (classPathEntries.length == 1) {
            Path executable = Path.of(classPathEntries[0]).toAbsolutePath().normalize();
            if (Files.isRegularFile(executable) && executable.getFileName().toString().endsWith(".jar")) {
                return List.of(javaCommand, "-jar", executable.toString(), "capture");
            }
        }
        try {
            Path application = Path.of(ShaftMcpApplication.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(application) && application.getFileName().toString().endsWith(".jar")) {
                return List.of(javaCommand, "-jar", application.toString(), "capture");
            }
        } catch (Exception ignored) {
            // Development and test runs use the current classpath below.
        }
        return List.of(javaCommand,
                "@" + writeLaunchArgsFile(absoluteClassPath(classPath), CaptureCli.class.getName()));
    }

    private static String absoluteClassPath(String classPath) {
        return Arrays.stream(classPath.split(Pattern.quote(File.pathSeparator), -1))
                .map(entry -> Path.of(entry).toAbsolutePath().normalize().toString())
                .collect(Collectors.joining(File.pathSeparator));
    }

    /**
     * Writes a Java {@code @argfile} for relaunching with the given classpath: passed inline on
     * Windows, hundreds of runtime jar paths can exceed the ~32K CreateProcess command-line limit
     * ("The filename or extension is too long"), which fails the capture daemon relaunch before it
     * starts. Only reached when this JVM itself wasn't started with {@code -jar} (dev/IDE runs).
     */
    private static Path writeLaunchArgsFile(String classpath, String mainClass) throws IOException {
        Path argsFile = Files.createTempFile("shaft-mcp-capture-launch-", ".args");
        argsFile.toFile().deleteOnExit();
        Files.writeString(argsFile,
                "-cp" + System.lineSeparator()
                        + argFileQuote(classpath) + System.lineSeparator()
                        + mainClass + System.lineSeparator(),
                StandardCharsets.UTF_8);
        return argsFile.toAbsolutePath().normalize();
    }

    /**
     * Quotes one Java @argfile line: backslashes become forward slashes (the argfile parser
     * treats backslashes as escapes) and embedded quotes are escaped.
     */
    private static String argFileQuote(String value) {
        return '"' + value.replace("\\", "/").replace("\"", "\\\"") + '"';
    }
}
