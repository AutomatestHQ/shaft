package com.shaft.gui.internal.aria;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tracks monotonically increasing generation tokens for ARIA YAML snapshots, preserves
 * portal/iframe nesting metadata, enforces a bounded {@code <= 16,000}-char inline payload
 * with deterministic spill-to-file envelopes, and rejects stale-generation element refs.
 */
public final class GenerationFencedAriaSnapshot {
    /** Default character cap before spilling full ARIA YAML to disk. */
    public static final int DEFAULT_MAX_INLINE_CHARS = 16_000;

    private record SnapshotState(long generation, Map<String, String> refs) {
    }

    private final AtomicReference<SnapshotState> state = new AtomicReference<>(new SnapshotState(0L, Map.of()));
    private final int maxInlineChars;
    private final @Nullable Path spillDirectory;

    /**
     * One captured frame or portal fragment in snapshot order.
     *
     * @param framePath slash-delimited iframe/portal path (for example {@code root/iframe[0]/portal[1]})
     * @param yaml indented ARIA YAML subtree for this frame
     * @param refs interactive element ref ids emitted in this frame
     */
    public record FrameFragment(String framePath, String yaml, List<String> refs) {
        /**
         * Normalizes nullable fields.
         */
        public FrameFragment {
            framePath = framePath == null || framePath.isBlank() ? "root" : framePath;
            yaml = yaml == null ? "" : yaml;
            refs = refs == null ? List.of() : List.copyOf(refs);
        }
    }

    /**
     * Sealed snapshot envelope returned to callers and MCP clients.
     *
     * @param generation monotonically increasing generation number
     * @param inlineYaml bounded inline YAML body (guaranteed {@code <= maxInlineChars})
     * @param spilled {@code true} when full YAML exceeded {@code maxInlineChars} and spilled to disk
     * @param spillPath path to full YAML file when spilled, or {@code null}
     * @param contentSha256 SHA-256 hex digest of the full unsliced YAML
     * @param totalChars full unsliced character length
     * @param frameCount number of frame/portal fragments included
     */
    public record SnapshotEnvelope(
            long generation,
            String inlineYaml,
            boolean spilled,
            @Nullable Path spillPath,
            String contentSha256,
            int totalChars,
            int frameCount) {
    }

    /**
     * Creates a snapshot manager with the default 16,000-character inline cap and no spill dir.
     */
    public GenerationFencedAriaSnapshot() {
        this(DEFAULT_MAX_INLINE_CHARS, null);
    }

    /**
     * Creates a snapshot manager with explicit inline cap and optional spill directory.
     *
     * @param maxInlineChars maximum inline characters (must be {@code >= 256})
     * @param spillDirectory directory where oversized snapshots are written, or {@code null}
     */
    public GenerationFencedAriaSnapshot(int maxInlineChars, @Nullable Path spillDirectory) {
        if (maxInlineChars < 256) {
            throw new IllegalArgumentException("maxInlineChars must be >= 256");
        }
        this.maxInlineChars = maxInlineChars;
        this.spillDirectory = spillDirectory;
    }

    /**
     * Publishes a new generation-fenced ARIA snapshot across ordered frame/portal fragments.
     *
     * @param fragments ordered frame and portal fragments
     * @return sealed snapshot envelope
     * @throws IOException when spilling to disk fails
     */
    public synchronized SnapshotEnvelope publish(List<FrameFragment> fragments) throws IOException {
        SnapshotState current = java.util.Objects.requireNonNull(state.get(), "state");
        long gen = current.generation() + 1L;
        List<FrameFragment> safe = fragments == null ? List.of() : new ArrayList<>(fragments);
        Map<String, String> nextRefs = new HashMap<>();
        String fullYaml = buildFullYaml(gen, safe, nextRefs);
        String sha256 = sha256Hex(fullYaml);
        if (fullYaml.length() <= maxInlineChars) {
            state.set(new SnapshotState(gen, Map.copyOf(nextRefs)));
            return new SnapshotEnvelope(gen, fullYaml, false, null, sha256, fullYaml.length(), safe.size());
        }
        Path target = spillIfConfigured(gen, sha256, fullYaml);
        state.set(new SnapshotState(gen, Map.copyOf(nextRefs)));
        String inline = truncateWithSuffix(fullYaml, sha256, target);
        return new SnapshotEnvelope(gen, inline, true, target, sha256, fullYaml.length(), safe.size());
    }

    private static String buildFullYaml(long gen, List<FrameFragment> fragments, Map<String, String> nextRefs) {
        StringBuilder full = new StringBuilder();
        full.append("# generation: ").append(gen).append('\n');
        for (FrameFragment fragment : fragments) {
            full.append("# frame: ").append(fragment.framePath()).append('\n');
            for (String ref : fragment.refs()) {
                if (ref != null && !ref.isBlank()) {
                    nextRefs.put(formatRef(gen, ref), fragment.framePath());
                }
            }
            full.append(fragment.yaml());
            if (!fragment.yaml().endsWith("\n")) {
                full.append('\n');
            }
        }
        return full.toString();
    }

    private @Nullable Path spillIfConfigured(long gen, String sha256, String fullYaml) throws IOException {
        if (spillDirectory == null) {
            return null;
        }
        Files.createDirectories(spillDirectory);
        Path target = spillDirectory.resolve("aria-gen-" + gen + "-" + sha256.substring(0, 12) + ".yaml");
        Path tmp = createPrivateTempFile(spillDirectory);
        try {
            Files.writeString(tmp, fullYaml, StandardCharsets.UTF_8);
            Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return target;
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // Best-effort temp cleanup.
            }
        }
    }

    private static Path createPrivateTempFile(Path dir) throws IOException {
        try {
            return Files.createTempFile(dir, ".aria-", ".tmp",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (UnsupportedOperationException ignored) {
            return Files.createTempFile(dir, ".aria-", ".tmp");
        }
    }

    private String truncateWithSuffix(String fullYaml, String sha256, @Nullable Path target) {
        String location = target == null ? "" : " -> " + target.toAbsolutePath();
        String suffix = "\n# ... spilled full snapshot (" + fullYaml.length()
                + " chars, sha256=" + sha256.substring(0, 12) + ")" + location + "\n";
        if (suffix.length() >= maxInlineChars) {
            return suffix.substring(0, maxInlineChars);
        }
        int keep = maxInlineChars - suffix.length();
        return fullYaml.substring(0, keep) + suffix;
    }

    /**
     * Validates that a fenced element ref belongs to the current active snapshot generation.
     *
     * @param fencedRef ref token formatted as {@code gen=<N>:<rawRef>}
     * @return frame path owning the ref
     * @throws IllegalStateException when the ref is malformed, stale, or unknown
     */
    public String requireCurrentRef(String fencedRef) {
        SnapshotState snap = java.util.Objects.requireNonNull(state.get(), "state");
        long current = snap.generation();
        if (fencedRef == null || !fencedRef.startsWith("gen=")) {
            throw new IllegalStateException("Malformed generation-fenced ref: " + fencedRef);
        }
        int colon = fencedRef.indexOf(':');
        if (colon <= 4 || colon >= fencedRef.length() - 1) {
            throw new IllegalStateException("Malformed generation-fenced ref: " + fencedRef);
        }
        long refGen;
        try {
            refGen = Long.parseLong(fencedRef.substring(4, colon));
        } catch (NumberFormatException ex) {
            throw new IllegalStateException("Invalid generation number in ref: " + fencedRef, ex);
        }
        if (refGen != current) {
            throw new IllegalStateException(
                    "Stale ARIA ref generation " + refGen + "; current generation is " + current);
        }
        String framePath = snap.refs().get(fencedRef);
        if (framePath == null) {
            throw new IllegalStateException("Unknown ref in active generation " + current + ": " + fencedRef);
        }
        return framePath;
    }

    /**
     * Formats a raw element ref with a snapshot generation prefix.
     *
     * @param generation snapshot generation
     * @param rawRef raw element ref id
     * @return generation-fenced ref string
     */
    public static String formatRef(long generation, String rawRef) {
        return "gen=" + generation + ":" + rawRef;
    }

    /**
     * Returns the latest published snapshot generation number.
     *
     * @return current generation
     */
    public long currentGeneration() {
        return java.util.Objects.requireNonNull(state.get(), "state").generation();
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
