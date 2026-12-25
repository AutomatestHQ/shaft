package com.shaft.commandline.util;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Pure-JDK implementation of the {@code skills-lock.json} v2 {@code computedHash} specification.
 * Normalizes CRLF to LF for non-binary files, sorts by raw unsigned UTF-8 path bytes, and frames
 * {@code <path>\0<decimal-byte-length>\0<content>} into a lowercase SHA-256 hex digest.
 */
public final class SkillLockV2Hasher {

    private static final Set<String> EXCLUDE_FILES = Set.of("metadata.json");
    private static final Set<String> EXCLUDE_DIRS = Set.of(".git", "__pycache__", "__pypackages__");

    private SkillLockV2Hasher() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Immutable file entry used for deterministic {@code skills-lock.json} v2 hashing.
     */
    public static final class SkillFileEntry {
        private final String relativePath;
        private final byte[] content;

        /**
         * Creates an immutable file entry with a defensive copy of its bytes.
         *
         * @param relativePath slash-normalized relative path
         * @param content      raw file bytes
         */
        public SkillFileEntry(String relativePath, byte[] content) {
            this.relativePath = relativePath;
            this.content = content.clone();
        }

        /**
         * Returns the slash-normalized relative path.
         *
         * @return relative path inside the skill folder
         */
        public String relativePath() {
            return relativePath;
        }

        /**
         * Returns a defensive copy of the raw file bytes.
         *
         * @return cloned file bytes
         */
        public byte[] content() {
            return content.clone();
        }
    }

    /**
     * Computes the {@code skills-lock.json} v2 SHA-256 digest over an arbitrary entry list.
     *
     * @param entries relative files inside the skill folder
     * @return 64-character lowercase hex SHA-256 digest
     */
    public static String hashEntries(List<SkillFileEntry> entries) {
        List<PreparedEntry> prepared = new ArrayList<>(entries.size());
        for (SkillFileEntry entry : entries) {
            String normalizedPath = stripLeadingSlashes(entry.relativePath().replace('\\', '/'));
            prepared.add(new PreparedEntry(
                    normalizedPath.getBytes(StandardCharsets.UTF_8),
                    normalizeLineEndings(entry.content())));
        }
        prepared.sort(Comparator.comparing(item -> item.pathBytes, Arrays::compareUnsigned));
        MessageDigest sha256 = sha256Digest();
        for (PreparedEntry item : prepared) {
            sha256.update(item.pathBytes);
            sha256.update((byte) 0);
            sha256.update(Integer.toString(item.body.length).getBytes(StandardCharsets.US_ASCII));
            sha256.update((byte) 0);
            sha256.update(item.body);
        }
        return HexFormat.of().formatHex(sha256.digest());
    }

    /**
     * Computes the {@code skills-lock.json} v2 {@code computedHash} for an on-disk skill folder.
     *
     * @param skillDir     skill directory containing {@code SKILL.md}
     * @param boundaryRoot root directory confining symlink targets
     * @return 64-character lowercase hex SHA-256 digest
     * @throws IOException when directory traversal fails
     */
    public static String computeFolderHash(Path skillDir, @Nullable Path boundaryRoot) throws IOException {
        Path realSkill = skillDir.toRealPath();
        Path realRoot = boundaryRoot != null ? boundaryRoot.toRealPath() : realSkill;
        if (!isAllowedLinkTarget(realRoot, realSkill)) {
            throw new IOException("Skill directory escapes confinement boundary: " + skillDir);
        }
        List<SkillFileEntry> collected = new ArrayList<>();
        walkFolder(skillDir, realSkill, "", realRoot, new HashSet<>(), collected);
        return hashEntries(collected);
    }

    private static void walkFolder(
            Path dir,
            Path realDir,
            String prefix,
            Path boundaryRoot,
            Set<Path> ancestors,
            List<SkillFileEntry> out) throws IOException {
        if (!ancestors.add(realDir) || !Files.isDirectory(dir)) {
            return;
        }
        for (Path child : listSortedChildren(dir)) {
            visitChild(child, realDir, prefix, boundaryRoot, ancestors, out);
        }
    }

    private static List<Path> listSortedChildren(Path dir) throws IOException {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.sorted(Comparator.comparing(SkillLockV2Hasher::fileName)).toList();
        }
    }

    private static void visitChild(
            Path child,
            Path realDir,
            String prefix,
            Path boundaryRoot,
            Set<Path> ancestors,
            List<SkillFileEntry> out) throws IOException {
        String name = fileName(child);
        if (name.isEmpty() || EXCLUDE_FILES.contains(name)) {
            return;
        }
        ChildResolution resolved = resolveChild(child, realDir, name, boundaryRoot);
        if (resolved == null) {
            return;
        }
        String rel = prefix + name;
        if (resolved.directory()) {
            walkFolder(child, resolved.realPath(), rel + "/", boundaryRoot, new HashSet<>(ancestors), out);
        } else {
            out.add(new SkillFileEntry(rel, Files.readAllBytes(resolved.realPath())));
        }
    }

    private static @Nullable ChildResolution resolveChild(
            Path child, Path realDir, String name, Path boundaryRoot) {
        if (Files.isSymbolicLink(child)) {
            return resolveSymlinkChild(child, name, boundaryRoot);
        }
        boolean isDir = Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS);
        if (isDir) {
            return EXCLUDE_DIRS.contains(name) ? null : new ChildResolution(true, realDir.resolve(name));
        }
        return Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)
                ? new ChildResolution(false, realDir.resolve(name))
                : null;
    }

    private static @Nullable ChildResolution resolveSymlinkChild(Path child, String name, Path boundaryRoot) {
        final Path resolved;
        try {
            resolved = child.toRealPath();
        } catch (IOException ignored) {
            return null;
        }
        if (!isAllowedLinkTarget(boundaryRoot, resolved)) {
            return null;
        }
        boolean isDir = Files.isDirectory(resolved, LinkOption.NOFOLLOW_LINKS);
        if (isDir) {
            return EXCLUDE_DIRS.contains(name) ? null : new ChildResolution(true, resolved);
        }
        return Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)
                ? new ChildResolution(false, resolved)
                : null;
    }

    private static boolean isAllowedLinkTarget(Path root, Path target) {
        if (!target.startsWith(root)) {
            return false;
        }
        for (Path part : root.relativize(target)) {
            if (".git".equalsIgnoreCase(part.toString())) {
                return false;
            }
        }
        return true;
    }

    private static String fileName(Path path) {
        Path name = path.getFileName();
        return name == null ? "" : name.toString();
    }

    private static String stripLeadingSlashes(String raw) {
        int start = 0;
        while (start < raw.length() && raw.charAt(start) == '/') {
            start++;
        }
        return start == 0 ? raw : raw.substring(start);
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static byte[] normalizeLineEndings(byte[] raw) {
        boolean hasCrLf = false;
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] == 0) {
                return raw;
            }
            if (raw[i] == '\r' && i + 1 < raw.length && raw[i + 1] == '\n') {
                hasCrLf = true;
            }
        }
        if (!hasCrLf) {
            return raw;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length);
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] == '\r' && i + 1 < raw.length && raw[i + 1] == '\n') {
                out.write('\n');
                i++;
            } else {
                out.write(raw[i]);
            }
        }
        return out.toByteArray();
    }

    private static final class PreparedEntry {
        private final byte[] pathBytes;
        private final byte[] body;

        private PreparedEntry(byte[] pathBytes, byte[] body) {
            this.pathBytes = pathBytes;
            this.body = body;
        }
    }

    private record ChildResolution(boolean directory, Path realPath) {
    }
}
