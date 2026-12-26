package com.shaft.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Clean-room pure-JDK auditor and compiler for:
 * <ol>
 *   <li>MCP virtual-filesystem capability projections and {@code io.modelcontextprotocol/skills} manifests
 *       (SHA-256 + byte-size verification, bijective URI-to-path reserved-tag collision detection,
 *       {@code resources/read} non-activation boundary enforcement, and read-only mount vs mutating-tool audit).</li>
 *   <li>SUT Living Knowledge Wiki compilation into deterministic 4-Pillar Markdown cards
 *       ({@code 01_business-domain/}, {@code 02_product/}, {@code 03_technical/}, {@code 04_decisions/},
 *       plus {@code _index.md} with {@code Hits / Does not hit} impact links) with mtime preservation
 *       when rendered bytes are unchanged.</li>
 * </ol>
 *
 * <p>Zero external Maven dependencies; compatible with JDK 17 through Java 25.
 */
public final class McpVfsAndLivingWikiAuditor {

    public static final String SHA256_PREFIX = "sha256:";
    private static final Pattern LOWER_HEX_64 = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern SAFE_SLUG = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,127}$");
    private static final Set<String> WINDOWS_RESERVED_NAMES = Set.of(
            "con", "prn", "aux", "nul",
            "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9"
    );

    public static final List<String> RESERVED_ESCAPE_TAGS = List.of(
            "~empty",
            "~opaque",
            "~suffix",
            "~value",
            "~server-"
    );

    public enum WikiPillar {
        BUSINESS_DOMAIN("01_business-domain", "Business Domain"),
        PRODUCT("02_product", "Product"),
        TECHNICAL("03_technical", "Technical"),
        DECISIONS("04_decisions", "Decisions");

        private final String folder;
        private final String label;

        WikiPillar(String folder, String label) {
            this.folder = folder;
            this.label = label;
        }

        /** Returns the canonical pillar directory name. */
        public String folder() {
            return folder;
        }

        /** Returns the human-readable pillar display label. */
        public String label() {
            return label;
        }
    }

    @SuppressWarnings("ArrayRecordComponent")
    public record SkillManifestEntry(
            String id,
            String uri,
            String projectedPath,
            String digest,
            long declaredByteSize,
            byte[] payload,
            boolean activatesOnResourceRead
    ) {
        public SkillManifestEntry {
            id = requireNonBlank(id, "id");
            uri = requireNonBlank(uri, "uri");
            projectedPath = requireNonBlank(projectedPath, "projectedPath");
            digest = requireNonBlank(digest, "digest");
            payload = payload == null ? new byte[0] : payload.clone();
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof SkillManifestEntry other)) return false;
            return declaredByteSize == other.declaredByteSize
                    && activatesOnResourceRead == other.activatesOnResourceRead
                    && id.equals(other.id)
                    && uri.equals(other.uri)
                    && projectedPath.equals(other.projectedPath)
                    && digest.equals(other.digest)
                    && Arrays.equals(payload, other.payload);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hash(id, uri, projectedPath, digest, declaredByteSize, activatesOnResourceRead)
                    + Arrays.hashCode(payload);
        }

        @Override
        public String toString() {
            return "SkillManifestEntry[id=" + id + ", uri=" + uri + ", projectedPath=" + projectedPath
                    + ", digest=" + digest + ", declaredByteSize=" + declaredByteSize
                    + ", payloadBytes=" + payload.length + ", activatesOnResourceRead=" + activatesOnResourceRead + "]";
        }
    }

    public record ToolMountDescriptor(
            String serverId,
            String toolName,
            String projectedPath,
            boolean mountReadOnly,
            boolean mutating,
            boolean hasExecutionLease
    ) {
        public ToolMountDescriptor {
            serverId = requireNonBlank(serverId, "serverId");
            toolName = requireNonBlank(toolName, "toolName");
            projectedPath = requireNonBlank(projectedPath, "projectedPath");
        }
    }

    public record AuditFinding(String code, String target, String detail) {
        public AuditFinding {
            code = requireNonBlank(code, "code");
            target = requireNonBlank(target, "target");
            detail = requireNonBlank(detail, "detail");
        }
    }

    public record AuditReport(List<AuditFinding> findings, Map<String, String> projectedPathToUri) {
        public AuditReport {
            findings = List.copyOf(findings);
            projectedPathToUri = Collections.unmodifiableMap(new LinkedHashMap<>(projectedPathToUri));
        }

        /** Returns {@code true} when the audit recorded zero conformance findings. */
        public boolean passed() {
            return findings.isEmpty();
        }
    }

    public record WikiEntry(
            WikiPillar pillar,
            String slug,
            String title,
            String summary,
            String sourceRef,
            List<String> hits,
            List<String> doesNotHit
    ) {
        public WikiEntry {
            if (pillar == null) {
                throw new IllegalArgumentException("pillar must not be null");
            }
            slug = requireValidSlug(slug);
            title = requireNonBlank(title, "title");
            summary = requireNonBlank(summary, "summary");
            sourceRef = requireNonBlank(sourceRef, "sourceRef");
            hits = List.copyOf(cleanStringList(hits, "hits"));
            doesNotHit = List.copyOf(cleanStringList(doesNotHit, "doesNotHit"));
        }
    }

    public record WikiCompileResult(
            List<Path> writtenFiles,
            List<Path> unchangedFiles,
            Path indexPath
    ) {
        public WikiCompileResult {
            writtenFiles = List.copyOf(writtenFiles);
            unchangedFiles = List.copyOf(unchangedFiles);
        }
    }

    /** Computes a lowercase {@code sha256:} digest string for the given payload bytes. */
    public static String sha256Prefixed(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes == null ? new byte[0] : bytes);
            return SHA256_PREFIX + HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable in JDK", e);
        }
    }

    /**
     * Produces a deterministic bijective-friendly path component for a URI segment while escaping
     * literal tilde sequences, traversal dots, path separators, and control characters so user inputs
     * cannot collide with reserved {@code ~empty}, {@code ~opaque}, {@code ~suffix}, {@code ~value},
     * or {@code ~server-} markers.
     */
    public static String encodeBijectiveSegment(String rawSegment) {
        if (rawSegment == null || rawSegment.isEmpty()) {
            return "~empty";
        }
        if (".".equals(rawSegment)) {
            return "~opaque-dot";
        }
        if ("..".equals(rawSegment)) {
            return "~opaque-dotdot";
        }
        String escaped = escapeControls(rawSegment.replace("~", "~value"));
        if (startsWithOpaqueReservedTag(rawSegment)) {
            escaped = "~opaque-" + escaped;
        }
        return escaped
                .replace("/", "~suffix-slash")
                .replace("\\", "~suffix-backslash")
                .replace(":", "~suffix-colon");
    }

    /** Audits skill manifests and tool mounts for integrity, bijection, and lease invariants. */
    public AuditReport audit(List<SkillManifestEntry> skills, List<ToolMountDescriptor> tools) {
        List<AuditFinding> findings = new ArrayList<>();
        Map<String, String> projectedToUri = new LinkedHashMap<>();
        Map<String, String> uriToProjected = new HashMap<>();

        for (SkillManifestEntry entry : safeList(skills)) {
            if (entry == null) {
                throw new IllegalArgumentException("skills list must not contain null entries");
            }
            auditSkillEntry(entry, findings, projectedToUri, uriToProjected);
        }
        for (ToolMountDescriptor tool : safeList(tools)) {
            if (tool == null) {
                throw new IllegalArgumentException("tools list must not contain null entries");
            }
            auditToolDescriptor(tool, findings, projectedToUri, uriToProjected);
        }
        return new AuditReport(findings, projectedToUri);
    }

    /**
     * Compiles deterministic 4-Pillar Living Knowledge Wiki cards and {@code _index.md}.
     * Preserves file mtime when the newly rendered bytes are identical to the existing file.
     */
    public WikiCompileResult compileLivingWiki(Path wikiRoot, List<WikiEntry> entries) throws IOException {
        if (wikiRoot == null) {
            throw new IllegalArgumentException("wikiRoot must not be null");
        }
        Files.createDirectories(wikiRoot);
        Path realRoot = wikiRoot.toRealPath();
        List<Path> written = new ArrayList<>();
        List<Path> unchanged = new ArrayList<>();
        Map<WikiPillar, List<WikiEntry>> byPillar = preparePillarDirectories(wikiRoot, realRoot);

        List<WikiEntry> sorted = new ArrayList<>(safeList(entries));
        sorted.sort(Comparator.comparing((WikiEntry e) -> e.pillar().folder()).thenComparing(WikiEntry::slug));
        Set<String> seenKeys = new HashSet<>();

        for (WikiEntry entry : sorted) {
            if (entry == null) {
                throw new IllegalArgumentException("entries list must not contain null entries");
            }
            String key = entry.pillar().folder() + "/" + entry.slug();
            if (!seenKeys.add(key)) {
                throw new IllegalArgumentException("Duplicate wiki entry: " + key);
            }
            byPillar.computeIfAbsent(entry.pillar(), k -> new ArrayList<>()).add(entry);
            Path pillarDir = wikiRoot.resolve(entry.pillar().folder());
            Path cardPath = safeResolveContained(pillarDir, realRoot, entry.slug() + ".md");
            recordWriteOutcome(cardPath, realRoot, renderCard(entry).getBytes(StandardCharsets.UTF_8), written, unchanged);
        }

        Path indexPath = safeResolveContained(wikiRoot, realRoot, "_index.md");
        recordWriteOutcome(indexPath, realRoot, renderIndex(byPillar).getBytes(StandardCharsets.UTF_8), written, unchanged);
        return new WikiCompileResult(written, unchanged, indexPath);
    }

    private static boolean startsWithOpaqueReservedTag(String rawSegment) {
        for (String tag : RESERVED_ESCAPE_TAGS) {
            if (!"~value".equals(tag) && rawSegment.startsWith(tag)) {
                return true;
            }
        }
        return false;
    }

    private static String escapeControls(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (isControlOrBidi(c)) {
                sb.append(String.format(Locale.ROOT, "~suffix-u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static void auditSkillEntry(
            SkillManifestEntry entry,
            List<AuditFinding> findings,
            Map<String, String> projectedToUri,
            Map<String, String> uriToProjected
    ) {
        validateProjectedPath(entry.projectedPath(), entry.id(), findings);
        validateDigest(entry, findings);
        byte[] payload = entry.payload();
        if (entry.declaredByteSize() != payload.length) {
            findings.add(new AuditFinding(
                    "MANIFEST_BYTE_SIZE_MISMATCH",
                    entry.id(),
                    "Declared " + entry.declaredByteSize() + " bytes but payload has " + payload.length
            ));
        }
        if (entry.activatesOnResourceRead()) {
            findings.add(new AuditFinding(
                    "RESOURCES_READ_ACTIVATION_FORBIDDEN",
                    entry.id(),
                    "resources/read must remain non-activating and side-effect free"
            ));
        }
        detectReservedTagCollision(uriLogicalSegments(entry.uri()), entry.projectedPath(), entry.id(), findings);
        recordBijection(entry.projectedPath(), entry.uri(), projectedToUri, uriToProjected, findings);
    }

    private static void validateDigest(SkillManifestEntry entry, List<AuditFinding> findings) {
        if (!entry.digest().startsWith(SHA256_PREFIX)) {
            findings.add(new AuditFinding(
                    "MANIFEST_DIGEST_SCHEME_INVALID",
                    entry.id(),
                    "Digest must use 'sha256:{64 lowercase hex}' prefix"
            ));
            return;
        }
        String hex = entry.digest().substring(SHA256_PREFIX.length());
        if (!LOWER_HEX_64.matcher(hex).matches()) {
            findings.add(new AuditFinding(
                    "MANIFEST_DIGEST_FORMAT_INVALID",
                    entry.id(),
                    "Digest hex must be 64 lowercase hexadecimal characters"
            ));
            return;
        }
        String actual = sha256Prefixed(entry.payload());
        if (!actual.equals(entry.digest())) {
            findings.add(new AuditFinding(
                    "MANIFEST_DIGEST_MISMATCH",
                    entry.id(),
                    "Expected " + entry.digest() + " but payload hashed to " + actual
            ));
        }
    }

    private static void auditToolDescriptor(
            ToolMountDescriptor tool,
            List<AuditFinding> findings,
            Map<String, String> projectedToUri,
            Map<String, String> uriToProjected
    ) {
        String encodedServer = encodeBijectiveSegment(tool.serverId());
        String encodedTool = encodeBijectiveSegment(tool.toolName());
        String target = encodedServer + "/" + encodedTool;
        validateProjectedPath(tool.projectedPath(), target, findings);
        detectReservedTagCollision(List.of(tool.serverId(), tool.toolName()), tool.projectedPath(), target, findings);
        String toolUri = "mcp://server/" + encodedServer + "/tools/" + encodedTool;
        recordBijection(tool.projectedPath(), toolUri, projectedToUri, uriToProjected, findings);
        if (tool.mountReadOnly() && tool.mutating() && !tool.hasExecutionLease()) {
            findings.add(new AuditFinding(
                    "READONLY_MOUNT_MUTATION_UNLEASED",
                    target,
                    "Mutating tool exposed under read-only mount without explicit execution lease"
            ));
        }
    }

    private static void recordBijection(
            String projectedPath,
            String uri,
            Map<String, String> projectedToUri,
            Map<String, String> uriToProjected,
            List<AuditFinding> findings
    ) {
        String prevUri = projectedToUri.putIfAbsent(projectedPath, uri);
        if (prevUri != null && !prevUri.equals(uri)) {
            findings.add(new AuditFinding(
                    "BIJECTIVE_PATH_COLLISION",
                    projectedPath,
                    "Projected path collides between URIs '" + prevUri + "' and '" + uri + "'"
            ));
        }
        String prevPath = uriToProjected.putIfAbsent(uri, projectedPath);
        if (prevPath != null && !prevPath.equals(projectedPath)) {
            findings.add(new AuditFinding(
                    "BIJECTIVE_URI_DUPLICATE",
                    uri,
                    "URI maps to multiple projected paths: '" + prevPath + "' and '" + projectedPath + "'"
            ));
        }
    }

    private static Map<WikiPillar, List<WikiEntry>> preparePillarDirectories(Path wikiRoot, Path realRoot)
            throws IOException {
        Map<WikiPillar, List<WikiEntry>> byPillar = new EnumMap<>(WikiPillar.class);
        for (WikiPillar pillar : WikiPillar.values()) {
            Path pillarDir = safeResolveContained(wikiRoot, realRoot, pillar.folder());
            if (Files.isSymbolicLink(pillarDir)) {
                throw new IOException("Refusing to traverse symlink pillar directory: " + pillarDir);
            }
            Files.createDirectories(pillarDir);
            if (!pillarDir.toRealPath().startsWith(realRoot)) {
                throw new IOException("Pillar directory escapes wikiRoot: " + pillarDir);
            }
            byPillar.put(pillar, new ArrayList<>());
        }
        return byPillar;
    }

    private static void recordWriteOutcome(
            Path target, Path realRoot, byte[] bytes, List<Path> written, List<Path> unchanged
    ) throws IOException {
        if (writeIfBytesChanged(target, realRoot, bytes)) {
            written.add(target);
        } else {
            unchanged.add(target);
        }
    }

    private static String renderCard(WikiEntry entry) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(singleLine(entry.title())).append("\n\n");
        sb.append("- Pillar: `").append(entry.pillar().folder()).append("` (").append(entry.pillar().label()).append(")\n");
        sb.append("- Source: ").append(inlineCodeSpan(singleLine(entry.sourceRef()))).append("\n\n");
        sb.append("## Summary\n\n").append(entry.summary()).append("\n\n");
        appendBullets(sb, "Hits", entry.hits());
        sb.append('\n');
        appendBullets(sb, "Does not hit", entry.doesNotHit());
        return sb.toString();
    }

    private static String inlineCodeSpan(String text) {
        int maxRun = 0;
        int current = 0;
        for (int i = 0; i < text.length(); i++) {
            current = text.charAt(i) == '`' ? current + 1 : 0;
            maxRun = Math.max(maxRun, current);
        }
        String fence = "`".repeat(maxRun + 1);
        boolean pad = text.startsWith("`") || text.endsWith("`");
        return fence + (pad ? " " : "") + text + (pad ? " " : "") + fence;
    }

    private static void appendBullets(StringBuilder sb, String heading, List<String> items) {
        sb.append("## ").append(heading).append("\n\n");
        if (items.isEmpty()) {
            sb.append("- (none recorded)\n");
            return;
        }
        for (String item : items) {
            sb.append("- ").append(item).append('\n');
        }
    }

    private static String renderIndex(Map<WikiPillar, List<WikiEntry>> byPillar) {
        StringBuilder sb = new StringBuilder("# SUT Living Knowledge Wiki Index\n\n");
        for (WikiPillar pillar : WikiPillar.values()) {
            sb.append("## ").append(pillar.folder()).append(" — ").append(pillar.label()).append("\n\n");
            List<WikiEntry> list = byPillar.getOrDefault(pillar, List.of());
            if (list.isEmpty()) {
                sb.append("- _No entries yet._\n\n");
                continue;
            }
            for (WikiEntry entry : list) {
                appendIndexLine(sb, pillar, entry);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static void appendIndexLine(StringBuilder sb, WikiPillar pillar, WikiEntry entry) {
        String linkTitle = singleLine(entry.title())
                .replace("\\", "\\\\")
                .replace("[", "\\[")
                .replace("]", "\\]");
        sb.append("- [").append(linkTitle).append("](")
                .append(pillar.folder()).append('/').append(entry.slug()).append(".md)");
        if (!entry.hits().isEmpty() || !entry.doesNotHit().isEmpty()) {
            sb.append(" — Hits: ").append(entry.hits().size())
                    .append(" | Does not hit: ").append(entry.doesNotHit().size());
        }
        sb.append('\n');
    }

    private static boolean writeIfBytesChanged(Path target, Path realRoot, byte[] bytes) throws IOException {
        Path parent = target.getParent();
        if (parent == null || Files.isSymbolicLink(parent) || !parent.toRealPath().startsWith(realRoot)) {
            throw new IOException("Refusing to write outside wikiRoot: " + target);
        }
        if (matchesExistingFile(target, bytes)) {
            return false;
        }
        Path tmp = Files.createTempFile(parent, ".wiki-", ".tmp");
        try {
            Files.write(tmp, bytes);
            moveAtomically(tmp, target);
            return true;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static boolean matchesExistingFile(Path target, byte[] bytes) throws IOException {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (Files.isSymbolicLink(target) || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Refusing to overwrite non-regular file or symlink: " + target);
        }
        try (InputStream in = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
            byte[] existing = in.readNBytes(bytes.length + 1);
            return Arrays.equals(existing, bytes);
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            // Fallback for filesystems without atomic rename support
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Path safeResolveContained(Path parent, Path realRoot, String childName) throws IOException {
        Path normalizedParent = parent.toAbsolutePath().normalize();
        Path resolved = normalizedParent.resolve(childName).normalize();
        if (!resolved.startsWith(normalizedParent) || !parent.toRealPath().startsWith(realRoot)) {
            throw new IOException("Path traversal blocked: " + childName);
        }
        return resolved;
    }

    private static void validateProjectedPath(String path, String target, List<AuditFinding> findings) {
        if (hasUnsafeChar(path)) {
            findings.add(new AuditFinding(
                    "PROJECTED_PATH_UNSAFE_CHAR",
                    target,
                    "Projected path contains forbidden character: " + path
            ));
        }
        if (hasInvalidSegment(path)) {
            findings.add(new AuditFinding(
                    "PROJECTED_PATH_TRAVERSAL",
                    target,
                    "Projected path must use safe relative canonical POSIX segments: " + path
            ));
        }
    }

    private static boolean hasUnsafeChar(String path) {
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (isControlOrBidi(c) || c == '\\' || c == ':') {
                return true;
            }
        }
        return false;
    }

    private static boolean isControlOrBidi(char c) {
        return c < 0x20 || (c >= 0x7F && c <= 0x9F)
                || c == '\u200E' || c == '\u200F'
                || (c >= '\u202A' && c <= '\u202E')
                || (c >= '\u2066' && c <= '\u2069');
    }

    private static boolean hasInvalidSegment(String path) {
        if (path.startsWith("/") || path.endsWith("/")) {
            return true;
        }
        for (String part : path.split("/", -1)) {
            if (isUnsafeSegment(part)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUnsafeSegment(String part) {
        if (part.isEmpty() || ".".equals(part) || "..".equals(part)
                || part.endsWith(".") || part.endsWith(" ")) {
            return true;
        }
        return WINDOWS_RESERVED_NAMES.contains(segmentStem(part));
    }

    private static String segmentStem(String name) {
        String low = name.toLowerCase(Locale.ROOT);
        int dot = low.indexOf('.');
        return dot >= 0 ? low.substring(0, dot) : low;
    }

    private static List<String> uriLogicalSegments(String uri) {
        int schemeEnd = uri.indexOf("://");
        String body = schemeEnd >= 0 ? uri.substring(schemeEnd + 3) : uri;
        int q = body.indexOf('?');
        int h = body.indexOf('#');
        int cut = q < 0 ? h : (h < 0 ? q : Math.min(q, h));
        String pathOnly = cut >= 0 ? body.substring(0, cut) : body;
        return List.of(pathOnly.split("/", -1));
    }

    private static void detectReservedTagCollision(
            List<String> logicalSegments,
            String projectedPath,
            String target,
            List<AuditFinding> findings
    ) {
        Map<String, Integer> allowedEncodedCounts = new HashMap<>();
        for (String seg : logicalSegments) {
            allowedEncodedCounts.merge(encodeBijectiveSegment(seg), 1, Integer::sum);
        }
        for (String part : projectedPath.split("/", -1)) {
            String collidedTag = matchingReservedTag(part, allowedEncodedCounts);
            if (!collidedTag.isEmpty()) {
                findings.add(new AuditFinding(
                        "RESERVED_TAG_COLLISION",
                        target,
                        "Segment '" + part + "' collides with reserved marker " + collidedTag
                ));
            }
        }
    }

    private static String matchingReservedTag(String part, Map<String, Integer> allowedEncodedCounts) {
        String hit = findReservedMarker(part);
        if (hit.isEmpty()) {
            return "";
        }
        int remaining = allowedEncodedCounts.getOrDefault(part, 0);
        if (remaining > 0) {
            allowedEncodedCounts.put(part, remaining - 1);
            return "";
        }
        return hit;
    }

    private static String findReservedMarker(String part) {
        for (String tag : RESERVED_ESCAPE_TAGS) {
            if (part.contains(tag)) {
                return tag;
            }
        }
        return "";
    }

    private static String requireValidSlug(String rawSlug) {
        String slug = requireNonBlank(rawSlug, "slug").toLowerCase(Locale.ROOT);
        if (!SAFE_SLUG.matcher(slug).matches() || WINDOWS_RESERVED_NAMES.contains(segmentStem(slug))) {
            throw new IllegalArgumentException("Invalid wiki slug: " + slug);
        }
        return slug;
    }

    private static List<String> cleanStringList(List<String> values, String field) {
        if (values == null) {
            return List.of();
        }
        Set<String> cleaned = new LinkedHashSet<>();
        for (String item : values) {
            cleaned.add(singleLine(requireNonBlank(item, field + " item")));
        }
        return List.copyOf(cleaned);
    }

    private static String singleLine(String value) {
        return value.replace('\r', ' ').replace('\n', ' ').trim();
    }

    private static <T> List<T> safeList(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
