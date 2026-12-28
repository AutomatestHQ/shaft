package com.shaft.mcp;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Pure JDK 25 FFM descriptor-pinned Linux restore-token store using {@code openat} and
 * {@code O_NOFOLLOW} to close path-resolution TOCTOU windows. Returns {@code null} from
 * {@link #defaultInstance()} on non-Linux hosts, unsupported architectures, or when required
 * libc symbols / {@code statx} cannot be used so callers fall back cleanly to {@code java.nio.file.Files}.
 */
final class LinuxNoFollowTokenStore {
    static final int AT_FDCWD = -100;
    static final int O_RDONLY = 0;
    static final int O_WRONLY = 1;
    static final int O_CREAT = 0x40;
    static final int O_EXCL = 0x80;
    static final int O_NONBLOCK = 0x800;
    static final int O_CLOEXEC = 0x80000;
    static final int AT_SYMLINK_NOFOLLOW = 0x100;
    static final int AT_EMPTY_PATH = 0x1000;
    static final int STATX_TYPE = 0x1;
    static final int S_IFMT = 0xF000;
    static final int S_IFREG = 0x8000;
    static final int S_IFLNK = 0xA000;
    static final int EPERM = 1;
    static final int ENOENT = 2;
    static final int EINTR = 4;
    static final int EIO = 5;
    static final int EEXIST = 17;
    static final int ENOSYS = 38;
    static final int ELOOP = 40;
    static final int MODE_DIR = 0700;
    static final int MODE_FILE = 0600;
    static final long STATX_SIZE = 256L;
    static final long STATX_ALIGN = 8L;
    static final long STATX_MODE_OFFSET = 28L;

    /** Architecture-specific Linux {@code openat} flag bits. */
    record LinuxFlags(int oDirectory, int oNoFollow) {
    }

    /** Injectable POSIX descriptor operations for deterministic unit testing. */
    interface PosixOps {
        int openat(int dirFd, String name, int flags, int mode, int[] errnoOut);

        int mkdirat(int dirFd, String name, int mode, int[] errnoOut);

        int fchmod(int fd, int mode, int[] errnoOut);

        long read(int fd, MemorySegment buf, long count, int[] errnoOut);

        long write(int fd, MemorySegment buf, long count, int[] errnoOut);

        int renameat(int oldDirFd, String oldName, int newDirFd, String newName, int[] errnoOut);

        int unlinkat(int dirFd, String name, int flags, int[] errnoOut);

        /** Returns unsigned 16-bit {@code stx_mode} from {@code statx}, or {@code -1} on error. */
        int statxMode(int dirFd, String name, int flags, int[] errnoOut);

        /** Closes a file descriptor, populating {@code errnoOut[0]} on error. */
        int close(int fd, int[] errnoOut);
    }

    private static final class DefaultHolder {
        private static final @Nullable LinuxNoFollowTokenStore INSTANCE = tryCreateDefault();
    }

    private final PosixOps ops;
    private final LinuxFlags flags;

    LinuxNoFollowTokenStore(PosixOps ops, LinuxFlags flags) {
        this.ops = ops;
        this.flags = flags;
    }

    static @Nullable LinuxNoFollowTokenStore defaultInstance() {
        return DefaultHolder.INSTANCE;
    }

    /**
     * Resolves architecture-specific Linux {@code O_DIRECTORY} and {@code O_NOFOLLOW} constants.
     *
     * @param osName JVM {@code os.name} value
     * @param osArch JVM {@code os.arch} value
     * @return resolved flags, or {@code null} when not Linux or architecture is unsupported
     */
    static @Nullable LinuxFlags flagsFor(@Nullable String osName, @Nullable String osArch) {
        if (osName == null || osArch == null) {
            return null;
        }
        if (!osName.toLowerCase(Locale.ROOT).contains("linux")) {
            return null;
        }
        return switch (osArch.toLowerCase(Locale.ROOT).trim()) {
            case "x86_64", "amd64", "riscv64", "s390x" -> new LinuxFlags(0x10000, 0x20000);
            case "aarch64", "arm64" -> new LinuxFlags(0x4000, 0x10000);
            default -> null;
        };
    }

    private static @Nullable LinuxNoFollowTokenStore tryCreateDefault() {
        LinuxFlags resolved = flagsFor(
                System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
        if (resolved == null || ValueLayout.ADDRESS.byteSize() != 8L) {
            return null;
        }
        try {
            NativePosixOps nativeOps = NativePosixOps.create(Linker.nativeLinker().defaultLookup());
            if (nativeOps == null) {
                return null;
            }
            int[] errno = new int[1];
            if (nativeOps.statxMode(AT_FDCWD, "/", 0, errno) < 0) {
                return null;
            }
            return new LinuxNoFollowTokenStore(nativeOps, resolved);
        } catch (LinkageError | RuntimeException ignored) {
            return null;
        }
    }

    /**
     * Saves a trimmed restore token atomically using descriptor-pinned {@code openat} calls.
     *
     * @param normalized normalized target file path
     * @param trimmedToken validated trimmed token content
     * @throws IOException when a symlink component is encountered or a POSIX operation fails
     */
    void saveToken(Path normalized, String trimmedToken) throws IOException {
        Path abs = normalized.toAbsolutePath().normalize();
        Path parent = abs.getParent();
        Path leafPath = abs.getFileName();
        if (parent == null || leafPath == null) {
            throw new IOException("Invalid restore_token path: " + normalized);
        }
        byte[] bytes = trimmedToken.getBytes(StandardCharsets.UTF_8);
        int dirFd = openParentDir(parent, true);
        try {
            writeTokenPinned(dirFd, leafPath.toString(), bytes, abs);
        } finally {
            closeQuietly(dirFd);
        }
    }

    /**
     * Loads a restore token up to {@code maxBytes} using descriptor-pinned {@code openat} calls.
     *
     * @param normalized normalized target file path
     * @param maxBytes maximum allowed byte length before rejecting the file
     * @return trimmed UTF-8 contents, or {@code null} if missing, unsafe, oversized, or unreadable
     */
    @Nullable String loadToken(Path normalized, int maxBytes) {
        if (maxBytes < 0 || maxBytes == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("maxBytes must be in [0, Integer.MAX_VALUE - 1].");
        }
        Path abs = normalized.toAbsolutePath().normalize();
        Path parent = abs.getParent();
        Path leafPath = abs.getFileName();
        if (parent == null || leafPath == null) {
            return null;
        }
        int dirFd;
        try {
            dirFd = openParentDir(parent, false);
        } catch (IOException ignored) {
            return null;
        }
        if (dirFd < 0) {
            return null;
        }
        try {
            return openAndReadRegularToken(dirFd, leafPath.toString(), maxBytes);
        } finally {
            closeQuietly(dirFd);
        }
    }

    private @Nullable String openAndReadRegularToken(int dirFd, String leaf, int maxBytes) {
        int[] errno = new int[1];
        int openFlags = O_RDONLY | flags.oNoFollow() | O_CLOEXEC | O_NONBLOCK;
        int fd = ops.openat(dirFd, leaf, openFlags, 0, errno);
        if (fd < 0) {
            return null;
        }
        try {
            if (!isRegularFile(fd, errno)) {
                return null;
            }
            return readBoundedUtf8(fd, maxBytes, errno);
        } finally {
            closeQuietly(fd);
        }
    }

    /**
     * Walks each path component of {@code normalizedParent} from {@code /} using
     * {@code openat(..., O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC)} so every directory hop is
     * descriptor-pinned without following symlinks.
     *
     * <p>Immutable distributions that place top-level root symlinks in user paths (for example
     * {@code /home -> /var/home} on Fedora Silverblue / OSTree) are intentionally rejected with
     * {@code ELOOP}, matching {@link LinuxDisplayServerBridge#hasSymlinkDirectoryComponent(Path)}.
     * Callers on such hosts should configure a canonical physical directory path (such as
     * {@code /var/home/...} via {@code XDG_CONFIG_HOME}).
     *
     * @param normalizedParent normalized absolute parent directory
     * @param createMissing whether missing directory components should be created with {@code 0700}
     * @return pinned directory file descriptor, or {@code -1} when missing and {@code createMissing} is false
     * @throws IOException when a symlink directory is encountered or a POSIX operation fails
     */
    int openParentDir(Path normalizedParent, boolean createMissing) throws IOException {
        int[] errno = new int[1];
        int rootFlags = O_RDONLY | flags.oDirectory() | O_CLOEXEC;
        int dirFd = ops.openat(AT_FDCWD, "/", rootFlags, 0, errno);
        if (dirFd < 0) {
            if (createMissing) {
                throw new IOException("Failed to open root directory for restore_token (errno "
                        + errno[0] + "): " + normalizedParent);
            }
            return -1;
        }
        boolean transferred = false;
        try {
            int count = normalizedParent.getNameCount();
            for (int i = 0; i < count; i++) {
                String name = normalizedParent.getName(i).toString();
                int nextFd = openNextDir(dirFd, name, createMissing, normalizedParent, errno);
                closeQuietly(dirFd);
                dirFd = nextFd;
                if (dirFd < 0) {
                    return -1;
                }
            }
            transferred = true;
            return dirFd;
        } finally {
            if (!transferred && dirFd >= 0) {
                closeQuietly(dirFd);
            }
        }
    }

    private int openNextDir(int dirFd, String name, boolean createMissing, Path fullDir, int[] errno)
            throws IOException {
        int stepFlags = O_RDONLY | flags.oDirectory() | flags.oNoFollow() | O_CLOEXEC;
        int nextFd = ops.openat(dirFd, name, stepFlags, 0, errno);
        if (nextFd >= 0) {
            return nextFd;
        }
        if (!createMissing) {
            return -1;
        }
        if (errno[0] == ELOOP) {
            throw new IOException("Refusing to write restore_token inside symlink directory: " + fullDir);
        }
        if (errno[0] != ENOENT) {
            throw new IOException("Failed to open restore_token directory (errno "
                    + errno[0] + "): " + fullDir);
        }
        return createAndOpenDir(dirFd, name, stepFlags, fullDir, errno);
    }

    private int createAndOpenDir(int dirFd, String name, int stepFlags, Path fullDir, int[] errno)
            throws IOException {
        int mkRc = ops.mkdirat(dirFd, name, MODE_DIR, errno);
        boolean created = mkRc == 0;
        if (!created && errno[0] != EEXIST) {
            throw new IOException("Failed to create restore_token directory (errno "
                    + errno[0] + "): " + fullDir);
        }
        int nextFd = ops.openat(dirFd, name, stepFlags, 0, errno);
        if (nextFd < 0) {
            if (errno[0] == ELOOP) {
                throw new IOException("Refusing to write restore_token inside symlink directory: " + fullDir);
            }
            throw new IOException("Failed to open restore_token directory (errno "
                    + errno[0] + "): " + fullDir);
        }
        if (created && ops.fchmod(nextFd, MODE_DIR, errno) != 0) {
            closeQuietly(nextFd);
            throw new IOException("Failed to set 0700 permissions on restore_token directory (errno "
                    + errno[0] + "): " + fullDir);
        }
        return nextFd;
    }

    private void writeTokenPinned(int dirFd, String leaf, byte[] bytes, Path normalized)
            throws IOException {
        int[] errno = new int[1];
        rejectIfSymlinkLeaf(dirFd, leaf, normalized, errno);
        String tmpName = ".restore-token-" + UUID.randomUUID() + ".tmp";
        int tmpFlags = O_WRONLY | O_CREAT | O_EXCL | flags.oNoFollow() | O_CLOEXEC;
        int tmpFd = ops.openat(dirFd, tmpName, tmpFlags, MODE_FILE, errno);
        if (tmpFd < 0) {
            throw new IOException("Failed to create restore_token temp file (errno "
                    + errno[0] + "): " + normalized);
        }
        boolean tmpClosed = false;
        boolean renamed = false;
        try {
            if (ops.fchmod(tmpFd, MODE_FILE, errno) != 0) {
                throw new IOException("Failed to set 0600 permissions on restore_token temp file (errno "
                        + errno[0] + "): " + normalized);
            }
            writeAll(tmpFd, bytes, errno, normalized);
            tmpClosed = true;
            if (ops.close(tmpFd, errno) != 0) {
                throw new IOException("Failed to close restore_token temp file (errno "
                        + errno[0] + "): " + normalized);
            }
            rejectIfSymlinkLeaf(dirFd, leaf, normalized, errno);
            if (ops.renameat(dirFd, tmpName, dirFd, leaf, errno) != 0) {
                throw new IOException("Failed to replace restore_token atomically (errno "
                        + errno[0] + "): " + normalized);
            }
            renamed = true;
        } finally {
            if (!tmpClosed) {
                closeQuietly(tmpFd);
            }
            if (!renamed) {
                ops.unlinkat(dirFd, tmpName, 0, errno);
            }
        }
    }

    private void closeQuietly(int fd) {
        ops.close(fd, new int[1]);
    }

    private void rejectIfSymlinkLeaf(int dirFd, String leaf, Path normalized, int[] errno)
            throws IOException {
        int mode = ops.statxMode(dirFd, leaf, AT_SYMLINK_NOFOLLOW, errno);
        if (mode >= 0) {
            if ((mode & S_IFMT) == S_IFLNK) {
                throw new IOException("Refusing to write restore_token through symlink: " + normalized);
            }
            return;
        }
        if (errno[0] == ENOENT) {
            return;
        }
        throw new IOException("Failed to inspect restore_token target (errno "
                + errno[0] + "): " + normalized);
    }

    private boolean isRegularFile(int fd, int[] errno) {
        int mode = ops.statxMode(fd, "", AT_EMPTY_PATH, errno);
        return mode >= 0 && (mode & S_IFMT) == S_IFREG;
    }

    private void writeAll(int fd, byte[] bytes, int[] errno, Path normalized) throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocateFrom(ValueLayout.JAVA_BYTE, bytes);
            long total = 0L;
            while (total < bytes.length) {
                long remaining = bytes.length - total;
                long written = ops.write(fd, buf.asSlice(total, remaining), remaining, errno);
                if (written < 0) {
                    if (errno[0] == EINTR) {
                        continue;
                    }
                    throw new IOException("Failed to write restore_token (errno "
                            + errno[0] + "): " + normalized);
                }
                if (written == 0) {
                    throw new IOException("Short write while saving restore_token: " + normalized);
                }
                total += written;
            }
        }
    }

    private @Nullable String readBoundedUtf8(int fd, int maxBytes, int[] errno) {
        int limit = maxBytes + 1;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocate(limit);
            int total = 0;
            while (total < limit) {
                long remaining = (long) limit - total;
                long count = ops.read(fd, buf.asSlice(total, remaining), remaining, errno);
                if (count < 0) {
                    if (errno[0] == EINTR) {
                        continue;
                    }
                    return null;
                }
                if (count == 0) {
                    break;
                }
                total += (int) count;
            }
            if (total > maxBytes) {
                return null;
            }
            byte[] data = buf.asSlice(0, total).toArray(ValueLayout.JAVA_BYTE);
            return new String(data, StandardCharsets.UTF_8).trim();
        }
    }

    /** FFM-backed {@link PosixOps} linked against the standard C library. */
    private static final class NativePosixOps implements PosixOps {
        private static final Linker.Option CAPTURE_ERRNO = Linker.Option.captureCallState("errno");
        private static final StructLayout CALL_STATE_LAYOUT = Linker.Option.captureStateLayout();
        private static final VarHandle ERRNO_HANDLE =
                CALL_STATE_LAYOUT.varHandle(MemoryLayout.PathElement.groupElement("errno"));

        private final MethodHandle openat;
        private final MethodHandle mkdirat;
        private final MethodHandle fchmod;
        private final MethodHandle read;
        private final MethodHandle write;
        private final MethodHandle renameat;
        private final MethodHandle unlinkat;
        private final MethodHandle statx;
        private final MethodHandle close;

        private NativePosixOps(
                MethodHandle openat,
                MethodHandle mkdirat,
                MethodHandle fchmod,
                MethodHandle read,
                MethodHandle write,
                MethodHandle renameat,
                MethodHandle unlinkat,
                MethodHandle statx,
                MethodHandle close) {
            this.openat = openat;
            this.mkdirat = mkdirat;
            this.fchmod = fchmod;
            this.read = read;
            this.write = write;
            this.renameat = renameat;
            this.unlinkat = unlinkat;
            this.statx = statx;
            this.close = close;
        }

        static @Nullable NativePosixOps create(SymbolLookup lookup) {
            Linker linker = Linker.nativeLinker();
            MethodHandle openat = downcall(linker, lookup, "openat",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT),
                    CAPTURE_ERRNO, Linker.Option.firstVariadicArg(3));
            MethodHandle mkdirat = downcall(linker, lookup, "mkdirat",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT),
                    CAPTURE_ERRNO);
            MethodHandle fchmod = downcall(linker, lookup, "fchmod",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT),
                    CAPTURE_ERRNO);
            MethodHandle read = downcall(linker, lookup, "read",
                    FunctionDescriptor.of(ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG),
                    CAPTURE_ERRNO);
            MethodHandle write = downcall(linker, lookup, "write",
                    FunctionDescriptor.of(ValueLayout.JAVA_LONG,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG),
                    CAPTURE_ERRNO);
            MethodHandle renameat = downcall(linker, lookup, "renameat",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS),
                    CAPTURE_ERRNO);
            MethodHandle unlinkat = downcall(linker, lookup, "unlinkat",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT),
                    CAPTURE_ERRNO);
            MethodHandle statx = downcall(linker, lookup, "statx",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS),
                    CAPTURE_ERRNO);
            MethodHandle close = downcall(linker, lookup, "close",
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT),
                    CAPTURE_ERRNO);
            if (openat == null || mkdirat == null || fchmod == null || read == null
                    || write == null || renameat == null || unlinkat == null
                    || statx == null || close == null) {
                return null;
            }
            return new NativePosixOps(openat, mkdirat, fchmod, read, write, renameat, unlinkat, statx, close);
        }

        private static @Nullable MethodHandle downcall(
                Linker linker, SymbolLookup lookup, String symbol,
                FunctionDescriptor descriptor, Linker.Option... options) {
            Optional<MemorySegment> addr = lookup.find(symbol);
            return addr.map(segment -> linker.downcallHandle(segment, descriptor, options)).orElse(null);
        }

        private static int captureErrno(MemorySegment callState) {
            return (int) ERRNO_HANDLE.get(callState, 0L);
        }

        @Override
        public int openat(int dirFd, String name, int flags, int mode, int[] errnoOut) {
            errnoOut[0] = 0;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment callState = arena.allocate(CALL_STATE_LAYOUT);
                MemorySegment nameSeg = arena.allocateFrom(name, StandardCharsets.UTF_8);
                int rc = (int) openat.invokeExact(callState, dirFd, nameSeg, flags, mode);
                if (rc < 0) {
                    errnoOut[0] = captureErrno(callState);
                }
                return rc;
            } catch (Throwable ex) {
                throw new IllegalStateException("openat downcall failed", ex);
            }
        }

        @Override
        public int mkdirat(int dirFd, String name, int mode, int[] errnoOut) {
            errnoOut[0] = 0;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment callState = arena.allocate(CALL_STATE_LAYOUT);
                MemorySegment nameSeg = arena.allocateFrom(name, StandardCharsets.UTF_8);
                int rc = (int) mkdirat.invokeExact(callState, dirFd, nameSeg, mode);
                if (rc < 0) {
                    errnoOut[0] = captureErrno(callState);
                }
                return rc;
            } catch (Throwable ex) {
                throw new IllegalStateException("mkdirat downcall failed", ex);
            }
        }

        @Override
        public int fchmod(int fd, int mode, int[] errnoOut) {
            errnoOut[0] = 0;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment callState = arena.allocate(CALL_STATE_LAYOUT);
                int rc = (int) fchmod.invokeExact(callState, fd, mode);
                if (rc < 0) {
                    errnoOut[0] = captureErrno(callState);
                }
                return rc;
            } catch (Throwable ex) {
                throw new IllegalStateException("fchmod downcall failed", ex);
            }
        }

        @Override
        public long read(int fd, MemorySegment buf, long count, int[] errnoOut) {
            errnoOut[0] = 0;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment callState = arena.allocate(CALL_STATE_LAYOUT);
                long rc = (long) read.invokeExact(callState, fd, buf, count);
                if (rc < 0) {
                    errnoOut[0] = captureErrno(callState);
                }
                return rc;
            } catch (Throwable ex) {
                throw new IllegalStateException("read downcall failed", ex);
            }
        }

        @Override
        public long write(int fd, MemorySegment buf, long count, int[] errnoOut) {
            errnoOut[0] = 0;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment callState = arena.allocate(CALL_STATE_LAYOUT);
                long rc = (long) write.invokeExact(callState, fd, buf, count);
                if (rc < 0) {
                    errnoOut[0] = captureErrno(callState);
                }
                return rc;
            } catch (Throwable ex) {
                throw new IllegalStateException("write downcall failed", ex);
            }
        }

        @Override
        public int renameat(int oldDirFd, String oldName, int newDirFd, String newName, int[] errnoOut) {
            errnoOut[0] = 0;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment callState = arena.allocate(CALL_STATE_LAYOUT);
                MemorySegment oldSeg = arena.allocateFrom(oldName, StandardCharsets.UTF_8);
                MemorySegment newSeg = arena.allocateFrom(newName, StandardCharsets.UTF_8);
                int rc = (int) renameat.invokeExact(callState, oldDirFd, oldSeg, newDirFd, newSeg);
                if (rc < 0) {
                    errnoOut[0] = captureErrno(callState);
                }
                return rc;
            } catch (Throwable ex) {
                throw new IllegalStateException("renameat downcall failed", ex);
            }
        }

        @Override
        public int unlinkat(int dirFd, String name, int flags, int[] errnoOut) {
            errnoOut[0] = 0;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment callState = arena.allocate(CALL_STATE_LAYOUT);
                MemorySegment nameSeg = arena.allocateFrom(name, StandardCharsets.UTF_8);
                int rc = (int) unlinkat.invokeExact(callState, dirFd, nameSeg, flags);
                if (rc < 0) {
                    errnoOut[0] = captureErrno(callState);
                }
                return rc;
            } catch (Throwable ex) {
                throw new IllegalStateException("unlinkat downcall failed", ex);
            }
        }

        @Override
        public int statxMode(int dirFd, String name, int flags, int[] errnoOut) {
            errnoOut[0] = 0;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment callState = arena.allocate(CALL_STATE_LAYOUT);
                MemorySegment nameSeg = arena.allocateFrom(name, StandardCharsets.UTF_8);
                MemorySegment statxBuf = arena.allocate(STATX_SIZE, STATX_ALIGN);
                int rc = (int) statx.invokeExact(callState, dirFd, nameSeg, flags, STATX_TYPE, statxBuf);
                if (rc < 0) {
                    errnoOut[0] = captureErrno(callState);
                    return -1;
                }
                if ((statxBuf.get(ValueLayout.JAVA_INT, 0L) & STATX_TYPE) == 0) {
                    errnoOut[0] = EIO;
                    return -1;
                }
                return Short.toUnsignedInt(statxBuf.get(ValueLayout.JAVA_SHORT, STATX_MODE_OFFSET));
            } catch (Throwable ex) {
                throw new IllegalStateException("statx downcall failed", ex);
            }
        }

        @Override
        public int close(int fd, int[] errnoOut) {
            errnoOut[0] = 0;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment callState = arena.allocate(CALL_STATE_LAYOUT);
                int rc = (int) close.invokeExact(callState, fd);
                if (rc < 0) {
                    errnoOut[0] = captureErrno(callState);
                }
                return rc;
            } catch (Throwable ex) {
                throw new IllegalStateException("close downcall failed", ex);
            }
        }
    }
}
