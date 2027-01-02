package com.shaft.tools.io.internal;

import com.shaft.properties.internal.ThreadLocalPropertiesManager;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Resolves and writes execution provenance metadata for Allure reports (#8960):
 * {@code executionOrigin}, {@code executionRunId}, {@code generatedAtUtc}, {@code gitCommit},
 * and {@code executor.json}. Uses pure Java file inspection so no subprocess is ever spawned.
 */
public final class AllureProvenanceHelper {
    public static final String ORIGIN_PROPERTY = "shaft.executionOrigin";
    public static final String RUN_ID_PROPERTY = "shaft.executionRunId";

    private static final String DEFAULT_RUN_ID = UUID.randomUUID().toString();
    private static final Pattern HEX_SHA_PATTERN = Pattern.compile("^[0-9a-fA-F]{7,40}$");
    private static final Pattern NON_ORIGIN_CHARS = Pattern.compile("[^a-z0-9._-]+");
    private static final List<String> GIT_COMMIT_ENV_KEYS = List.of(
            "GITHUB_SHA",
            "CI_COMMIT_SHA",
            "GIT_COMMIT",
            "BUILD_VCS_NUMBER"
    );

    private AllureProvenanceHelper() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Immutable snapshot of execution provenance attached to an Allure results directory.
     */
    public record Provenance(
            String executionOrigin,
            String executionRunId,
            String generatedAtUtc,
            String gitCommit,
            String buildUrl
    ) {
        public Provenance(String executionOrigin, String executionRunId, String generatedAtUtc, String gitCommit) {
            this(executionOrigin, executionRunId, generatedAtUtc, gitCommit, "");
        }
    }

    /**
     * Resolves the execution origin from {@value #ORIGIN_PROPERTY}, falling back to {@code CI=true}
     * ({@code ci}) and then {@code cli}.
     */
    public static String resolveExecutionOrigin() {
        return resolveExecutionOrigin(ThreadLocalPropertiesManager.getProperty(ORIGIN_PROPERTY), System.getenv());
    }

    static String resolveExecutionOrigin(@Nullable String explicitOrigin, @Nullable Map<String, String> env) {
        String normalized = normalizeOrigin(explicitOrigin);
        if (!normalized.isEmpty()) {
            return normalized;
        }
        if (env != null && "true".equalsIgnoreCase(trimToEmpty(env.get("CI")))) {
            return "ci";
        }
        return "cli";
    }

    /**
     * Resolves the execution run id from {@value #RUN_ID_PROPERTY}, falling back to a per-JVM UUID.
     */
    public static String resolveExecutionRunId() {
        return resolveExecutionRunId(ThreadLocalPropertiesManager.getProperty(RUN_ID_PROPERTY));
    }

    static String resolveExecutionRunId(@Nullable String explicitRunId) {
        String trimmed = trimToEmpty(explicitRunId);
        return trimmed.isEmpty() ? DEFAULT_RUN_ID : trimmed;
    }

    /**
     * Returns the current UTC timestamp in ISO-8601 format.
     */
    public static String generatedAtUtc() {
        return Instant.now().toString();
    }

    /**
     * Resolves the current git commit SHA from CI environment variables or {@code .git} metadata.
     */
    public static String resolveGitCommit(@Nullable Path repoRoot) {
        return resolveGitCommit(repoRoot, System.getenv());
    }

    static String resolveGitCommit(@Nullable Path repoRoot, @Nullable Map<String, String> env) {
        String fromEnv = resolveGitCommitFromEnv(env);
        if (!fromEnv.isEmpty()) {
            return fromEnv;
        }
        if (repoRoot == null) {
            return "";
        }
        return resolveGitCommitFromDisk(repoRoot);
    }

    static String resolveBuildUrl(@Nullable Map<String, String> env) {
        if (env == null) {
            return "";
        }
        String buildUrl = trimToEmpty(env.get("BUILD_URL"));
        if (!buildUrl.isEmpty()) {
            return buildUrl;
        }
        String ciJobUrl = trimToEmpty(env.get("CI_JOB_URL"));
        if (!ciJobUrl.isEmpty()) {
            return ciJobUrl;
        }
        return buildGitHubRunUrl(env);
    }

    /**
     * Captures the complete provenance snapshot for the current run.
     */
    public static Provenance capture(@Nullable Path repoRoot) {
        Map<String, String> env = System.getenv();
        return new Provenance(
                resolveExecutionOrigin(ThreadLocalPropertiesManager.getProperty(ORIGIN_PROPERTY), env),
                resolveExecutionRunId(ThreadLocalPropertiesManager.getProperty(RUN_ID_PROPERTY)),
                generatedAtUtc(),
                resolveGitCommit(repoRoot, env),
                resolveBuildUrl(env)
        );
    }

    static Map<String, String> provenanceEnvironmentEntries(Provenance provenance) {
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("executionOrigin", provenance.executionOrigin());
        entries.put("executionRunId", provenance.executionRunId());
        entries.put("generatedAtUtc", provenance.generatedAtUtc());
        String commit = trimToEmpty(provenance.gitCommit());
        if (!commit.isEmpty()) {
            entries.put("gitCommit", commit);
        }
        return entries;
    }

    static String buildExecutorJson(Provenance provenance) {
        String origin = provenance.executionOrigin();
        StringBuilder json = new StringBuilder();
        json.append("{\n");
        appendJsonField(json, "name", "SHAFT (" + origin + ")", true);
        appendJsonField(json, "type", origin, true);
        appendJsonField(json, "buildName", provenance.executionRunId(), true);
        String buildUrl = trimToEmpty(provenance.buildUrl());
        appendJsonField(json, "reportName", "SHAFT Execution Report [" + origin + "]", !buildUrl.isEmpty());
        if (!buildUrl.isEmpty()) {
            appendJsonField(json, "buildUrl", buildUrl, false);
        }
        json.append("}\n");
        return json.toString();
    }

    /**
     * Writes {@code executor.json} into the given Allure results directory.
     */
    public static Path writeExecutorJson(Path allureResultsDir, Provenance provenance) throws IOException {
        Path targetDir = allureResultsDir.toAbsolutePath().normalize();
        Files.createDirectories(targetDir);
        Path executorFile = targetDir.resolve("executor.json");
        Files.writeString(executorFile, buildExecutorJson(provenance), StandardCharsets.UTF_8);
        return executorFile;
    }

    private static String normalizeOrigin(@Nullable String explicitOrigin) {
        String trimmed = trimToEmpty(explicitOrigin).toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return "";
        }
        String sanitized = NON_ORIGIN_CHARS.matcher(trimmed).replaceAll("-");
        int start = 0;
        int end = sanitized.length();
        while (start < end && sanitized.charAt(start) == '-') {
            start++;
        }
        while (end > start && sanitized.charAt(end - 1) == '-') {
            end--;
        }
        return sanitized.substring(start, end);
    }

    private static String resolveGitCommitFromEnv(@Nullable Map<String, String> env) {
        if (env == null) {
            return "";
        }
        for (String key : GIT_COMMIT_ENV_KEYS) {
            String candidate = normalizeSha(env.get(key));
            if (!candidate.isEmpty()) {
                return candidate;
            }
        }
        return "";
    }

    private static String resolveGitCommitFromDisk(Path repoRoot) {
        try {
            Path gitDir = resolveGitDir(repoRoot.toAbsolutePath().normalize());
            if (gitDir == null || !Files.isDirectory(gitDir)) {
                return "";
            }
            Path headFile = gitDir.resolve("HEAD");
            if (!Files.isRegularFile(headFile)) {
                return "";
            }
            String headContent = trimToEmpty(Files.readString(headFile, StandardCharsets.UTF_8));
            if (!headContent.startsWith("ref:")) {
                return normalizeSha(headContent);
            }
            String ref = trimToEmpty(headContent.substring("ref:".length()));
            return resolveRefSha(gitDir, ref);
        } catch (IOException | RuntimeException ignored) {
            return "";
        }
    }

    @Nullable
    private static Path resolveGitDir(Path repoRoot) throws IOException {
        Path dotGit = repoRoot.resolve(".git");
        if (Files.isDirectory(dotGit)) {
            return dotGit;
        }
        if (!Files.isRegularFile(dotGit)) {
            return null;
        }
        String pointer = trimToEmpty(Files.readString(dotGit, StandardCharsets.UTF_8));
        if (!pointer.startsWith("gitdir:")) {
            return null;
        }
        String target = trimToEmpty(pointer.substring("gitdir:".length()));
        if (target.isEmpty() || target.indexOf('\0') >= 0) {
            return null;
        }
        Path candidate = Path.of(target);
        return (candidate.isAbsolute() ? candidate : repoRoot.resolve(candidate)).normalize();
    }

    private static String resolveRefSha(Path gitDir, String ref) throws IOException {
        if (!isSafeGitRef(ref)) {
            return "";
        }
        String loose = readLooseRef(gitDir, ref);
        if (!loose.isEmpty()) {
            return loose;
        }
        String packed = readPackedRef(gitDir, ref);
        if (!packed.isEmpty()) {
            return packed;
        }
        Path commonDir = resolveCommonDir(gitDir);
        if (commonDir == null) {
            return "";
        }
        String commonLoose = readLooseRef(commonDir, ref);
        return commonLoose.isEmpty() ? readPackedRef(commonDir, ref) : commonLoose;
    }

    @Nullable
    private static Path resolveCommonDir(Path gitDir) throws IOException {
        Path commonDirFile = gitDir.resolve("commondir");
        if (!Files.isRegularFile(commonDirFile)) {
            return null;
        }
        String raw = trimToEmpty(Files.readString(commonDirFile, StandardCharsets.UTF_8));
        if (raw.isEmpty() || raw.indexOf('\0') >= 0) {
            return null;
        }
        Path candidate = Path.of(raw);
        Path resolved = (candidate.isAbsolute() ? candidate : gitDir.resolve(candidate)).normalize();
        return Files.isDirectory(resolved) ? resolved : null;
    }

    private static String readLooseRef(Path dir, String ref) throws IOException {
        Path refPath = dir.resolve(ref).normalize();
        if (!refPath.startsWith(dir.normalize()) || !Files.isRegularFile(refPath)) {
            return "";
        }
        return normalizeSha(Files.readString(refPath, StandardCharsets.UTF_8));
    }

    private static String readPackedRef(Path dir, String ref) throws IOException {
        Path packedRefs = dir.resolve("packed-refs");
        if (!Files.isRegularFile(packedRefs)) {
            return "";
        }
        String suffix = " " + ref;
        for (String line : Files.readAllLines(packedRefs, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("^")) {
                continue;
            }
            if (trimmed.endsWith(suffix)) {
                return normalizeSha(trimmed.substring(0, trimmed.length() - suffix.length()));
            }
        }
        return "";
    }

    private static boolean isSafeGitRef(String ref) {
        return !ref.isEmpty()
                && ref.indexOf('\0') < 0
                && !ref.startsWith("/")
                && !ref.startsWith("\\")
                && !ref.contains("..")
                && !ref.contains("\\");
    }

    private static String normalizeSha(@Nullable String value) {
        String trimmed = trimToEmpty(value);
        return HEX_SHA_PATTERN.matcher(trimmed).matches() ? trimmed.toLowerCase(Locale.ROOT) : "";
    }

    private static String buildGitHubRunUrl(Map<String, String> env) {
        String server = trimToEmpty(env.get("GITHUB_SERVER_URL"));
        String repo = trimToEmpty(env.get("GITHUB_REPOSITORY"));
        String runId = trimToEmpty(env.get("GITHUB_RUN_ID"));
        if (server.isEmpty() || repo.isEmpty() || runId.isEmpty()) {
            return "";
        }
        return server + "/" + repo + "/actions/runs/" + runId;
    }

    private static void appendJsonField(StringBuilder json, String key, String value, boolean trailingComma) {
        json.append("  \"")
                .append(escapeJson(key))
                .append("\": \"")
                .append(escapeJson(value))
                .append('"');
        if (trailingComma) {
            json.append(',');
        }
        json.append('\n');
    }

    static String escapeJson(@Nullable String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            appendEscapedJsonChar(out, value.charAt(i));
        }
        return out.toString();
    }

    private static void appendEscapedJsonChar(StringBuilder out, char ch) {
        switch (ch) {
            case '\\' -> out.append("\\\\");
            case '"' -> out.append("\\\"");
            case '\b' -> out.append("\\b");
            case '\f' -> out.append("\\f");
            case '\n' -> out.append("\\n");
            case '\r' -> out.append("\\r");
            case '\t' -> out.append("\\t");
            default -> {
                if (ch < 0x20) {
                    out.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                } else {
                    out.append(ch);
                }
            }
        }
    }

    private static String trimToEmpty(@Nullable String value) {
        return value == null ? "" : value.trim();
    }
}
