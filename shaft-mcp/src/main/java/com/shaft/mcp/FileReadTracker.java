package com.shaft.mcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Confinement-aware read-before-edit tracker keyed by {@link Path#toRealPath} and {@code (mtime, sha256)}.
 */
public final class FileReadTracker {
    /** Recorded snapshot of a file previously read by the agent. */
    public record Snapshot(long lastModifiedMillis, String sha256Hex) {
    }

    private final Path workspaceRoot;
    private final Map<Path, Snapshot> reads = new ConcurrentHashMap<>();

    /** Creates a tracker confined to {@code workspaceRoot}. */
    public FileReadTracker(Path workspaceRoot) throws IOException {
        this.workspaceRoot = Objects.requireNonNull(workspaceRoot, "workspaceRoot").toRealPath();
    }

    /** Records a read snapshot after verifying realpath confinement inside the workspace. */
    public Snapshot recordRead(Path path) throws IOException {
        Path real = requireConfined(path);
        Snapshot snap = snapshot(real);
        reads.put(real, snap);
        return snap;
    }

    /** Verifies {@code path} was previously read and has not drifted on disk before allowing edit. */
    public void verifyFreshForEdit(Path path) throws IOException {
        Path real = requireConfined(path);
        Snapshot prior = reads.get(real);
        if (prior == null) {
            throw new IllegalStateException("Read-before-edit violation: file was not read first: " + real.getFileName());
        }
        Snapshot current = snapshot(real);
        if (current.lastModifiedMillis() != prior.lastModifiedMillis()
                || !current.sha256Hex().equals(prior.sha256Hex())) {
            throw new IllegalStateException("Stale edit rejected: file changed on disk since last read: " + real.getFileName());
        }
    }

    /** Resolves {@code path} to its real path and enforces confinement under {@code workspaceRoot}. */
    public Path requireConfined(Path path) throws IOException {
        Path real = Objects.requireNonNull(path, "path").toRealPath();
        if (!real.startsWith(workspaceRoot)) {
            throw new SecurityException("Path escapes workspace boundary: " + real.getFileName());
        }
        return real;
    }

    private static Snapshot snapshot(Path real) throws IOException {
        long mtime = Files.getLastModifiedTime(real).toMillis();
        byte[] bytes = Files.readAllBytes(real);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return new Snapshot(mtime, HexFormat.of().formatHex(md.digest(bytes)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
