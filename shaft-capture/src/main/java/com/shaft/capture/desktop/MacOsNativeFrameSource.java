package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Native macOS ScreenCaptureKit / CGDisplayStream / CoreGraphics frame source using JDK 25 FFM
 * ({@code ScreenCaptureKit.framework}, {@code CoreGraphics.framework}, {@code CoreFoundation.framework})
 * with HUD window exclusion and {@link RobotFrameSource} fallback when unavailable.
 */
public final class MacOsNativeFrameSource implements DesktopFrameCapturer.FrameSource, AutoCloseable {
    private static final Logger LOG = Logger.getLogger(MacOsNativeFrameSource.class.getName());
    private static final long MAX_FRAME_BYTES = 256L * 1024L * 1024L;
    private static final String CORE_GRAPHICS =
            "/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics";
    private static final String CORE_FOUNDATION =
            "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation";
    private static final String SCREEN_CAPTURE_KIT =
            "/System/Library/Frameworks/ScreenCaptureKit.framework/ScreenCaptureKit";
    private static final String OBJC_RUNTIME = "/usr/lib/libobjc.A.dylib";
    static final int K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY = 1;
    static final int K_CG_WINDOW_LIST_OPTION_ON_SCREEN_BELOW_WINDOW = 1 << 2;
    private static final int K_CG_NULL_WINDOW_ID = 0;
    private static final int K_CG_WINDOW_IMAGE_DEFAULT = 0;
    private static final StructLayout CG_POINT = MemoryLayout.structLayout(
            ValueLayout.JAVA_DOUBLE.withName("x"),
            ValueLayout.JAVA_DOUBLE.withName("y"));
    private static final StructLayout CG_SIZE = MemoryLayout.structLayout(
            ValueLayout.JAVA_DOUBLE.withName("width"),
            ValueLayout.JAVA_DOUBLE.withName("height"));
    private static final StructLayout CG_RECT = MemoryLayout.structLayout(
            CG_POINT.withName("origin"),
            CG_SIZE.withName("size"));
    private static final VarHandle RECT_X = CG_RECT.varHandle(
            MemoryLayout.PathElement.groupElement("origin"),
            MemoryLayout.PathElement.groupElement("x"));
    private static final VarHandle RECT_Y = CG_RECT.varHandle(
            MemoryLayout.PathElement.groupElement("origin"),
            MemoryLayout.PathElement.groupElement("y"));
    private static final VarHandle RECT_W = CG_RECT.varHandle(
            MemoryLayout.PathElement.groupElement("size"),
            MemoryLayout.PathElement.groupElement("width"));
    private static final VarHandle RECT_H = CG_RECT.varHandle(
            MemoryLayout.PathElement.groupElement("size"),
            MemoryLayout.PathElement.groupElement("height"));

    @FunctionalInterface
    interface ScreenCaptureKitDelegate {
        @Nullable BufferedImage tryCapture(Set<Long> excludedWindowIds);
    }

    private record CaptureTelemetry(String backend, long durationNanos) {
    }

    private final DesktopFrameCapturer.FrameSource fallback;
    private final @Nullable MacOsScreenCaptureKit ownedSck;
    private final ScreenCaptureKitDelegate sckDelegate;
    private final Function<Arena, CgHandles> handleLoader;
    private final Supplier<long[]> onScreenWindowSupplier;
    private final BooleanSupplier osCheck;
    private volatile Set<Long> excludedWindowIds = Set.of();
    private volatile CaptureTelemetry lastTelemetry = new CaptureTelemetry("robot-fallback", -1L);
    private @Nullable Arena cgArena;
    private @Nullable CgHandles cgHandles;
    private volatile boolean closed;

    /** Creates a macOS CoreGraphics/ScreenCaptureKit frame source with {@link RobotFrameSource} fallback. */
    public MacOsNativeFrameSource() {
        this(new RobotFrameSource(), Set.of(), true);
    }

    /**
     * Creates a macOS frame source with an explicit fallback.
     *
     * @param fallback fallback frame source
     */
    public MacOsNativeFrameSource(DesktopFrameCapturer.FrameSource fallback) {
        this(fallback, Set.of(), true);
    }

    /**
     * Creates a macOS frame source with an explicit fallback and HUD window exclusion set.
     *
     * @param fallback fallback frame source
     * @param excludedWindowIds macOS {@code CGWindowID} values excluded from capture
     */
    public MacOsNativeFrameSource(DesktopFrameCapturer.FrameSource fallback, Set<Long> excludedWindowIds) {
        this(fallback, excludedWindowIds, true);
    }

    private MacOsNativeFrameSource(
            DesktopFrameCapturer.FrameSource fallback,
            Set<Long> excludedWindowIds,
            boolean enableNativeSck) {
        this.fallback = fallback;
        this.excludedWindowIds = excludedWindowIds == null ? Set.of() : Set.copyOf(excludedWindowIds);
        this.handleLoader = MacOsNativeFrameSource::resolveHandles;
        this.onScreenWindowSupplier = MacOsWindowBoundsLookup::listOnScreenWindowIds;
        this.osCheck = MacOsNativeFrameSource::isMacOs;
        if (enableNativeSck) {
            MacOsScreenCaptureKit sck = new MacOsScreenCaptureKit(this.osCheck, this::getOrInitHandles);
            this.ownedSck = sck;
            this.sckDelegate = sck::tryCapture;
        } else {
            this.ownedSck = null;
            this.sckDelegate = ids -> null;
        }
    }

    MacOsNativeFrameSource(
            DesktopFrameCapturer.FrameSource fallback,
            Set<Long> excludedWindowIds,
            ScreenCaptureKitDelegate sckDelegate) {
        this(fallback, excludedWindowIds, sckDelegate, MacOsNativeFrameSource::resolveHandles,
                MacOsWindowBoundsLookup::listOnScreenWindowIds, MacOsNativeFrameSource::isMacOs);
    }

    MacOsNativeFrameSource(
            DesktopFrameCapturer.FrameSource fallback,
            Set<Long> excludedWindowIds,
            ScreenCaptureKitDelegate sckDelegate,
            Function<Arena, CgHandles> handleLoader,
            Supplier<long[]> onScreenWindowSupplier,
            BooleanSupplier osCheck) {
        this.fallback = fallback;
        this.excludedWindowIds = excludedWindowIds == null ? Set.of() : Set.copyOf(excludedWindowIds);
        this.ownedSck = null;
        this.sckDelegate = sckDelegate;
        this.handleLoader = handleLoader;
        this.onScreenWindowSupplier = onScreenWindowSupplier;
        this.osCheck = osCheck;
    }

    /** Returns {@code true} when running on macOS. */
    public static boolean isMacOs() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("mac") || os.contains("darwin");
    }

    /**
     * Probes whether macOS {@code ScreenCaptureKit} ({@code SCShareableContent}) is loadable.
     *
     * @return {@code true} when ScreenCaptureKit framework and ObjC runtime resolve on macOS
     */
    public static boolean isScreenCaptureKitAvailable() {
        return probeMacLibrary(SCREEN_CAPTURE_KIT) && probeMacLibrary(OBJC_RUNTIME, "objc_getClass");
    }

    /**
     * Probes whether CoreGraphics {@code CGDisplayStream} symbols are present on macOS.
     *
     * @return {@code true} when {@code CGDisplayStreamCreate}, {@code Start}, and {@code Stop} resolve
     */
    public static boolean isCgDisplayStreamAvailable() {
        return probeMacLibrary(CORE_GRAPHICS, "CGDisplayStreamCreate", "CGDisplayStreamStart", "CGDisplayStreamStop");
    }

    static boolean probeMacLibrary(String path, String... symbols) {
        if (!isMacOs()) {
            return false;
        }
        try (Arena arena = Arena.ofConfined()) {
            return WindowsNativeFrameSource.hasAllSymbols(SymbolLookup.libraryLookup(path, arena), symbols);
        } catch (Throwable ex) {
            return false;
        }
    }

    /**
     * Configures macOS {@code CGWindowID} values excluded natively during capture.
     *
     * @param windowIds HUD window IDs
     */
    public void setExcludedWindowIds(Set<Long> windowIds) {
        this.excludedWindowIds = windowIds == null ? Set.of() : Set.copyOf(windowIds);
    }

    /**
     * Returns configured excluded macOS {@code CGWindowID} values.
     *
     * @return immutable window ID set
     */
    public Set<Long> excludedWindowIds() {
        return Set.copyOf(excludedWindowIds);
    }

    /** Returns the active backend label from the most recent capture. */
    public String backendName() {
        return lastTelemetry.backend();
    }

    /** Returns the duration of the most recent capture in nanoseconds, or {@code -1}. */
    public long lastCaptureNanos() {
        return lastTelemetry.durationNanos();
    }

    record CgHandles(
            MethodHandle mainDisplayId,
            MethodHandle displayBounds,
            MethodHandle createImage,
            MethodHandle createImageFromArray,
            MethodHandle cfArrayCreate,
            MethodHandle imgWidth,
            MethodHandle imgHeight,
            MethodHandle imgBpr,
            MethodHandle imgBpp,
            MethodHandle dataProvider,
            MethodHandle copyData,
            MethodHandle cgRelease,
            MethodHandle cfDataPtr,
            MethodHandle cfDataLen,
            MethodHandle cfRelease) {
    }

    /** Releases cached ScreenCaptureKit and CoreGraphics/CoreFoundation FFM handles and shared arena idempotently. */
    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            if (ownedSck != null) {
                ownedSck.close();
            }
        } finally {
            cgHandles = null;
            closeArenaQuietly();
        }
    }

    // Owned by this AutoCloseable instance and closed deterministically in close().
    @SuppressWarnings("MustBeClosedChecker")
    private synchronized @Nullable CgHandles getOrInitHandles() {
        if (closed) {
            return null;
        }
        if (cgHandles != null) {
            return cgHandles;
        }
        try {
            Arena shared = Arena.ofShared();
            cgArena = shared;
            CgHandles resolved = handleLoader.apply(shared);
            cgHandles = resolved;
            return resolved;
        } catch (Throwable ex) {
            closeArenaQuietly();
            LOG.fine("CoreGraphics handle initialization failed: " + ex.getMessage());
            return null;
        }
    }

    private void closeArenaQuietly() {
        Arena arena = cgArena;
        cgArena = null;
        if (arena != null) {
            arena.close();
        }
    }

    private record CaptureAttempt(BufferedImage image, boolean nativelyExcluded) {
    }

    @Override
    public synchronized BufferedImage capture() {
        long start = System.nanoTime();
        Set<Long> excluded = this.excludedWindowIds;
        BufferedImage sck = sckDelegate.tryCapture(excluded);
        int[] listArgs = resolveCgListOptionAndWindow(excluded);
        CaptureAttempt cg = (sck == null && osCheck.getAsBoolean())
                ? tryCaptureCoreGraphics(excluded, listArgs)
                : null;
        String backend = selectBackendName(sck != null, cg != null, cg != null && cg.nativelyExcluded());
        BufferedImage image = sck != null ? sck : (cg != null ? cg.image() : fallback.capture());
        lastTelemetry = new CaptureTelemetry(backend, System.nanoTime() - start);
        return image;
    }

    static String selectBackendName(boolean sckCaptured, boolean cgCaptured, boolean hudExcluded) {
        if (sckCaptured) {
            return "screencapturekit";
        }
        if (cgCaptured) {
            return hudExcluded ? "coregraphics-excluded" : "coregraphics";
        }
        return "robot-fallback";
    }

    static boolean isValidCgWindowId(@Nullable Long id) {
        return id != null && id > 0L && id <= 0xFFFFFFFFL;
    }

    /**
     * Counts valid unsigned 32-bit {@code CGWindowID} entries in {@code excluded}.
     *
     * @param excluded configured HUD window IDs
     * @return count of valid window IDs
     */
    static int countValidCgWindowIds(@Nullable Set<Long> excluded) {
        if (excluded == null || excluded.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (Long id : excluded) {
            if (isValidCgWindowId(id)) {
                count++;
            }
        }
        return count;
    }

    /**
     * Resolves {@code CGWindowListCreateImage} options using
     * {@code kCGWindowListOptionOnScreenBelowWindow} for a single topmost HUD window ID
     * (unsigned 32-bit {@code CGWindowID} in {@code 1..0xFFFFFFFFL}). Multi-HUD masking
     * above non-HUD windows is handled downstream by {@link HudWindowMasker}.
     *
     * @param excluded configured HUD window IDs
     * @return {@code [listOption, windowId]} pair for CoreGraphics
     */
    static int[] resolveCgListOptionAndWindow(@Nullable Set<Long> excluded) {
        if (excluded != null && !excluded.isEmpty()) {
            for (Long id : excluded) {
                if (isValidCgWindowId(id)) {
                    return new int[]{
                            K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY | K_CG_WINDOW_LIST_OPTION_ON_SCREEN_BELOW_WINDOW,
                            (int) id.longValue()};
                }
            }
        }
        return new int[]{K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY, K_CG_NULL_WINDOW_ID};
    }

    /**
     * Filters on-screen {@code CGWindowID} values by dropping excluded and invalid IDs while
     * preserving the front-to-back order returned by CoreGraphics.
     *
     * @param onScreenIds front-to-back on-screen window IDs
     * @param excluded window IDs to omit
     * @return ordered array of valid window IDs not present in {@code excluded}
     */
    static long[] filterExcludedWindowIds(long[] onScreenIds, Set<Long> excluded) {
        long[] kept = new long[onScreenIds.length];
        int n = 0;
        for (long id : onScreenIds) {
            if (isValidCgWindowId(id) && !excluded.contains(id)) {
                kept[n++] = id;
            }
        }
        return Arrays.copyOf(kept, n);
    }

    private synchronized @Nullable CaptureAttempt tryCaptureCoreGraphics(Set<Long> excluded, int[] listArgs) {
        CgHandles h = getOrInitHandles();
        if (h == null) {
            return null;
        }
        try (Arena scratch = Arena.ofConfined()) {
            int displayId = (int) h.mainDisplayId().invokeExact();
            MemorySegment bounds = (MemorySegment) h.displayBounds().invokeExact((SegmentAllocator) scratch, displayId);
            int validExcludedCount = countValidCgWindowIds(excluded);
            MemorySegment cgImg = validExcludedCount == 0
                    ? MemorySegment.NULL
                    : createExcludedCgImage(scratch, h, bounds, excluded);
            boolean nativelyExcluded = !cgImg.equals(MemorySegment.NULL);
            if (!nativelyExcluded) {
                if (validExcludedCount == 1) {
                    cgImg = (MemorySegment) h.createImage().invokeExact(
                            bounds, listArgs[0], listArgs[1], K_CG_WINDOW_IMAGE_DEFAULT);
                    nativelyExcluded = !cgImg.equals(MemorySegment.NULL);
                } else {
                    cgImg = (MemorySegment) h.createImage().invokeExact(
                            bounds, K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY, K_CG_NULL_WINDOW_ID,
                            K_CG_WINDOW_IMAGE_DEFAULT);
                }
            }
            if (cgImg.equals(MemorySegment.NULL)) {
                LOG.fine("CGWindowListCreateImage returned NULL; falling back to RobotFrameSource");
                return null;
            }
            return new CaptureAttempt(readAndReleaseCgImage(h, cgImg), nativelyExcluded);
        } catch (Throwable ex) {
            LOG.fine("CoreGraphics capture failed; falling back to RobotFrameSource: " + ex.getMessage());
            return null;
        }
    }

    private MemorySegment createExcludedCgImage(
            Arena scratch, CgHandles h, MemorySegment bounds, Set<Long> excluded) throws Throwable {
        long[] filtered = filterExcludedWindowIds(onScreenWindowSupplier.get(), excluded);
        if (filtered.length == 0) {
            return MemorySegment.NULL;
        }
        MemorySegment ptrs = scratch.allocate(ValueLayout.ADDRESS, filtered.length);
        for (int i = 0; i < filtered.length; i++) {
            ptrs.setAtIndex(ValueLayout.ADDRESS, i, MemorySegment.ofAddress(filtered[i]));
        }
        MemorySegment cfArray = (MemorySegment) h.cfArrayCreate().invokeExact(
                MemorySegment.NULL, ptrs, (long) filtered.length, MemorySegment.NULL);
        if (cfArray.equals(MemorySegment.NULL)) {
            return MemorySegment.NULL;
        }
        try {
            return (MemorySegment) h.createImageFromArray().invokeExact(bounds, cfArray, K_CG_WINDOW_IMAGE_DEFAULT);
        } finally {
            releaseCfQuietly(h.cfRelease(), cfArray);
        }
    }

    private static void releaseCfQuietly(MethodHandle cfRelease, MemorySegment ref) {
        try {
            cfRelease.invokeExact(ref);
        } catch (Throwable ignored) {
            // Best-effort CoreFoundation release without masking or leaking the created CGImageRef.
        }
    }

    private static CgHandles resolveHandles(Arena arena) {
        Linker linker = Linker.nativeLinker();
        SymbolLookup cg = SymbolLookup.libraryLookup(CORE_GRAPHICS, arena);
        SymbolLookup cf = SymbolLookup.libraryLookup(CORE_FOUNDATION, arena);
        return new CgHandles(
                downcall(linker, cg, "CGMainDisplayID", FunctionDescriptor.of(ValueLayout.JAVA_INT)),
                downcall(linker, cg, "CGDisplayBounds", FunctionDescriptor.of(CG_RECT, ValueLayout.JAVA_INT)),
                downcall(linker, cg, "CGWindowListCreateImage", FunctionDescriptor.of(ValueLayout.ADDRESS, CG_RECT,
                        ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)),
                downcall(linker, cg, "CGWindowListCreateImageFromArray", FunctionDescriptor.of(ValueLayout.ADDRESS,
                        CG_RECT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)),
                downcall(linker, cf, "CFArrayCreate", FunctionDescriptor.of(ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS)),
                downcall(linker, cg, "CGImageGetWidth", FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS)),
                downcall(linker, cg, "CGImageGetHeight", FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS)),
                downcall(linker, cg, "CGImageGetBytesPerRow", FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS)),
                downcall(linker, cg, "CGImageGetBitsPerPixel", FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS)),
                downcall(linker, cg, "CGImageGetDataProvider", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                downcall(linker, cg, "CGDataProviderCopyData", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                downcall(linker, cg, "CGImageRelease", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)),
                downcall(linker, cf, "CFDataGetBytePtr", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                downcall(linker, cf, "CFDataGetLength", FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS)),
                downcall(linker, cf, "CFRelease", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)));
    }

    private static MethodHandle downcall(Linker linker, SymbolLookup lib, String name, FunctionDescriptor desc) {
        return linker.downcallHandle(lib.find(name).orElseThrow(), desc);
    }

    static BufferedImage readAndReleaseCgImage(CgHandles h, MemorySegment cgImg) throws Throwable {
        MemorySegment cfData = MemorySegment.NULL;
        try {
            long rawW = (long) h.imgWidth().invokeExact(cgImg);
            long rawH = (long) h.imgHeight().invokeExact(cgImg);
            long rawBpr = (long) h.imgBpr().invokeExact(cgImg);
            long rawBpp = (long) h.imgBpp().invokeExact(cgImg);
            if (rawW <= 0 || rawW > Integer.MAX_VALUE || rawH <= 0 || rawH > Integer.MAX_VALUE
                    || rawBpr <= 0 || rawBpr > Integer.MAX_VALUE || rawBpp != 32L) {
                throw new IllegalStateException("Invalid or unsupported CGImage metadata");
            }
            int w = (int) rawW;
            int hgt = (int) rawH;
            int bpr = (int) rawBpr;
            requireValidGeometry(w, hgt, bpr);
            MemorySegment provider = requireNonNullSegment((MemorySegment) h.dataProvider().invokeExact(cgImg),
                    "CGImageGetDataProvider returned NULL");
            cfData = requireNonNullSegment((MemorySegment) h.copyData().invokeExact(provider),
                    "CGDataProviderCopyData returned NULL");
            long len = (long) h.cfDataLen().invokeExact(cfData);
            if (len <= 0 || len > MAX_FRAME_BYTES || !hasSufficientBytes(len, w, hgt, bpr)) {
                throw new IllegalStateException("CFDataGetLength invalid for CGImage geometry");
            }
            MemorySegment rawPtr = requireNonNullSegment((MemorySegment) h.cfDataPtr().invokeExact(cfData),
                    "CFDataGetBytePtr returned NULL");
            return decodeBgra(rawPtr.reinterpret(len), len, w, hgt, bpr);
        } finally {
            if (!cfData.equals(MemorySegment.NULL)) {
                h.cfRelease().invokeExact(cfData);
            }
            h.cgRelease().invokeExact(cgImg);
        }
    }

    static void requireValidGeometry(int w, int h, int bpr) {
        if (w <= 0 || h <= 0 || bpr <= 0 || (long) bpr < (long) w * 4L
                || (long) w * h > Integer.MAX_VALUE || (long) bpr > MAX_FRAME_BYTES / h) {
            throw new IllegalStateException("Invalid CGImage dimensions");
        }
    }

    static boolean hasSufficientBytes(long len, int w, int h, int bpr) {
        long minBytes = (long) bpr * (h - 1L) + (long) w * 4L;
        return len >= minBytes;
    }

    static MemorySegment requireNonNullSegment(MemorySegment seg, String msg) {
        if (seg.equals(MemorySegment.NULL)) {
            throw new IllegalStateException(msg);
        }
        return seg;
    }

    static BufferedImage decodeBgra(MemorySegment ptr, long len, int w, int h, int bpr) {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        int[] rgb = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        if (ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
                && w > 0 && h > 0
                && (long) bpr >= (long) w * 4L
                && hasSufficientBytes(len, w, h, bpr)) {
            if ((long) bpr == (long) w * 4L) {
                MemorySegment.copy(ptr, ValueLayout.JAVA_INT_UNALIGNED, 0L, rgb, 0, w * h);
            } else {
                for (int y = 0; y < h; y++) {
                    MemorySegment.copy(ptr, ValueLayout.JAVA_INT_UNALIGNED, (long) y * bpr, rgb, y * w, w);
                }
            }
            return image;
        }
        decodeBgraBytes(ptr, len, w, h, bpr, rgb);
        return image;
    }

    private static void decodeBgraBytes(MemorySegment ptr, long len, int w, int h, int bpr, int[] rgb) {
        for (int y = 0; y < h; y++) {
            long rowOffset = (long) y * bpr;
            for (int x = 0; x < w; x++) {
                long pxOffset = rowOffset + (long) x * 4L;
                if (pxOffset + 3L < len) {
                    int b = ptr.get(ValueLayout.JAVA_BYTE, pxOffset) & 0xFF;
                    int g = ptr.get(ValueLayout.JAVA_BYTE, pxOffset + 1L) & 0xFF;
                    int r = ptr.get(ValueLayout.JAVA_BYTE, pxOffset + 2L) & 0xFF;
                    rgb[y * w + x] = (r << 16) | (g << 8) | b;
                }
            }
        }
    }

    @Override
    public synchronized Rectangle captureBounds() {
        if (!osCheck.getAsBoolean()) {
            return fallback.captureBounds();
        }
        CgHandles h = getOrInitHandles();
        if (h == null) {
            return fallback.captureBounds();
        }
        try (Arena scratch = Arena.ofConfined()) {
            int displayId = (int) h.mainDisplayId().invokeExact();
            MemorySegment bounds = (MemorySegment) h.displayBounds().invokeExact((SegmentAllocator) scratch, displayId);
            int x = (int) Math.round((double) RECT_X.get(bounds, 0L));
            int y = (int) Math.round((double) RECT_Y.get(bounds, 0L));
            int w = (int) Math.round((double) RECT_W.get(bounds, 0L));
            int hgt = (int) Math.round((double) RECT_H.get(bounds, 0L));
            return (w > 0 && hgt > 0) ? new Rectangle(x, y, w, hgt) : fallback.captureBounds();
        } catch (Throwable ex) {
            LOG.fine("CoreGraphics bounds lookup failed; using fallback: " + ex.getMessage());
            return fallback.captureBounds();
        }
    }
}
