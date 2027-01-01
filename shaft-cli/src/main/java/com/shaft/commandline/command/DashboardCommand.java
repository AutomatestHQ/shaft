package com.shaft.commandline.command;

import com.shaft.commandline.dashboard.AgentDashboardInspector;
import com.shaft.dashboard.DashboardFacade;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.concurrent.Callable;

/**
 * Thin Picocli bridge for {@code shaft-cli dashboard} delegating execution to
 * {@link com.shaft.dashboard.DashboardFacade}.
 */
@Command(
        mixinStandardHelpOptions = true,
        name = "dashboard",
        subcommands = {
                DashboardCommand.InitThemeSubcommand.class,
                DashboardCommand.InspectSubcommand.class
        },
        description = "Local execution dashboard: web UI on 127.0.0.1, test runner, environment probe, results diff, theme validation, agent inspect, and CI/CD scheduler (--self-test | --validate-theme <path> | init-theme | inspect | --list-schedules | --run-schedule <id> | --generate-allure).")
public final class DashboardCommand implements Callable<Integer> {

    /** Default preferred loopback HTTP port. */
    public static final int DEFAULT_PORT = DashboardFacade.DEFAULT_PORT;

    @Option(names = "--port", defaultValue = "18765",
            description = "Preferred HTTP port (default: 18765; falls back to ephemeral if busy).")
    private int port = DEFAULT_PORT;

    @Option(names = "--bind", defaultValue = "127.0.0.1",
            description = "Bind address (default: 127.0.0.1; non-loopback requires --auth-mode and --auth-config).")
    private String bind = "127.0.0.1";

    @Option(names = "--auth-mode", defaultValue = "loopback",
            description = "Authentication mode: loopback, token, basic, or oidc (default: loopback).")
    private String authMode = "loopback";

    @Option(names = "--auth-config",
            description = "Path to JSON auth configuration file for token, basic, or oidc modes.")
    private @Nullable String authConfig;

    @Option(names = "--theme-config",
            description = "Path to JSON custom brand/theme configuration file.")
    private @Nullable String themeConfig;

    @Option(names = "--validate-theme",
            description = "Strictly validate a custom theme JSON file against WCAG 2.2 AA & SC 1.4.11 and exit.")
    private @Nullable String validateTheme;

    @Option(names = "--no-open",
            description = "Start without opening the default web browser.")
    private boolean noOpen;

    @Option(names = "--repo", defaultValue = ".",
            description = "Target SHAFT/Maven/Gradle repository root path (defaults to current directory).")
    private String repo = ".";

    @Option(names = "--self-test",
            description = "Run isolated HTTP security, catalog, scheduler, and diff self-tests and exit.")
    private boolean selfTest;

    @Option(names = "--list-schedules",
            description = "Print configured pipelines from .shaft-dashboard/schedules.json and exit.")
    private boolean listSchedules;

    @Option(names = "--run-schedule",
            description = "Execute a configured scheduled pipeline headlessly by ID and exit.")
    private @Nullable String runScheduleId;

    @Option(names = "--generate-allure",
            description = "Generate single-file Allure HTML report from workspace results and exit.")
    private boolean generateAllure;

    @Option(names = "--json",
            description = "Emit machine-readable JSON output for CLI modes.")
    private boolean json;

    @SuppressWarnings("NullAway.Init")
    @Spec
    private CommandSpec spec;

    /** Creates the {@code dashboard} CLI subcommand. */
    public DashboardCommand() {
    }

    @Override
    public Integer call() {
        PrintWriter out = spec.commandLine().getOut();
        PrintWriter err = spec.commandLine().getErr();
        if (port < 0 || port > 65535) {
            err.println("Invalid --port value: " + port + " (expected 0..65535)");
            return 2;
        }
        Path repoRoot = resolveRepoRoot(repo);
        Integer oneShotExit = executeOneShotMode(repoRoot, out, err);
        if (oneShotExit != null) {
            return oneShotExit;
        }
        return DashboardFacade.startServerAndBlock(
                repoRoot, port, noOpen, false, bind, authMode,
                optionalPath(authConfig), optionalPath(themeConfig), out, err);
    }

    private @Nullable Integer executeOneShotMode(Path repoRoot, PrintWriter out, PrintWriter err) {
        if (selfTest) {
            return DashboardFacade.runSelfCheck(repoRoot, json, out, err);
        }
        if (generateAllure) {
            return DashboardFacade.executeGenerateAllure(repoRoot, json, out, err);
        }
        if (listSchedules) {
            return DashboardFacade.executeListSchedules(repoRoot, json, out);
        }
        if (runScheduleId != null) {
            return DashboardFacade.executeRunSchedule(repoRoot, runScheduleId, json, out, err);
        }
        if (validateTheme != null) {
            return DashboardFacade.executeValidateTheme(repoRoot, Path.of(validateTheme), json, out, err);
        }
        return null;
    }

    /** Subcommand {@code shaft-cli dashboard init-theme} scaffolding a WCAG 2.2 AA Caliber v2.1 JSON theme (#8872). */
    @Command(
            mixinStandardHelpOptions = true,
            name = "init-theme",
            description = "Scaffold a WCAG 2.2 AA Caliber v2.1 custom theme JSON template.")
    public static final class InitThemeSubcommand implements Callable<Integer> {

        @Option(names = {"-o", "--output"}, defaultValue = "shaft-theme.json",
                description = "Destination JSON file path (default: shaft-theme.json).")
        private String output = "shaft-theme.json";

        @Option(names = "--force",
                description = "Overwrite the destination theme file if it already exists.")
        private boolean force;

        @Option(names = "--json",
                description = "Emit machine-readable JSON output.")
        private boolean json;

        @SuppressWarnings("NullAway.Init")
        @Spec
        private CommandSpec spec;

        /** Creates the {@code init-theme} subcommand. */
        public InitThemeSubcommand() {
        }

        @Override
        public Integer call() {
            return DashboardFacade.executeInitTheme(
                    Path.of(output), force, json,
                    spec.commandLine().getOut(), spec.commandLine().getErr());
        }
    }

    /** Subcommand {@code shaft-cli dashboard inspect} slicing {@code events.ndjson} for AI agents (#8865). */
    @Command(
            mixinStandardHelpOptions = true,
            name = "inspect",
            description = "Inspect a live events.ndjson stream without a browser (summary | failures | heals | diff | gate).")
    public static final class InspectSubcommand implements Callable<Integer> {

        @Option(names = {"-f", "--file"}, required = true,
                description = "Path to events.ndjson file.")
        private String file = "";

        @Option(names = {"-m", "--mode"}, defaultValue = "summary",
                description = "Inspection slice mode: summary, failures, heals, diff, or gate (default: summary).")
        private String mode = "summary";

        @Option(names = "--json",
                description = "Emit machine-readable JSON output.")
        private boolean json;

        @SuppressWarnings("NullAway.Init")
        @Spec
        private CommandSpec spec;

        /** Creates the {@code inspect} subcommand. */
        public InspectSubcommand() {
        }

        @Override
        public Integer call() {
            PrintWriter out = spec.commandLine().getOut();
            PrintWriter err = spec.commandLine().getErr();
            Path target;
            try {
                target = Path.of(file);
            } catch (InvalidPathException e) {
                err.println("Invalid events.ndjson path: " + e.getMessage());
                return 2;
            }
            if (!Files.isRegularFile(target)) {
                err.println("events.ndjson file not found: " + target);
                return 2;
            }
            try {
                AgentDashboardInspector.InspectionReport report = AgentDashboardInspector.inspectFile(target, mode);
                out.print(json ? report.json() + "\n" : report.markdown());
                if ("gate".equals(report.mode()) && !report.gatePassed()) {
                    return 1;
                }
                return 0;
            } catch (IOException e) {
                err.println("Failed to read events.ndjson: " + e.getMessage());
                return 1;
            }
        }
    }

    private static @Nullable Path optionalPath(@Nullable String raw) {
        return (raw == null || raw.isBlank()) ? null : Path.of(raw.trim());
    }

    static Path resolveRepoRoot(String rawRepo) {
        return DashboardFacade.resolveRepoRoot(rawRepo);
    }
}
