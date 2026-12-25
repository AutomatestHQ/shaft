package com.shaft.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Confinement-aware read-before-edit tracker keyed by {@link Path#toRealPath} and {@code (mtime, sha256)},
 * using bounded 8 KiB streaming SHA-256 and a capped LRU read table to avoid heap OOM (#8556).
 */
public final class FileReadTracker {
    static final int MAX_TRACKED_FILES = 1_024;
    static final long MAX_TRACKED_FILE_BYTES = 32L * 1024L * 1024L;
    private static final int STREAM_BUFFER_BYTES = 8 * 1024;

    /** Recorded snapshot of a file previously read by the agent. */
    public record Snapshot(long lastModifiedMillis, String sha256Hex) {
    }

    private final Path workspaceRoot;
    private final Map<Path, Snapshot> reads = Collections.synchronizedMap(
            new LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Path, Snapshot> eldest) {
                    return size() > MAX_TRACKED_FILES;
                }
            });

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
        long size = Files.size(real);
        if (size > MAX_TRACKED_FILE_BYTES) {
            throw new IllegalStateException("File exceeds read-before-edit tracking limit ("
                    + MAX_TRACKED_FILE_BYTES + " bytes): " + real.getFileName());
        }
        long mtime = Files.getLastModifiedTime(real).toMillis();
        try (InputStream in = Files.newInputStream(real)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[STREAM_BUFFER_BYTES];
            int n;
            while ((n = in.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
            return new Snapshot(mtime, HexFormat.of().formatHex(md.digest()));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
