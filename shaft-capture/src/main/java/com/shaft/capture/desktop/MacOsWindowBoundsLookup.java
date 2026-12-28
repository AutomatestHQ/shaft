package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.awt.Rectangle;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Arrays;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves macOS HUD window bounds via {@code SHAFT_MACOS_HUD_RECT_<windowId>} override or native
 * CoreGraphics {@code CGWindowListCopyWindowInfo} dictionary decoding using JDK 25 FFM.
 */
public final class MacOsWindowBoundsLookup implements WindowBoundsLookup {
    private static final Pattern BOUNDS_PATTERN = Pattern.compile("(-?\\d+),\\s*(-?\\d+),\\s*(\\d+),\\s*(\\d+)");
    private static final String CORE_GRAPHICS = "/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics";
    private static final String CORE_FOUNDATION = "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation";
    private static final int K_CF_STRING_ENCODING_UTF8 = 0x08000100;
    private static final long K_CF_NUMBER_SINT64 = 4L;
    private static final long K_CF_NUMBER_FLOAT64 = 6L;
    private static final long MAX_WINDOW_LIST_COUNT = 4096L;
    private static final String[] KEY_NAMES = {
            "kCGWindowNumber", "kCGWindowOwnerPID", "kCGWindowBounds", "X", "Y", "Width", "Height"};
    private static final Object DEFAULT_CACHE_LOCK = new Object();
    private static volatile @Nullable WindowListCache cachedDefault;

    record CfApi(
            MethodHandle copyWindowInfo,
            MethodHandle arrayCount,
            MethodHandle arrayAt,
            MethodHandle strCreate,
            MethodHandle dictGet,
            MethodHandle numGet,
            MethodHandle cfRelease) {
    }

    /**
     * Reusable CoreGraphics/CoreFoundation symbol handle and {@code CFStringRef} key table cache.
     * Avoids per-frame library symbol lookups and {@code CFStringCreateWithCString}/{@code CFRelease}
     * churn across repeated window-list queries.
     */
    static final class WindowListCache implements AutoCloseable {
        private final CfApi api;
        private final MemorySegment[] keys;
        private boolean closed;

        private WindowListCache(CfApi api, MemorySegment[] keys) {
            this.api = api;
            this.keys = keys;
        }

        static WindowListCache open(Arena arena, Function<Arena, CfApi> apiLoader) throws Throwable {
            CfApi api = apiLoader.apply(arena);
            MemorySegment[] keys = new MemorySegment[KEY_NAMES.length];
            Arrays.fill(keys, MemorySegment.NULL);
            boolean ok = false;
            try (Arena scratch = Arena.ofConfined()) {
                for (int i = 0; i < KEY_NAMES.length; i++) {
                    MemorySegment cstr = scratch.allocateFrom(KEY_NAMES[i]);
                    MemorySegment key = (MemorySegment) api.strCreate().invokeExact(
                            MemorySegment.NULL, cstr, K_CF_STRING_ENCODING_UTF8);
                    if (key.equals(MemorySegment.NULL)) {
                        throw new IllegalStateException("CFStringCreateWithCString returned NULL for " + KEY_NAMES[i]);
                    }
                    keys[i] = key;
                }
                ok = true;
                return new WindowListCache(api, keys);
            } finally {
                if (!ok) {
                    releaseKeys(api.cfRelease(), keys);
                }
            }
        }

        private final Object cacheLock = new Object();

        <T> @Nullable T query(@Nullable T fallback, WindowListOp<T> op) {
            synchronized (cacheLock) {
                if (closed) {
                    return fallback;
                }
                MemorySegment arr = MemorySegment.NULL;
                try (Arena scratch = Arena.ofConfined()) {
                    arr = (MemorySegment) api.copyWindowInfo().invokeExact(
                            MacOsNativeFrameSource.K_CG_WINDOW_LIST_OPTION_ON_SCREEN_ONLY, 0);
                    if (arr.equals(MemorySegment.NULL)) {
                        return fallback;
                    }
                    long count = (long) api.arrayCount().invokeExact(arr);
                    return count <= 0 ? fallback : op.apply(api, arr, count, keys, scratch.allocate(8L, 8L));
                } catch (Throwable ex) {
                    return fallback;
                } finally {
                    releaseQuietly(api.cfRelease(), arr);
                }
            }
        }

        @Override
        public void close() {
            synchronized (cacheLock) {
                if (closed) {
                    return;
                }
                closed = true;
                releaseKeys(api.cfRelease(), keys);
            }
        }

        private static void releaseKeys(MethodHandle cfRelease, MemorySegment[] keys) {
            for (int i = 0; i < keys.length; i++) {
                MemorySegment key = keys[i];
                keys[i] = MemorySegment.NULL;
                releaseQuietly(cfRelease, key);
            }
        }
    }

    @Override
    public @Nullable Rectangle bounds(long windowId) {
        if (!MacOsNativeFrameSource.isValidCgWindowId(windowId)) {
            return null;
        }
        String override = System.getenv("SHAFT_MACOS_HUD_RECT_" + windowId);
        if (override != null) {
            return resolveWithOverride(windowId, override);
        }
        return MacOsNativeFrameSource.isMacOs() ? queryWindowBounds(windowId) : null;
    }

    static @Nullable Rectangle resolveWithOverride(long windowId, @Nullable String envOverride) {
        return MacOsNativeFrameSource.isValidCgWindowId(windowId) ? parseBounds(envOverride) : null;
    }

    /**
     * Parses {@code x, y, width, height} bounds text into a rectangle.
     *
     * @param output raw output
     * @return parsed rectangle, or {@code null} when malformed or overflowing
     */
    public static @Nullable Rectangle parseBounds(@Nullable String output) {
        if (output == null || output.isBlank()) {
            return null;
        }
        Matcher matcher = BOUNDS_PATTERN.matcher(output);
        if (!matcher.find()) {
            return null;
        }
        try {
            int x = Integer.parseInt(matcher.group(1));
            int y = Integer.parseInt(matcher.group(2));
            int w = Integer.parseInt(matcher.group(3));
            int h = Integer.parseInt(matcher.group(4));
            return (w > 0 && h > 0) ? new Rectangle(x, y, w, h) : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static @Nullable Rectangle rectFromCoords(double x, double y, double w, double h) {
        if (!isFinite(x, y) || !isFinitePositive(w, h)) {
            return null;
        }
        long lx = Math.round(x);
        long ly = Math.round(y);
        long lw = Math.round(w);
        long lh = Math.round(h);
        if (!isValidIntBounds(lx, ly, lw, lh)) {
            return null;
        }
        return new Rectangle((int) lx, (int) ly, (int) lw, (int) lh);
    }

    private static boolean isFinite(double x, double y) {
        return Double.isFinite(x) && Double.isFinite(y);
    }

    private static boolean isFinitePositive(double w, double h) {
        return Double.isFinite(w) && Double.isFinite(h) && w > 0.0 && h > 0.0;
    }

    private static boolean isValidIntBounds(long lx, long ly, long lw, long lh) {
        return inIntRange(lx) && inIntRange(ly) && lw > 0L && inIntRange(lw) && lh > 0L && inIntRange(lh);
    }

    private static boolean inIntRange(long value) {
        return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
    }

    static long[] listOnScreenWindowIds() {
        long[] result = withDefaultWindowList(new long[0], MacOsWindowBoundsLookup::collectWindowIds);
        return result != null ? result : new long[0];
    }

    static long[] listOnScreenWindowIds(boolean macOs, Function<Arena, CfApi> apiLoader) {
        long[] result = withWindowList(macOs, apiLoader, new long[0], MacOsWindowBoundsLookup::collectWindowIds);
        return result != null ? result : new long[0];
    }

    private static long[] collectWindowIds(
            CfApi api, MemorySegment arr, long count, MemorySegment[] keys, MemorySegment buf) throws Throwable {
        int safeCount = (int) Math.min(count, MAX_WINDOW_LIST_COUNT);
        long[] ids = new long[safeCount];
        int n = 0;
        for (long i = 0; i < safeCount; i++) {
            long id = readLong(api, (MemorySegment) api.arrayAt().invokeExact(arr, i), keys[0], buf);
            if (MacOsNativeFrameSource.isValidCgWindowId(id)) {
                ids[n++] = id;
            }
        }
        return Arrays.copyOf(ids, n);
    }

    /**
     * Finds the largest on-screen macOS window owned by {@code ownerPid} meeting minimum dimensions.
     *
     * @param ownerPid owning process ID ({@code kCGWindowOwnerPID})
     * @param minWidth minimum window width in points
     * @param minHeight minimum window height in points
     * @return matching {@code CGWindowID}, or {@code 0L} when unavailable or unmatched
     */
    public static long findWindowIdByOwnerPid(long ownerPid, int minWidth, int minHeight) {
        if (ownerPid <= 0L) {
            return 0L;
        }
        Long result = withDefaultWindowList(0L,
                (api, arr, count, keys, buf) -> findBestWindowByPid(api, arr, count, keys, buf, ownerPid, minWidth, minHeight));
        return result != null ? result : 0L;
    }

    static long findWindowIdByOwnerPid(
            boolean macOs, Function<Arena, CfApi> apiLoader, long ownerPid, int minWidth, int minHeight) {
        if (ownerPid <= 0L) {
            return 0L;
        }
        Long result = withWindowList(macOs, apiLoader, 0L,
                (api, arr, count, keys, buf) -> findBestWindowByPid(api, arr, count, keys, buf, ownerPid, minWidth, minHeight));
        return result != null ? result : 0L;
    }

    private static long findBestWindowByPid(
            CfApi api, MemorySegment arr, long count, MemorySegment[] keys, MemorySegment buf,
            long ownerPid, int minWidth, int minHeight) throws Throwable {
        long bestId = 0L;
        long bestArea = -1L;
        long limit = Math.min(count, MAX_WINDOW_LIST_COUNT);
        for (long i = 0; i < limit; i++) {
            MemorySegment dict = (MemorySegment) api.arrayAt().invokeExact(arr, i);
            if (readLong(api, dict, keys[1], buf) != ownerPid) {
                continue;
            }
            long id = readLong(api, dict, keys[0], buf);
            Rectangle r = readBounds(api, dict, keys, buf);
            if (MacOsNativeFrameSource.isValidCgWindowId(id) && r != null
                    && r.width >= minWidth && r.height >= minHeight) {
                long area = (long) r.width * r.height;
                if (area > bestArea) {
                    bestArea = area;
                    bestId = id;
                }
            }
        }
        return bestId;
    }

    private static @Nullable Rectangle queryWindowBounds(long windowId) {
        return withDefaultWindowList(null,
                (api, arr, count, keys, buf) -> findBoundsByWindowId(api, arr, count, keys, buf, windowId));
    }

    static @Nullable Rectangle queryWindowBounds(boolean macOs, Function<Arena, CfApi> apiLoader, long windowId) {
        return withWindowList(macOs, apiLoader, null,
                (api, arr, count, keys, buf) -> findBoundsByWindowId(api, arr, count, keys, buf, windowId));
    }

    private static @Nullable Rectangle findBoundsByWindowId(
            CfApi api, MemorySegment arr, long count, MemorySegment[] keys, MemorySegment buf, long windowId)
            throws Throwable {
        long limit = Math.min(count, MAX_WINDOW_LIST_COUNT);
        for (long i = 0; i < limit; i++) {
            MemorySegment dict = (MemorySegment) api.arrayAt().invokeExact(arr, i);
            if (readLong(api, dict, keys[0], buf) == windowId) {
                return readBounds(api, dict, keys, buf);
            }
        }
        return null;
    }

    @FunctionalInterface
    interface WindowListOp<T> {
        @Nullable T apply(CfApi api, MemorySegment arr, long count, MemorySegment[] keys, MemorySegment buf)
                throws Throwable;
    }

    private static <T> @Nullable T withDefaultWindowList(@Nullable T fallback, WindowListOp<T> op) {
        if (!MacOsNativeFrameSource.isMacOs()) {
            return fallback;
        }
        return withCachedWindowList(true, getOrInitDefaultCache(), fallback, op);
    }

    private static @Nullable WindowListCache getOrInitDefaultCache() {
        WindowListCache current = cachedDefault;
        if (current != null) {
            return current;
        }
        synchronized (DEFAULT_CACHE_LOCK) {
            if (cachedDefault != null) {
                return cachedDefault;
            }
            try {
                // Uses Arena.global() for process-wide cached FFM downcalls (zero MustBeClosedChecker warning).
                WindowListCache initialized = WindowListCache.open(Arena.global(), MacOsWindowBoundsLookup::loadApi);
                cachedDefault = initialized;
                return initialized;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    static <T> @Nullable T withCachedWindowList(
            boolean macOs, @Nullable WindowListCache cache, @Nullable T fallback, WindowListOp<T> op) {
        if (!macOs || cache == null) {
            return fallback;
        }
        return cache.query(fallback, op);
    }

    static <T> @Nullable T withWindowList(
            boolean macOs, Function<Arena, CfApi> apiLoader, @Nullable T fallback, WindowListOp<T> op) {
        if (!macOs) {
            return fallback;
        }
        try (Arena arena = Arena.ofConfined();
             WindowListCache cache = WindowListCache.open(arena, apiLoader)) {
            return cache.query(fallback, op);
        } catch (Throwable ex) {
            return fallback;
        }
    }

    private static CfApi loadApi(Arena arena) {
        Linker linker = Linker.nativeLinker();
        SymbolLookup cg = SymbolLookup.libraryLookup(CORE_GRAPHICS, arena);
        SymbolLookup cf = SymbolLookup.libraryLookup(CORE_FOUNDATION, arena);
        return new CfApi(
                downcall(linker, cg, "CGWindowListCopyWindowInfo",
                        FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)),
                downcall(linker, cf, "CFArrayGetCount",
                        FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS)),
                downcall(linker, cf, "CFArrayGetValueAtIndex",
                        FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG)),
                downcall(linker, cf, "CFStringCreateWithCString", FunctionDescriptor.of(ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)),
                downcall(linker, cf, "CFDictionaryGetValue",
                        FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                downcall(linker, cf, "CFNumberGetValue", FunctionDescriptor.of(ValueLayout.JAVA_BYTE,
                        ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.ADDRESS)),
                downcall(linker, cf, "CFRelease", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)));
    }

    private static MethodHandle downcall(Linker linker, SymbolLookup lib, String name, FunctionDescriptor desc) {
        return linker.downcallHandle(lib.find(name).orElseThrow(), desc);
    }

    private static long readLong(CfApi api, MemorySegment dict, MemorySegment key, MemorySegment buf) throws Throwable {
        MemorySegment num = dict.equals(MemorySegment.NULL)
                ? MemorySegment.NULL : (MemorySegment) api.dictGet().invokeExact(dict, key);
        if (num.equals(MemorySegment.NULL)) {
            return Long.MIN_VALUE;
        }
        return ((byte) api.numGet().invokeExact(num, K_CF_NUMBER_SINT64, buf)) != 0
                ? buf.get(ValueLayout.JAVA_LONG, 0L) : Long.MIN_VALUE;
    }

    private static double readDouble(CfApi api, MemorySegment dict, MemorySegment key, MemorySegment buf)
            throws Throwable {
        MemorySegment num = (MemorySegment) api.dictGet().invokeExact(dict, key);
        if (num.equals(MemorySegment.NULL)) {
            return Double.NaN;
        }
        return ((byte) api.numGet().invokeExact(num, K_CF_NUMBER_FLOAT64, buf)) != 0
                ? buf.get(ValueLayout.JAVA_DOUBLE, 0L) : Double.NaN;
    }

    private static @Nullable Rectangle readBounds(
            CfApi api, MemorySegment dict, MemorySegment[] keys, MemorySegment buf) throws Throwable {
        MemorySegment b = dict.equals(MemorySegment.NULL)
                ? MemorySegment.NULL : (MemorySegment) api.dictGet().invokeExact(dict, keys[2]);
        if (b.equals(MemorySegment.NULL)) {
            return null;
        }
        return rectFromCoords(
                readDouble(api, b, keys[3], buf),
                readDouble(api, b, keys[4], buf),
                readDouble(api, b, keys[5], buf),
                readDouble(api, b, keys[6], buf));
    }

    private static void releaseQuietly(MethodHandle cfRelease, MemorySegment ref) {
        if (!ref.equals(MemorySegment.NULL)) {
            try {
                cfRelease.invokeExact(ref);
            } catch (Throwable ignored) {
                // Best-effort CoreFoundation release.
            }
        }
    }
}
