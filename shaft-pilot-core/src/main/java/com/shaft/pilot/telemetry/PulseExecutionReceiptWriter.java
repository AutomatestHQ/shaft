package com.shaft.pilot.telemetry;

import com.shaft.pilot.json.JsonSchemaValidator;
import com.shaft.pilot.security.RedactionPolicy;
import com.shaft.pilot.security.RedactionResult;
import com.shaft.pilot.security.Redactor;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Emits deterministic, zero-PII, metadata-first SHAFT Pilot Pulse execution summary JSON receipts
 * validated against the versioned {@code shaft-pilot-pulse-summary-1.0.schema.json} contract.
 */
public final class PulseExecutionReceiptWriter {
    /** Schema version emitted in {@code summary_meta.schema_version}. */
    public static final String SCHEMA_VERSION = "1.0";
    /** Producer identifier emitted in {@code summary_meta.producer}. */
    public static final String PRODUCER = "shaft-pilot-core";
    /** Classpath location of the versioned Pulse summary JSON schema. */
    public static final String SCHEMA_RESOURCE = "/schema/shaft-pilot-pulse-summary-1.0.schema.json";
    /** Maximum serialized UTF-8 byte ceiling for metadata-only Pulse payloads (512 KiB). */
    public static final int MAX_PAYLOAD_BYTES = 512 * 1024;

    private static final int MAX_TRACE_CHARS = 4096;
    private static final int MAX_CATEGORY_CHARS = 128;
    private static final int MAX_URI_CHARS = 1024;
    private static final int MAX_NESTING_DEPTH = 16;
    private static final List<String> ALLOWED_URI_SCHEMES = List.of("http://", "https://", "s3://");
    private static final Pattern LONG_BASE64_BLOB = Pattern.compile(
            "(?<![A-Za-z0-9+/_-])[A-Za-z0-9+/_-]{512,}={0,2}(?![A-Za-z0-9+/_=-])");
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "(?i)\\b[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}\\b");
    private static final Pattern UNIX_HOME_PATH = Pattern.compile(
            "/(?:home|Users)/[^/\\s\"'\\\\]+");
    private static final Pattern WINDOWS_USER_PATH = Pattern.compile(
            "(?i)[A-Z]:\\\\Users\\\\[^\\\\\\s\"']+");
    private static final Pattern CONTROL_CHAR = Pattern.compile("\\p{Cntrl}");
    private static final Set<String> RESERVED_SUMMARY_KEYS = Set.of(
            "schema_version",
            "producer",
            "total_tests",
            "passed_tests",
            "failed_tests",
            "retried_tests",
            "skipped_tests",
            "redaction_rules_applied",
            "audit_event_count");
    private static final Comparator<PulseCaseSummary> CASE_ORDER = Comparator
            .comparing(PulseCaseSummary::testFqn)
            .thenComparing(c -> c.outcome().name())
            .thenComparingInt(PulseCaseSummary::retryCount)
            .thenComparingLong(PulseCaseSummary::durationMs)
            .thenComparing(PulseCaseSummary::doctorCategory)
            .thenComparing(PulseCaseSummary::artifactUri)
            .thenComparing(PulseCaseSummary::rawTrace)
            .thenComparing(c -> String.join(",", c.tags()));
    private static final Comparator<PulseHealSuggestion> HEAL_ORDER = Comparator
            .comparing(PulseHealSuggestion::filePath)
            .thenComparingInt(PulseHealSuggestion::lineNumber)
            .thenComparing(PulseHealSuggestion::oldLocator)
            .thenComparing(PulseHealSuggestion::newLocator)
            .thenComparingDouble(PulseHealSuggestion::confidence)
            .thenComparing(PulseHealSuggestion::downstreamPassed);

    private static final ObjectMapper CANONICAL_MAPPER = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();
    private static final JsonNode PACKAGED_SCHEMA = loadPackagedSchema();
    private static final RedactionPolicy DEFAULT_REDACTION_POLICY = new RedactionPolicy(
            Set.of("password", "token", "secret", "authorization", "cookie", "api-key"),
            List.of(),
            List.of());

    private final RedactionPolicy redactionPolicy;

    /**
     * Creates a writer using the default SHAFT Pilot redaction policy.
     */
    public PulseExecutionReceiptWriter() {
        this(DEFAULT_REDACTION_POLICY);
    }

    /**
     * Creates a writer using an explicit redaction policy.
     *
     * @param redactionPolicy redaction policy applied to traces and structured metadata
     */
    public PulseExecutionReceiptWriter(RedactionPolicy redactionPolicy) {
        this.redactionPolicy = Objects.requireNonNull(redactionPolicy, "redactionPolicy");
    }

    /**
     * Loads the packaged versioned JSON schema for Pulse execution summary receipts.
     *
     * @return immutable schema tree
     */
    public static JsonNode schema() {
        return PACKAGED_SCHEMA;
    }

    /**
     * Validates a parsed JSON receipt tree against the packaged schema and metadata-only invariants.
     *
     * @param payload parsed JSON receipt
     * @return validation errors; empty when valid
     */
    public static List<String> validate(JsonNode payload) {
        List<String> errors = new ArrayList<>(JsonSchemaValidator.validate(PACKAGED_SCHEMA, payload));
        if (payload != null && payload.isObject()) {
            byte[] serialized = CANONICAL_MAPPER.writeValueAsBytes(payload);
            if (serialized.length > MAX_PAYLOAD_BYTES) {
                errors.add("$ exceeds 512 KiB metadata-only payload ceiling.");
            }
            JsonNode repoSlugNode = payload.path("repo_slug");
            if (repoSlugNode.isString()) {
                validateRepoSlug(repoSlugNode.asString(""), errors);
            }
            JsonNode artifactUriNode = payload.path("artifact_uri");
            if (artifactUriNode.isString()) {
                validateArtifactUriField("$.artifact_uri", artifactUriNode.asString(""), errors);
            }
            validateCasesMetadata(payload.get("cases"), errors);
            scanEmbeddedMedia("$", payload, errors, 0);
        }
        return List.copyOf(errors);
    }

    /**
     * Serializes a receipt into deterministic, zero-PII JSON validated against the versioned schema.
     *
     * @param receipt execution receipt to serialize
     * @return canonical UTF-8 JSON string
     */
    public String toJson(PulseExecutionReceipt receipt) {
        Objects.requireNonNull(receipt, "receipt");
        String normalizedSlug = normalizeRepoSlug(receipt.repoSlug());
        String runArtifactUri = validateArtifactUri("artifact_uri", receipt.artifactUri());

        Set<String> appliedRules = new TreeSet<>();
        List<Map<String, Object>> casesPayload = buildCasesPayload(receipt.cases(), appliedRules);
        List<Map<String, Object>> healsPayload = buildHealsPayload(receipt.healSuggestions(), appliedRules);
        Map<String, Object> summaryMeta = buildSummaryMeta(receipt, appliedRules);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("artifact_uri", runArtifactUri);
        root.put("cases", casesPayload);
        root.put("commit_sha", sanitizeIdentifier(receipt.commitSha(), 64, appliedRules));
        root.put("duration_ms", receipt.durationMs());
        root.put("external_run_id", sanitizeIdentifier(receipt.externalRunId(), 128, appliedRules));
        root.put("git_branch", sanitizeIdentifier(receipt.gitBranch(), 128, appliedRules));
        root.put("heal_suggestions", healsPayload);
        root.put("pr_number", receipt.prNumber());
        root.put("repo_slug", normalizedSlug);
        root.put("summary_meta", summaryMeta);

        String json = CANONICAL_MAPPER.writeValueAsString(root);
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException(
                    "Serialized Pulse receipt exceeds 512 KiB metadata ceiling (" + utf8.length + " bytes).");
        }
        JsonNode parsed = CANONICAL_MAPPER.readTree(json);
        List<String> errors = validate(parsed);
        if (!errors.isEmpty()) {
            throw new IllegalStateException("Pulse receipt failed schema validation: " + String.join("; ", errors));
        }
        return json;
    }

    /**
     * Writes a deterministic, schema-validated Pulse receipt JSON file to {@code targetPath}.
     *
     * @param targetPath destination JSON file path
     * @param receipt execution receipt to write
     * @return written file path
     * @throws IOException if the target directory or file cannot be written
     */
    public Path writeJson(Path targetPath, PulseExecutionReceipt receipt) throws IOException {
        Objects.requireNonNull(targetPath, "targetPath");
        String json = toJson(receipt);
        Path parent = targetPath.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(targetPath, json + "\n", StandardCharsets.UTF_8);
        return targetPath;
    }

    private List<Map<String, Object>> buildCasesPayload(
            List<PulseCaseSummary> cases, Set<String> appliedRules) {
        List<PulseCaseSummary> ordered = cases.stream().sorted(CASE_ORDER).toList();
        List<Map<String, Object>> payload = new ArrayList<>(ordered.size());
        for (PulseCaseSummary item : ordered) {
            String uri = validateArtifactUri("cases[].artifact_uri", item.artifactUri());
            String trace = redactAndBoundText(item.rawTrace(), MAX_TRACE_CHARS, appliedRules);
            String category = redactAndBoundText(item.doctorCategory(), MAX_CATEGORY_CHARS, appliedRules);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("artifact_uri", uri);
            entry.put("doctor_category", category);
            entry.put("duration_ms", item.durationMs());
            entry.put("outcome", item.outcome().name());
            entry.put("raw_trace", trace);
            entry.put("retry_count", item.retryCount());
            entry.put("tags", sanitizeTags(item.tags(), appliedRules));
            entry.put("test_fqn", sanitizeIdentifier(item.testFqn(), 512, appliedRules));
            payload.add(entry);
        }
        return payload;
    }

    private List<Map<String, Object>> buildHealsPayload(
            List<PulseHealSuggestion> suggestions, Set<String> appliedRules) {
        List<PulseHealSuggestion> ordered = suggestions.stream().sorted(HEAL_ORDER).toList();
        List<Map<String, Object>> payload = new ArrayList<>(ordered.size());
        for (PulseHealSuggestion item : ordered) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("confidence", item.confidence());
            entry.put("downstream_passed", item.downstreamPassed());
            entry.put("file_path", redactAndBoundText(item.filePath(), 512, appliedRules));
            entry.put("heal_evidence_json", sanitizeStructuredMap(item.healEvidence(), appliedRules, 0));
            entry.put("line_number", item.lineNumber());
            entry.put("new_locator", redactAndBoundText(item.newLocator(), 512, appliedRules));
            entry.put("old_locator", redactAndBoundText(item.oldLocator(), 512, appliedRules));
            payload.add(entry);
        }
        return payload;
    }

    private Map<String, Object> buildSummaryMeta(
            PulseExecutionReceipt receipt, Set<String> appliedRules) {
        Map<String, Object> meta = new TreeMap<>();
        Map<String, Object> sanitizedExtra = sanitizeStructuredMap(receipt.extraSummaryMeta(), appliedRules, 0);
        for (Map.Entry<String, Object> entry : sanitizedExtra.entrySet()) {
            if (!RESERVED_SUMMARY_KEYS.contains(entry.getKey())) {
                meta.put(entry.getKey(), entry.getValue());
            }
        }
        int passed = 0;
        int failed = 0;
        int retried = 0;
        int skipped = 0;
        for (PulseCaseSummary item : receipt.cases()) {
            switch (item.outcome()) {
                case PASS -> passed++;
                case FAIL -> failed++;
                case RETRY_PASS -> {
                    passed++;
                    retried++;
                }
                case SKIP -> skipped++;
            }
            if (item.outcome() != PulseCaseOutcome.RETRY_PASS && item.retryCount() > 0) {
                retried++;
            }
        }
        meta.put("audit_event_count", receipt.auditEvents().size());
        meta.put("failed_tests", failed);
        meta.put("passed_tests", passed);
        meta.put("producer", PRODUCER);
        meta.put("redaction_rules_applied", List.copyOf(appliedRules));
        meta.put("retried_tests", retried);
        meta.put("schema_version", SCHEMA_VERSION);
        meta.put("skipped_tests", skipped);
        meta.put("total_tests", receipt.cases().size());
        return meta;
    }

    private List<String> sanitizeTags(List<String> tags, Set<String> appliedRules) {
        List<String> clean = new ArrayList<>(tags.size());
        for (String tag : tags) {
            clean.add(redactAndBoundText(tag, 64, appliedRules));
        }
        return clean;
    }

    private Map<String, Object> sanitizeStructuredMap(
            Map<String, Object> source, Set<String> appliedRules, int depth) {
        requireWithinDepth(depth);
        Map<String, Object> result = new TreeMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = sanitizeIdentifier(entry.getKey(), 128, appliedRules);
            if (!key.isEmpty()) {
                result.put(key, sanitizeStructuredValue(entry.getValue(), appliedRules, depth + 1));
            }
        }
        return result;
    }

    private @Nullable Object sanitizeStructuredValue(
            @Nullable Object value, Set<String> appliedRules, int depth) {
        requireWithinDepth(depth);
        if (value == null || value instanceof Boolean || value instanceof Number) {
            return value;
        }
        if (value instanceof String text) {
            rejectEmbeddedMedia("metadata", text);
            return redactAndBoundText(text, MAX_TRACE_CHARS, appliedRules);
        }
        if (value instanceof Map<?, ?> map) {
            return sanitizeUntypedMap(map, appliedRules, depth + 1);
        }
        if (value instanceof Iterable<?> iterable) {
            List<@Nullable Object> list = new ArrayList<>();
            for (Object item : iterable) {
                list.add(sanitizeStructuredValue(item, appliedRules, depth + 1));
            }
            return list;
        }
        return redactAndBoundText(String.valueOf(value), MAX_TRACE_CHARS, appliedRules);
    }

    private Map<String, @Nullable Object> sanitizeUntypedMap(
            Map<?, ?> map, Set<String> appliedRules, int depth) {
        requireWithinDepth(depth);
        Map<String, @Nullable Object> clean = new TreeMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() != null) {
                String key = sanitizeIdentifier(String.valueOf(entry.getKey()), 128, appliedRules);
                if (!key.isEmpty()) {
                    clean.put(key, sanitizeStructuredValue(entry.getValue(), appliedRules, depth + 1));
                }
            }
        }
        return clean;
    }

    private static void requireWithinDepth(int depth) {
        if (depth > MAX_NESTING_DEPTH) {
            throw new IllegalArgumentException(
                    "Structured Pulse receipt metadata exceeds max nesting depth (" + MAX_NESTING_DEPTH + ").");
        }
    }

    private String redactAndBoundText(String raw, int maxChars, Set<String> appliedRules) {
        if (raw.isEmpty()) {
            return "";
        }
        rejectEmbeddedMedia("text", raw);
        RedactionResult base = Redactor.redactText(raw, redactionPolicy);
        appliedRules.addAll(base.appliedRules());
        String sanitized = applyPiiPatterns(base.redactedText(), appliedRules);
        String normalized = sanitized.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", " ");
        return normalized.length() <= maxChars ? normalized : normalized.substring(0, maxChars);
    }

    private String sanitizeIdentifier(String value, int maxChars, Set<String> appliedRules) {
        String redacted = redactAndBoundText(value, maxChars, appliedRules);
        String normalized = CONTROL_CHAR.matcher(redacted).replaceAll(" ").trim();
        return normalized.length() <= maxChars ? normalized : normalized.substring(0, maxChars);
    }

    private static String applyPiiPatterns(String input, Set<String> appliedRules) {
        String output = replaceAndRecord(input, EMAIL_PATTERN, Redactor.REPLACEMENT, "pii-email", appliedRules);
        output = replaceAndRecord(output, UNIX_HOME_PATH, "/home/" + Redactor.REPLACEMENT, "pii-home-path", appliedRules);
        return replaceAndRecord(
                output, WINDOWS_USER_PATH, "C:\\\\Users\\\\" + Redactor.REPLACEMENT, "pii-home-path", appliedRules);
    }

    private static String replaceAndRecord(
            String input, Pattern pattern, String replacement, String ruleName, Set<String> appliedRules) {
        String updated = pattern.matcher(input).replaceAll(replacement);
        if (!updated.equals(input)) {
            appliedRules.add(ruleName);
        }
        return updated;
    }

    private static String normalizeRepoSlug(String repoSlug) {
        String normalized = repoSlug.trim().toLowerCase(Locale.ROOT);
        if (!isValidRepoSlug(normalized)) {
            throw new IllegalArgumentException("Invalid repo_slug format: " + repoSlug);
        }
        return normalized;
    }

    private static boolean isValidRepoSlug(String slug) {
        if (slug.length() < 3 || slug.length() > 127 || slug.contains("..")) {
            return false;
        }
        String[] segments = slug.split("/", -1);
        for (String segment : segments) {
            if (!isValidSlugSegment(segment)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidSlugSegment(String segment) {
        if (segment.isEmpty() || !isLowerAlphaNum(segment.charAt(0))) {
            return false;
        }
        for (int i = 1; i < segment.length(); i++) {
            char ch = segment.charAt(i);
            if (!isLowerAlphaNum(ch) && ch != '.' && ch != '_' && ch != '-') {
                return false;
            }
        }
        return true;
    }

    private static boolean isLowerAlphaNum(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9');
    }

    private String validateArtifactUri(String field, String uri) {
        String cleaned = uri.trim();
        if (cleaned.isEmpty()) {
            return "";
        }
        String uriError = checkArtifactUriSafety(cleaned, redactionPolicy);
        if (uriError != null) {
            throw new IllegalArgumentException(field + " " + uriError);
        }
        return cleaned;
    }

    private static @Nullable String checkArtifactUriSafety(String uri, RedactionPolicy policy) {
        if (uri.length() > MAX_URI_CHARS) {
            return "exceeds " + MAX_URI_CHARS + " characters.";
        }
        if (CONTROL_CHAR.matcher(uri).find()) {
            return "must not contain control characters.";
        }
        if (containsEmbeddedMedia(uri)) {
            return "must not contain embedded base64 or data URIs.";
        }
        String lower = uri.toLowerCase(Locale.ROOT);
        if (ALLOWED_URI_SCHEMES.stream().noneMatch(lower::startsWith)) {
            return "must use http://, https://, or s3:// metadata-only URI schemes.";
        }
        return checkParsedUriCredentials(uri, policy);
    }

    private static @Nullable String checkParsedUriCredentials(String uri, RedactionPolicy policy) {
        URI parsed;
        try {
            parsed = URI.create(uri);
        } catch (IllegalArgumentException ex) {
            return "is not a valid URI.";
        }
        if (parsed.getRawUserInfo() != null) {
            return "must not include embedded userinfo credentials.";
        }
        if (hasSensitiveUriPart(parsed.getRawQuery(), policy)
                || hasSensitiveUriPart(parsed.getQuery(), policy)
                || hasSensitiveUriPart(parsed.getRawFragment(), policy)
                || hasSensitiveUriPart(parsed.getFragment(), policy)) {
            return "must not include credentials or PII in query or fragment parameters.";
        }
        return null;
    }

    private static boolean hasSensitiveUriPart(@Nullable String part, RedactionPolicy policy) {
        if (part == null || part.isEmpty()) {
            return false;
        }
        RedactionResult redacted = Redactor.redactText(part, policy);
        return !redacted.appliedRules().isEmpty() || EMAIL_PATTERN.matcher(part).find();
    }

    private static void rejectEmbeddedMedia(String field, String value) {
        if (containsEmbeddedMedia(value)) {
            throw new IllegalArgumentException(
                    "Embedded base64 media is forbidden in metadata-first Pulse receipts (" + field + ").");
        }
    }

    private static boolean containsEmbeddedMedia(String value) {
        if (hasEmbeddedDataUri(value)) {
            return true;
        }
        String compact = stripWhitespace(value);
        return LONG_BASE64_BLOB.matcher(compact).find();
    }

    private static boolean hasEmbeddedDataUri(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        int idx = lower.indexOf("data:");
        while (idx >= 0) {
            boolean boundaryOk = idx == 0 || !isIdentifierPrefixChar(lower.charAt(idx - 1));
            int comma = lower.indexOf(',', idx + 5);
            if (boundaryOk && comma > idx + 5) {
                String header = lower.substring(idx + 5, comma).trim();
                if (header.contains("/") && header.indexOf('\n') < 0 && header.indexOf('\r') < 0) {
                    return true;
                }
            }
            idx = lower.indexOf("data:", idx + 5);
        }
        return false;
    }

    private static boolean isIdentifierPrefixChar(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-';
    }

    private static String stripWhitespace(String value) {
        StringBuilder compact = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (!Character.isWhitespace(ch)) {
                compact.append(ch);
            }
        }
        return compact.toString();
    }

    private static void validateRepoSlug(String slug, List<String> errors) {
        if (!isValidRepoSlug(slug)) {
            errors.add("$.repo_slug does not match required repository slug pattern.");
        }
    }

    private static void validateArtifactUriField(String path, String uri, List<String> errors) {
        if (uri.isEmpty()) {
            return;
        }
        String uriError = checkArtifactUriSafety(uri, DEFAULT_REDACTION_POLICY);
        if (uriError != null) {
            errors.add(path + " " + uriError);
        }
    }

    private static void validateCasesMetadata(@Nullable JsonNode cases, List<String> errors) {
        if (cases == null || !cases.isArray()) {
            return;
        }
        for (int i = 0; i < cases.size(); i++) {
            JsonNode item = cases.get(i);
            JsonNode uriNode = item.path("artifact_uri");
            if (uriNode.isString()) {
                validateArtifactUriField("$.cases[" + i + "].artifact_uri", uriNode.asString(""), errors);
            }
        }
    }

    private static void scanEmbeddedMedia(String path, JsonNode node, List<String> errors, int depth) {
        if (depth > MAX_NESTING_DEPTH) {
            errors.add(path + " exceeds max nesting depth.");
            return;
        }
        if (node.isString()) {
            if (containsEmbeddedMedia(node.asString(""))) {
                errors.add(path + " contains forbidden embedded base64 media.");
            }
            return;
        }
        if (node.isObject()) {
            node.forEachEntry((name, child) -> scanEmbeddedMedia(path + "." + name, child, errors, depth + 1));
            return;
        }
        if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                scanEmbeddedMedia(path + "[" + i + "]", node.get(i), errors, depth + 1);
            }
        }
    }

    private static JsonNode loadPackagedSchema() {
        try (InputStream stream = PulseExecutionReceiptWriter.class.getResourceAsStream(SCHEMA_RESOURCE)) {
            if (stream == null) {
                throw new IllegalStateException("Missing packaged Pulse schema resource: " + SCHEMA_RESOURCE);
            }
            return CANONICAL_MAPPER.readTree(stream);
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to load packaged Pulse schema: " + SCHEMA_RESOURCE, exception);
        }
    }
}
