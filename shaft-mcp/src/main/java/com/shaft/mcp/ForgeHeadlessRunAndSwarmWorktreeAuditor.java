package com.shaft.mcp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Clean-room auditor remediating {@code forge-cli} (MIT, {@code 75a519ed}) hazards
 * for headless SHAFT CI/MCP runs, artifact drift checks, parallel {@code /swarm}
 * BiDi port/profile isolation, and {@code SIGINT} (exit {@code 130}) checkpoints.
 *
 * <p>Zero external Maven dependencies; compatible with JDK 17 through Java 25.
 */
public final class ForgeHeadlessRunAndSwarmWorktreeAuditor {

    /** Canonical POSIX exit code for interrupted ({@code SIGINT}) headless runs. */
    public static final int SIGINT_EXIT = 130;

    private static final Set<String> BAD_EXTS = Set.of(
            ".env", ".pem", ".key", ".p12", ".pfx", ".jks", ".mp4", ".mov", ".wav", ".mkv");
    private static final Set<String> BAD_BASENAMES = Set.of(
            ".env", "id_rsa", "id_ed25519", "id_ecdsa", "id_dsa");
    private static final Set<String> BAD_BRANCHES = Set.of("forge-task-1", "task-1");
    private static final Pattern FLAG_RE = Pattern.compile(
            "(?i)(?:^|[\\s\"'(\\[])(--yes|--auto-approve|-c|-y)(?:$|=|[\\s\"')\\]])");
    private static final Pattern WINDOWS_DRIVE_RE = Pattern.compile("^[A-Za-z]:");
    private static final Pattern TOKEN_SECRET_RE = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])(sk-[a-z0-9_-]{12,}|(?:gh[opusr]_|github_pat_|glpat-|xox[baprs]-)[a-z0-9_-]{12,}"
                    + "|a[ks]ia[0-9a-z]{16}|aiza[0-9a-z_-]{20,}|eyj[a-z0-9_-]{10,}\\.[a-z0-9_-]{10,}\\.[a-z0-9_-]{10,}"
                    + "|(?:bearer|basic)\\s++[a-z0-9._+/=-]{12,}|-----begin [a-z ]*private key-----)");
    private static final Pattern KV_SECRET_RE = Pattern.compile(
            "(?i)(?:api[_-]?key|password|secret|token)['\"]?\\s*+[=:]\\s*+['\"]?([^\\s'\",;}]{6,})");
    private static final Pattern REDACTED_PLACEHOLDER_RE = Pattern.compile("(?i)^(?:\\*+redacted\\*+|\\*{3,}|<redacted>)$");

    private ForgeHeadlessRunAndSwarmWorktreeAuditor() {
        throw new IllegalStateException("Utility class");
    }

    /** Policy configuration for a headless SHAFT MCP or CI execution run. */
    public record HeadlessRunConfig(
            boolean autoApprove,
            boolean forbidDangerousBash,
            int maxFilesTouched,
            int maxIterations,
            double maxBudgetUsd,
            List<String> allowedPathPrefixes,
            String promptText,
            boolean stripFlagsFromPrompt) {
        /** Defensively copies {@code allowedPathPrefixes} into an immutable list (mapping null items to empty). */
        public HeadlessRunConfig {
            if (allowedPathPrefixes == null) {
                allowedPathPrefixes = List.of();
            } else {
                List<String> copy = new ArrayList<>(allowedPathPrefixes.size());
                for (String prefix : allowedPathPrefixes) {
                    copy.add(prefix == null ? "" : prefix);
                }
                allowedPathPrefixes = List.copyOf(copy);
            }
        }
    }

    /** File-hash snapshot and paths recorded into the Git index for artifact-drift auditing. */
    public record ArtifactSnapshot(Map<String, String> fileHashes, Set<String> archivedToGitIndex) {
        /** Defensively copies {@code fileHashes} and {@code archivedToGitIndex}, rejecting null keys/entries. */
        public ArtifactSnapshot {
            fileHashes = copySnapshotMap(fileHashes);
            archivedToGitIndex = copySnapshotSet(archivedToGitIndex);
        }

        @Override
        public Map<String, String> fileHashes() {
            return Map.copyOf(fileHashes);
        }

        @Override
        public Set<String> archivedToGitIndex() {
            return Set.copyOf(archivedToGitIndex);
        }
    }

    /** Isolation specification for one worker in a parallel {@code /swarm} worktree batch. */
    public record SwarmWorkerSpec(
            String workerId,
            String branchName,
            int bidiPort,
            String browserProfileDir,
            boolean fellBackToEmptyTempDir,
            boolean forcedAutoApprove) {}

    /** Receipt attesting {@code SIGINT} (exit {@code 130}) checkpoint persistence and log hygiene. */
    public record SigintReceipt(
            int exitCode,
            boolean checkpointWritten,
            boolean atomicWrite,
            String fileModeOctal,
            String logContent) {}

    /** Immutable outcome produced by each auditor check. */
    public record AuditResult(boolean pass, List<String> findings) {
        /** Defensively copies {@code findings} into an immutable list. */
        public AuditResult {
            findings = findings == null ? List.of() : List.copyOf(findings);
        }
    }

    /** Audits headless {@code --yes} auto-approval blast-radius limits and prompt flag stripping. */
    public static AuditResult auditHeadlessRun(HeadlessRunConfig config) {
        Objects.requireNonNull(config, "config must not be null");
        List<String> findings = new ArrayList<>();
        if (config.autoApprove()) {
            auditAutoApproveBounds(config, findings);
        }
        if (config.stripFlagsFromPrompt()
                && config.promptText() != null
                && FLAG_RE.matcher(config.promptText()).find()) {
            findings.add("PROMPT_FLAG_STRIP");
        }
        return new AuditResult(findings.isEmpty(), findings);
    }

    /** Audits post-test SUT artifact drift and forbids archiving secrets or heavy media into Git. */
    public static AuditResult auditArtifactDrift(
            ArtifactSnapshot before,
            ArtifactSnapshot after,
            Set<String> restoredPaths,
            Set<String> deletedUntrackedPaths) {
        Objects.requireNonNull(before, "before must not be null");
        Objects.requireNonNull(after, "after must not be null");
        List<String> findings = new ArrayList<>();
        Map<String, String> normBefore = normalizeHashMap(before.fileHashes());
        Map<String, String> normAfter = normalizeHashMap(after.fileHashes());
        Set<String> restored = normalizePathSet(restoredPaths);
        Set<String> deleted = normalizePathSet(deletedUntrackedPaths);
        recordHashDrift(normBefore, normAfter, restored, deleted, findings);
        recordForbiddenArchives(before.archivedToGitIndex(), after.archivedToGitIndex(), findings);
        return new AuditResult(findings.isEmpty(), findings);
    }

    /** Audits parallel {@code /swarm} workers for unique branches, BiDi ports, profiles, and temp/approval safety. */
    public static AuditResult auditSwarmWorktrees(List<SwarmWorkerSpec> workers) {
        if (workers == null || workers.isEmpty()) {
            return new AuditResult(false, List.of("EMPTY_SWARM"));
        }
        List<String> findings = new ArrayList<>();
        Set<String> workerIds = new HashSet<>();
        Set<String> branches = new HashSet<>();
        Set<String> profiles = new HashSet<>();
        Set<Integer> ports = new HashSet<>();
        for (int i = 0; i < workers.size(); i++) {
            auditWorker(workers.get(i), i, workerIds, branches, ports, profiles, findings);
        }
        return new AuditResult(findings.isEmpty(), findings);
    }

    /** Audits {@code SIGINT} (exit {@code 130}) checkpoint atomicity, {@code 0600} mode, and secret scrubbing. */
    public static AuditResult auditSigintCheckpoint(SigintReceipt receipt) {
        Objects.requireNonNull(receipt, "receipt must not be null");
        List<String> findings = new ArrayList<>();
        if (receipt.exitCode() != SIGINT_EXIT) {
            findings.add("INVALID_SIGINT_EXIT:" + receipt.exitCode());
        }
        if (!receipt.checkpointWritten()) {
            findings.add("MISSING_CHECKPOINT");
        }
        if (!receipt.atomicWrite()) {
            findings.add("NON_ATOMIC_CHECKPOINT");
        }
        if (!"0600".equals(receipt.fileModeOctal())) {
            findings.add("INSECURE_MODE:" + receipt.fileModeOctal());
        }
        if (receipt.logContent() != null && containsUnredactedSecret(receipt.logContent())) {
            findings.add("UNREDACTED_SECRET");
        }
        return new AuditResult(findings.isEmpty(), findings);
    }

    private static void auditAutoApproveBounds(HeadlessRunConfig config, List<String> findings) {
        if (!config.forbidDangerousBash()) {
            findings.add("UNSAFE_AUTO_APPROVE");
        }
        if (config.maxFilesTouched() <= 0) {
            findings.add("UNBOUNDED_FILES");
        }
        if (config.maxIterations() <= 0) {
            findings.add("UNBOUNDED_ITERATIONS");
        }
        if (config.maxBudgetUsd() <= 0.0 || !Double.isFinite(config.maxBudgetUsd())) {
            findings.add("UNBOUNDED_BUDGET");
        }
        if (!allPrefixesBounded(config.allowedPathPrefixes())) {
            findings.add("UNBOUNDED_PATHS");
        }
    }

    private static boolean allPrefixesBounded(List<String> prefixes) {
        if (prefixes.isEmpty()) {
            return false;
        }
        for (String prefix : prefixes) {
            if (!isBoundedPrefix(prefix)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isBoundedPrefix(String raw) {
        if (raw == null || hasDisallowedPrefixChars(raw)) {
            return false;
        }
        String slashed = raw.trim().replace('\\', '/');
        if (slashed.isEmpty() || slashed.startsWith("/") || WINDOWS_DRIVE_RE.matcher(slashed).find()) {
            return false;
        }
        if (hasParentSegment(slashed)) {
            return false;
        }
        String normalized = normalizePath(slashed);
        return !normalized.isEmpty() && !".".equals(normalized) && !hasParentSegment(normalized);
    }

    private static boolean hasDisallowedPrefixChars(String raw) {
        return raw.indexOf('\0') >= 0 || raw.indexOf('*') >= 0 || raw.indexOf('?') >= 0;
    }

    private static boolean hasParentSegment(String normalized) {
        for (String segment : normalized.split("/", -1)) {
            if ("..".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsUnredactedSecret(String logContent) {
        if (TOKEN_SECRET_RE.matcher(logContent).find()) {
            return true;
        }
        Matcher kv = KV_SECRET_RE.matcher(logContent);
        while (kv.find()) {
            if (!REDACTED_PLACEHOLDER_RE.matcher(kv.group(1)).matches()) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, String> copySnapshotMap(Map<String, String> raw) {
        if (raw == null) {
            return Map.of();
        }
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                throw new IllegalArgumentException("INVALID_SNAPSHOT_ENTRY: null key or hash");
            }
        }
        return Map.copyOf(raw);
    }

    private static Set<String> copySnapshotSet(Set<String> raw) {
        if (raw == null) {
            return Set.of();
        }
        for (String item : raw) {
            if (item == null) {
                throw new IllegalArgumentException("INVALID_SNAPSHOT_PATH: null");
            }
        }
        return Set.copyOf(raw);
    }

    private static Map<String, String> normalizeHashMap(Map<String, String> hashes) {
        Map<String, String> normalized = new TreeMap<>();
        for (Map.Entry<String, String> entry : hashes.entrySet()) {
            String key = normalizePath(entry.getKey());
            if (normalized.putIfAbsent(key, entry.getValue()) != null) {
                throw new IllegalArgumentException("INVALID_SNAPSHOT_ENTRY: duplicate normalized path: " + key);
            }
        }
        return normalized;
    }

    private static Set<String> normalizePathSet(Set<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new HashSet<>();
        for (String path : paths) {
            if (path != null) {
                normalized.add(normalizePath(path));
            }
        }
        return normalized;
    }

    private static String normalizePath(String raw) {
        String s = raw.trim().replace('\\', '/');
        boolean absolute = s.startsWith("/");
        Deque<String> stack = new ArrayDeque<>();
        for (String seg : s.split("/", -1)) {
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg) && !stack.isEmpty() && !"..".equals(stack.peekLast())) {
                stack.removeLast();
            } else if (!("..".equals(seg) && absolute)) {
                stack.addLast(seg);
            }
        }
        String joined = String.join("/", stack);
        if (absolute) {
            return "/" + joined;
        }
        return joined;
    }

    private static void recordHashDrift(
            Map<String, String> before,
            Map<String, String> after,
            Set<String> restored,
            Set<String> deleted,
            List<String> findings) {
        for (Map.Entry<String, String> entry : after.entrySet()) {
            String path = entry.getKey();
            if (!before.containsKey(path) && !deleted.contains(path)) {
                findings.add("UNTRACKED_DRIFT:" + path);
            } else if (before.containsKey(path)
                    && !Objects.equals(before.get(path), entry.getValue())
                    && !restored.contains(path)) {
                findings.add("MODIFIED_DRIFT:" + path);
            }
        }
        for (String path : before.keySet()) {
            if (!after.containsKey(path) && !restored.contains(path)) {
                findings.add("DELETED_DRIFT:" + path);
            }
        }
    }

    private static void recordForbiddenArchives(
            Set<String> beforeIndex, Set<String> afterIndex, List<String> findings) {
        Set<String> normalizedPaths = new TreeSet<>();
        for (String path : beforeIndex) {
            normalizedPaths.add(normalizePath(path));
        }
        for (String path : afterIndex) {
            normalizedPaths.add(normalizePath(path));
        }
        for (String normalized : normalizedPaths) {
            if (isForbiddenArchivePath(normalized)) {
                findings.add("FORBIDDEN_GIT_ARCHIVE:" + normalized);
            }
        }
    }

    private static boolean isForbiddenArchivePath(String normalized) {
        String lower = normalized.toLowerCase(Locale.ROOT);
        int slash = lower.lastIndexOf('/');
        String base = slash >= 0 ? lower.substring(slash + 1) : lower;
        if (BAD_BASENAMES.contains(base) || base.startsWith(".env.")) {
            return true;
        }
        for (String ext : BAD_EXTS) {
            if (base.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    private static void auditWorker(
            SwarmWorkerSpec worker,
            int index,
            Set<String> workerIds,
            Set<String> branches,
            Set<Integer> ports,
            Set<String> profiles,
            List<String> findings) {
        if (worker == null) {
            findings.add("INVALID_WORKER:" + index);
            return;
        }
        String id = worker.workerId() == null ? "" : worker.workerId().trim();
        if (id.isEmpty()) {
            id = String.valueOf(index);
            findings.add("MISSING_WORKER_ID:" + index);
        } else if (!workerIds.add(id)) {
            findings.add("DUPLICATE_WORKER_ID:" + id);
        }
        auditBranch(worker.branchName(), id, branches, findings);
        if (worker.bidiPort() <= 0 || worker.bidiPort() > 65535) {
            findings.add("INVALID_PORT:" + id);
        } else if (!ports.add(worker.bidiPort())) {
            findings.add("DUPLICATE_PORT:" + id);
        }
        auditProfile(worker.browserProfileDir(), id, profiles, findings);
        if (worker.fellBackToEmptyTempDir()) {
            findings.add("MKDTEMP_FALLBACK:" + id);
        }
        if (worker.forcedAutoApprove()) {
            findings.add("FORCED_AUTO_APPROVE:" + id);
        }
    }

    private static void auditBranch(
            String raw, String workerId, Set<String> seen, List<String> findings) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            findings.add("MISSING_BRANCH:" + workerId);
            return;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        String shortRef = lower.startsWith("refs/heads/") ? lower.substring("refs/heads/".length()) : lower;
        if (shortRef.isEmpty()) {
            findings.add("MISSING_BRANCH:" + workerId);
        } else if (BAD_BRANCHES.contains(shortRef)) {
            findings.add("HARDCODED_BRANCH:" + workerId);
        } else if (!seen.add(shortRef)) {
            findings.add("DUPLICATE_BRANCH:" + workerId);
        }
    }

    private static void auditProfile(
            String raw, String workerId, Set<String> seen, List<String> findings) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            findings.add("MISSING_PROFILE:" + workerId);
            return;
        }
        String normalized = normalizePath(trimmed);
        if (normalized.isEmpty()) {
            findings.add("MISSING_PROFILE:" + workerId);
        } else if (!seen.add(normalized)) {
            findings.add("DUPLICATE_PROFILE:" + workerId);
        }
    }
}
