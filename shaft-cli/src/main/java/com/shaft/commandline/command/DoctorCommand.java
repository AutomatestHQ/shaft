package com.shaft.commandline.command;

import com.shaft.commandline.runtime.ConnectionFactory;
import com.shaft.commandline.runtime.McpConnector;
import com.shaft.commandline.runtime.ToolInvoker;
import com.shaft.commandline.runtime.ToolOptions;
import com.shaft.commandline.util.Json;
import com.shaft.doctor.cli.DoctorCli;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;
import picocli.CommandLine.Unmatched;
import tools.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

/**
 * Curated doctor shortcuts across trace analysis, Allure failure triage, fix suggestions, and labels (#8339).
 */
@Command(mixinStandardHelpOptions = true,
        name = "doctor", description = "Failure triage/repair/env preflight: analyze | analyze-allure | analyze-trace | suggest | local-ai-status | cause-label | env | desktop-bench | propose-fix | publish-draft-pr. For local infrastructure readiness use `shaft setup doctor`.")
public final class DoctorCommand implements Callable<Integer> {

    static final Map<String, String> ACTIONS = Map.of(
            "analyze", "doctor_analyze_trace",
            "analyze-trace", "doctor_analyze_trace",
            "analyze-allure", "doctor_analyze_failed_allure",
            "suggest", "doctor_suggest_fix",
            "local-ai-status", "doctor_managed_local_ai_status",
            "cause-label", "doctor_cause_label",
            "env", "doctor_env_preflight");

    static final String DOCUMENTED_ACTIONS =
            "analyze | analyze-allure | analyze-trace | suggest | local-ai-status | cause-label | env | desktop-bench | propose-fix | publish-draft-pr";

    @Parameters(index = "0", paramLabel = "ACTION", description = "analyze | analyze-allure | analyze-trace | suggest | local-ai-status | cause-label | env | desktop-bench | propose-fix | publish-draft-pr")
    private String action = "";

    @Parameters(index = "1..*", paramLabel = "key=value", description = "Path, results directory, or key=value pairs.")
    private List<String> keyValues = new ArrayList<>();

    @Option(names = "--results-dir", description = "Allure results directory for analyze-allure / analyze")
    private @Nullable String resultsDir;

    private static final Set<String> BOOL_FLAGS = Set.of("include-screenshots", "include-page-snapshots",
            "ai", "ai-cache", "approve", "override-failed-validation", "approve-network-validation");

    @Mixin
    private ToolOptions options = new ToolOptions();

    @Unmatched
    private List<String> unmatched = new ArrayList<>();

    @SuppressWarnings("NullAway.Init")
    @Spec
    private CommandSpec spec;

    private final McpConnector factory;

    /** Uses the real connection factory. */
    public DoctorCommand() {
        this(new ConnectionFactory());
    }

    /** @param factory the connection factory */
    public DoctorCommand(McpConnector factory) {
        this.factory = factory;
    }

    @Override
    public Integer call() {
        String normalized = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        if ("propose-fix".equals(normalized) || "publish-draft-pr".equals(normalized)) {
            return invokeDoctorCli(normalized);
        }
        if ("desktop-bench".equals(normalized)) {
            return emitDesktopBench();
        }
        if (!unmatched.isEmpty()) {
            spec.commandLine().getErr().println("Unknown option(s): " + String.join(" ", unmatched));
            return 2;
        }
        return invokeMcpDoctor(normalized);
    }

    private int invokeMcpDoctor(String normalized) {
        String tool = AliasSupport.resolve(ACTIONS, normalized, "doctor", spec.commandLine().getErr());
        if (tool == null) {
            String suggestion = closestAction(normalized);
            if (suggestion != null) {
                spec.commandLine().getErr().println("Did you mean `" + suggestion + "`?");
            }
            spec.commandLine().getErr().println("Doctor CLI actions also include propose-fix and publish-draft-pr.");
            return 2;
        }
        List<String> forwarded = new ArrayList<>(keyValues);
        if ("analyze".equals(normalized) && shouldRouteToAllure()) {
            tool = "doctor_analyze_failed_allure";
        }
        String resolvedResults = resolveResultsDir();
        if ("doctor_analyze_failed_allure".equals(tool)
                && !resolvedResults.isBlank()
                && forwarded.stream().noneMatch(s -> s.startsWith("allureResultPaths="))) {
            forwarded.removeIf(s -> !s.contains("="));
            forwarded.add("allureResultPaths=" + Json.MAPPER.writeValueAsString(List.of(resolvedResults)));
        }
        return ToolInvoker.invoke(factory, tool, options, forwarded, false,
                spec.commandLine().getOut(), spec.commandLine().getErr());
    }

    private int emitDesktopBench() {
        long start = System.nanoTime();
        java.util.concurrent.atomic.AtomicReference<Map<String, Object>> report = new java.util.concurrent.atomic.AtomicReference<>();
        Map<String, Object> card = com.shaft.doctor.DoctorTimeoutEnvelope.run(
                "desktop-bench", com.shaft.doctor.DoctorTimeoutEnvelope.DEFAULT_TIMEOUT, () -> {
            report.set(com.shaft.doctor.DesktopBenchReport.summarize(Map.of(
                    "capture", List.of(System.nanoTime() - start),
                    "osPredicate", List.of(1L))));
            return report.get() != null;
        });
        if (!"PASS".equals(card.get("status"))) {
            spec.commandLine().getOut().println(Json.MAPPER.writeValueAsString(card));
            return 1;
        }
        spec.commandLine().getOut().println(Json.MAPPER.writeValueAsString(report.get()));
        return 0;
    }

    static @Nullable String closestAction(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String needle = raw.trim().toLowerCase(Locale.ROOT);
        String best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (String candidate : documentedActionNames()) {
            int distance = levenshtein(needle, candidate);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = candidate;
            }
        }
        return bestDistance <= 2 ? best : null;
    }

    static List<String> documentedActionNames() {
        LinkedHashSet<String> names = new LinkedHashSet<>(ACTIONS.keySet());
        names.add("desktop-bench");
        names.add("propose-fix");
        names.add("publish-draft-pr");
        return List.copyOf(names);
    }

    private static int levenshtein(String left, String right) {
        int[] previous = new int[right.length() + 1];
        int[] current = new int[right.length() + 1];
        for (int j = 0; j <= right.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= left.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int cost = left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[right.length()];
    }

    private int invokeDoctorCli(String sub) {
        List<String> argv = new ArrayList<>(List.of(sub));
        if (options.argsJson != null && !options.argsJson.isBlank()) {
            JsonNode tree = Json.MAPPER.readTree(options.argsJson);
            if (tree.isObject()) {
                tree.properties().forEach(e -> addCliJsonValue(argv, e.getKey(), e.getValue()));
            }
        }
        boolean expectingFlagValue = false;
        for (String tok : orderedCliTokens(sub)) {
            expectingFlagValue = appendCliTok(argv, tok, expectingFlagValue);
        }
        return DoctorCli.run(argv.toArray(new String[0]), spec.commandLine().getOut(), spec.commandLine().getErr());
    }

    private List<String> orderedCliTokens(String sub) {
        var parseResult = spec.commandLine().getParseResult();
        if (parseResult == null) {
            return List.of();
        }
        List<String> raw = parseResult.originalArgs();
        List<String> tokens = new ArrayList<>(raw.size());
        boolean skippedAction = false;
        Set<String> valueOptions = Set.of("--results-dir", "--args", "--session");
        Set<String> boolOptions = Set.of("--json", "--stdio-ok", "--stateless", "--compact",
                "--refs-only", "--auto-session", "--headed", "--headless");
        for (int i = 0; i < raw.size(); i++) {
            String tok = raw.get(i);
            if (!skippedAction && tok.trim().toLowerCase(Locale.ROOT).equals(sub)) {
                skippedAction = true;
                continue;
            }
            if (valueOptions.contains(tok)) {
                i++;
                continue;
            }
            if (boolOptions.contains(tok)
                    || valueOptions.stream().anyMatch(o -> tok.startsWith(o + "="))
                    || boolOptions.stream().anyMatch(o -> tok.startsWith(o + "="))) {
                continue;
            }
            tokens.add(tok);
        }
        return tokens;
    }

    private static boolean appendCliTok(List<String> argv, String tok, boolean expectingFlagValue) {
        if (expectingFlagValue) {
            argv.add(tok);
            return false;
        }
        int eq = tok.indexOf('=');
        if (tok.startsWith("--")) {
            if (eq > 2) {
                addCliKv(argv, tok.substring(2, eq), tok.substring(eq + 1));
                return false;
            }
            argv.add(tok);
            String flagName = tok.substring(2).toLowerCase(Locale.ROOT);
            return !BOOL_FLAGS.contains(flagName);
        }
        if (eq > 0) {
            addCliKv(argv, tok.substring(0, eq), tok.substring(eq + 1));
        } else {
            argv.add(tok);
        }
        return false;
    }

    private static void addCliJsonValue(List<String> argv, String rawKey, @Nullable JsonNode valNode) {
        if (valNode == null || valNode.isNull()) {
            return;
        }
        if (valNode.isArray()) {
            for (JsonNode item : valNode) {
                if (item != null && !item.isNull()) {
                    String text = item.isValueNode() ? item.asText("") : Json.MAPPER.writeValueAsString(item);
                    addCliKv(argv, rawKey, text);
                }
            }
            return;
        }
        String text = valNode.isValueNode() ? valNode.asText("") : Json.MAPPER.writeValueAsString(valNode);
        addCliKv(argv, rawKey, text);
    }

    private static void addCliKv(List<String> argv, String rawKey, String val) {
        String flag = rawKey.replaceAll("([a-z0-9])([A-Z])", "$1-$2").replace('_', '-').toLowerCase(Locale.ROOT);
        if (BOOL_FLAGS.contains(flag)) {
            if ("true".equalsIgnoreCase(val)) {
                argv.add("--" + flag);
            }
        } else {
            argv.add("--" + flag);
            argv.add(val);
        }
    }

    private String resolveResultsDir() {
        if (resultsDir != null && !resultsDir.isBlank()) {
            return resultsDir.trim();
        }
        return keyValues.stream().filter(s -> !s.contains("=")).findFirst().orElse("").trim();
    }

    private boolean shouldRouteToAllure() {
        if (resultsDir != null && !resultsDir.isBlank()) {
            return true;
        }
        String firstNonKv = resolveResultsDir();
        if (firstNonKv.isBlank()) {
            return false;
        }
        if (firstNonKv.contains("allure-results")) {
            return true;
        }
        return Files.isDirectory(Path.of(firstNonKv));
    }
}
