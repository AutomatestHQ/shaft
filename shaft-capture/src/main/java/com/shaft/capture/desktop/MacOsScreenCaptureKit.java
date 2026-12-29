package com.shaft.capture.desktop;

import org.jspecify.annotations.Nullable;

import java.awt.image.BufferedImage;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Pure JDK 25 FFM bridge to macOS {@code ScreenCaptureKit} ({@code SCShareableContent},
 * {@code SCContentFilter}, {@code SCStreamConfiguration}, {@code SCScreenshotManager}).
 * Keeps Objective-C completion blocks safe across GCD threads by using {@code _NSConcreteGlobalBlock}
 * with static {@link Arena#global()} upcall stubs keyed by monotonically increasing tokens.
 */
final class MacOsScreenCaptureKit implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(MacOsScreenCaptureKit.class.getName());
    private static final String OBJC_RUNTIME = "/usr/lib/libobjc.A.dylib";
    private static final String FOUNDATION = "/System/Library/Frameworks/Foundation.framework/Foundation";
    private static final String SCREEN_CAPTURE_KIT =
            "/System/Library/Frameworks/ScreenCaptureKit.framework/ScreenCaptureKit";
    private static final String CORE_GRAPHICS =
            "/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics";
    private static final String LIB_SYSTEM = "/usr/lib/libSystem.B.dylib";

    static final int BLOCK_IS_GLOBAL = 1 << 28;
    static final long BLOCK_LITERAL_SIZE = 40L;
    static final long BLOCK_DESCRIPTOR_SIZE = 16L;
    static final long BLOCK_TOKEN_OFFSET = 32L;
    static final int K_CV_PIXEL_FORMAT_TYPE_32_BGRA = 0x42475241;
    static final long DEFAULT_TIMEOUT_MS = 2_000L;
    static final int MAX_CONSECUTIVE_TIMEOUTS = 3;

    private static final AtomicLong NEXT_TOKEN = new AtomicLong(1L);
    private static final ConcurrentHashMap<Long, CompletableFuture<MemorySegment>> PENDING_CONTENT =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, CompletableFuture<MemorySegment>> PENDING_IMAGE =
            new ConcurrentHashMap<>();

    private static final Object STATIC_LOCK = new Object();
    static volatile @Nullable SharedCallbackStubs sharedStubs;

    record SharedCallbackStubs(
            MemorySegment globalBlockIsa,
            MemorySegment descriptor,
            MemorySegment contentInvoke,
            MemorySegment imageInvoke,
            MemorySegment selRetain,
            MemorySegment selRelease,
            MethodHandle retainObjc,
            MethodHandle releaseObjc,
            MethodHandle cgImageRetain,
            MethodHandle cgImageRelease) {
    }

    record SckApi(
            MemorySegment globalBlockIsa,
            MemorySegment descriptor,
            MemorySegment contentInvoke,
            MemorySegment imageInvoke,
            MemorySegment clsShareableContent,
            MemorySegment clsContentFilter,
            MemorySegment clsStreamConfig,
            MemorySegment clsScreenshotManager,
            MemorySegment clsMutableArray,
            MemorySegment selAlloc,
            MemorySegment selInit,
            MemorySegment selRelease,
            MemorySegment selGetShareable,
            MemorySegment selDisplays,
            MemorySegment selWindows,
            MemorySegment selDisplayId,
            MemorySegment selWidth,
            MemorySegment selHeight,
            MemorySegment selWindowId,
            MemorySegment selCount,
            MemorySegment selObjectAtIndex,
            MemorySegment selAddObject,
            MemorySegment selInitWithDisplayExcluding,
            MemorySegment selSetWidth,
            MemorySegment selSetHeight,
            MemorySegment selSetPixelFormat,
            MemorySegment selSetShowsCursor,
            MemorySegment selCaptureImage,
            MethodHandle poolPush,
            MethodHandle poolPop,
            MethodHandle cgMainDisplayId,
            MethodHandle msgId0,
            MethodHandle msgId1Long,
            MethodHandle msgId2Obj,
            MethodHandle msgVoid0,
            MethodHandle msgVoid1Obj,
            MethodHandle msgVoid1Long,
            MethodHandle msgVoid1Int,
            MethodHandle msgVoid1Byte,
            MethodHandle msgVoid3Obj,
            MethodHandle msgLong0,
            MethodHandle msgInt0) {
    }

    private record CachedFilter(
            int displayId,
            Set<Long> excludedIds,
            MemorySegment filter,
            MemorySegment config) {
    }

    private final BooleanSupplier osCheck;
    private final Supplier<MacOsNativeFrameSource.@Nullable CgHandles> cgHandleSupplier;
    private @Nullable Arena apiArena;
    private @Nullable SckApi api;
    private @Nullable CachedFilter cachedFilter;
    private final AtomicInteger consecutiveTimeouts = new AtomicInteger(0);
    private volatile boolean disabled;
    private volatile boolean closed;
    private volatile @Nullable MemorySegment reusableBlock;
    private final AtomicBoolean reusableBlockBusy = new AtomicBoolean(false);

    MacOsScreenCaptureKit(
            BooleanSupplier osCheck,
            Supplier<MacOsNativeFrameSource.@Nullable CgHandles> cgHandleSupplier) {
        this(osCheck, cgHandleSupplier, null);
    }

    MacOsScreenCaptureKit(
            BooleanSupplier osCheck,
            Supplier<MacOsNativeFrameSource.@Nullable CgHandles> cgHandleSupplier,
            @Nullable SckApi preloadedApi) {
        this.osCheck = osCheck;
        this.cgHandleSupplier = cgHandleSupplier;
        this.api = preloadedApi;
    }

    @Nullable BufferedImage tryCapture(Set<Long> excludedWindowIds) {
        if (closed || disabled || !osCheck.getAsBoolean()) {
            return null;
        }
        Set<Long> normalizedExcluded = normalizeExcludedIds(excludedWindowIds);
        // Resolve CoreGraphics handles before acquiring this instance's monitor in getOrInitApi().
        MacOsNativeFrameSource.CgHandles cgHandles = cgHandleSupplier.get();
        if (cgHandles == null) {
            return null;
        }
        SckApi resolved = getOrInitApi();
        if (resolved == null) {
            return null;
        }
        MemorySegment pool = MemorySegment.NULL;
        try {
            pool = (MemorySegment) resolved.poolPush().invokeExact();
            int displayId = (int) resolved.cgMainDisplayId().invokeExact();
            CachedFilter active = ensureFilter(resolved, displayId, normalizedExcluded);
            if (active == null) {
                return null;
            }
            MemorySegment cgImg = captureCgImage(resolved, active.filter(), active.config());
            if (invalidateCachedFilterIfNull(cgImg, seg -> releaseObjcQuietly(resolved, seg))) {
                return null;
            }
            return MacOsNativeFrameSource.readAndReleaseCgImage(cgHandles, cgImg);
        } catch (Throwable ex) {
            LOG.fine("ScreenCaptureKit capture failed; falling back to CoreGraphics: " + ex.getMessage());
            invalidateCachedFilter(resolved);
            return null;
        } finally {
            popPoolQuietly(resolved, pool);
        }
    }

    private @Nullable CachedFilter ensureFilter(SckApi s, int displayId, Set<Long> excludedIds) throws Throwable {
        CachedFilter current = cachedFilter;
        if (!shouldRebuildFilter(current != null, current != null ? current.displayId() : 0,
                displayId, current != null ? current.excludedIds() : Set.of(), excludedIds)) {
            return current;
        }
        invalidateCachedFilter(s);
        MemorySegment content = fetchShareableContent(s);
        if (content.equals(MemorySegment.NULL)) {
            return null;
        }
        try {
            return buildCachedFilter(s, content, displayId, excludedIds);
        } finally {
            releaseObjcQuietly(s, content);
        }
    }

    private @Nullable CachedFilter buildCachedFilter(
            SckApi s, MemorySegment content, int displayId, Set<Long> excludedIds) throws Throwable {
        DisplayMatch display = resolvePreferredDisplay(s, content, displayId);
        if (display == null) {
            return null;
        }
        MemorySegment excludedArray = buildExcludedWindowArray(s, content, excludedIds);
        if (excludedArray.equals(MemorySegment.NULL)) {
            return null;
        }
        return allocateAndConfigureFilter(s, displayId, excludedIds, display, excludedArray);
    }

    private record DisplayMatch(MemorySegment segment, long width, long height) {
    }

    private static @Nullable DisplayMatch resolvePreferredDisplay(
            SckApi s, MemorySegment content, int displayId) throws Throwable {
        MemorySegment displays = (MemorySegment) s.msgId0().invokeExact(content, s.selDisplays());
        if (displays.equals(MemorySegment.NULL)) {
            return null;
        }
        long displayCount = (long) s.msgLong0().invokeExact(displays, s.selCount());
        int[] displayIds = new int[(int) Math.min(displayCount, 64L)];
        for (int i = 0; i < displayIds.length; i++) {
            MemorySegment d = (MemorySegment) s.msgId1Long().invokeExact(displays, s.selObjectAtIndex(), (long) i);
            displayIds[i] = d.equals(MemorySegment.NULL) ? 0 : (int) s.msgInt0().invokeExact(d, s.selDisplayId());
        }
        int displayIdx = selectDisplayIndex(displayIds, displayId);
        if (displayIdx < 0) {
            return null;
        }
        MemorySegment display = (MemorySegment) s.msgId1Long().invokeExact(
                displays, s.selObjectAtIndex(), (long) displayIdx);
        long width = (long) s.msgLong0().invokeExact(display, s.selWidth());
        long height = (long) s.msgLong0().invokeExact(display, s.selHeight());
        return isValidDisplaySize(width, height) ? new DisplayMatch(display, width, height) : null;
    }

    private @Nullable CachedFilter allocateAndConfigureFilter(
            SckApi s, int displayId, Set<Long> excludedIds, DisplayMatch display, MemorySegment excludedArray)
            throws Throwable {
        MemorySegment filter = MemorySegment.NULL;
        MemorySegment config = MemorySegment.NULL;
        boolean committed = false;
        try {
            MemorySegment allocFilter = (MemorySegment) s.msgId0().invokeExact(s.clsContentFilter(), s.selAlloc());
            filter = (MemorySegment) s.msgId2Obj().invokeExact(
                    allocFilter, s.selInitWithDisplayExcluding(), display.segment(), excludedArray);
            if (filter.equals(MemorySegment.NULL)) {
                return null;
            }
            MemorySegment allocConfig = (MemorySegment) s.msgId0().invokeExact(s.clsStreamConfig(), s.selAlloc());
            config = (MemorySegment) s.msgId0().invokeExact(allocConfig, s.selInit());
            if (config.equals(MemorySegment.NULL)) {
                return null;
            }
            configureStream(s, config, display.width(), display.height());
            CachedFilter built = new CachedFilter(displayId, excludedIds, filter, config);
            cachedFilter = built;
            committed = true;
            return built;
        } finally {
            if (!committed) {
                releaseObjcQuietly(s, config);
                releaseObjcQuietly(s, filter);
            }
            releaseObjcQuietly(s, excludedArray);
        }
    }

    private static void configureStream(SckApi s, MemorySegment config, long width, long height) throws Throwable {
        s.msgVoid1Long().invokeExact(config, s.selSetWidth(), width);
        s.msgVoid1Long().invokeExact(config, s.selSetHeight(), height);
        s.msgVoid1Int().invokeExact(config, s.selSetPixelFormat(), K_CV_PIXEL_FORMAT_TYPE_32_BGRA);
        s.msgVoid1Byte().invokeExact(config, s.selSetShowsCursor(), (byte) 0);
    }

    private MemorySegment buildExcludedWindowArray(
            SckApi s, MemorySegment content, Set<Long> excludedIds) throws Throwable {
        MemorySegment allocArr = (MemorySegment) s.msgId0().invokeExact(s.clsMutableArray(), s.selAlloc());
        MemorySegment mutable = (MemorySegment) s.msgId0().invokeExact(allocArr, s.selInit());
        if (mutable.equals(MemorySegment.NULL)) {
            return MemorySegment.NULL;
        }
        boolean transferred = false;
        try {
            if (excludedIds.isEmpty()) {
                transferred = true;
                return mutable;
            }
            MemorySegment windows = (MemorySegment) s.msgId0().invokeExact(content, s.selWindows());
            if (windows.equals(MemorySegment.NULL)) {
                return MemorySegment.NULL;
            }
            long rawCount = (long) s.msgLong0().invokeExact(windows, s.selCount());
            int count = (int) Math.min(rawCount, 4096L);
            long[] winIds = new long[count];
            for (int i = 0; i < count; i++) {
                MemorySegment w = (MemorySegment) s.msgId1Long().invokeExact(windows, s.selObjectAtIndex(), (long) i);
                winIds[i] = w.equals(MemorySegment.NULL)
                        ? 0L : normalizeUnsignedWindowId((int) s.msgInt0().invokeExact(w, s.selWindowId()));
            }
            int[] matches = matchExcludedWindowIndices(winIds, excludedIds);
            if (matches == null) {
                return MemorySegment.NULL;
            }
            for (int idx : matches) {
                MemorySegment w = (MemorySegment) s.msgId1Long().invokeExact(windows, s.selObjectAtIndex(), (long) idx);
                s.msgVoid1Obj().invokeExact(mutable, s.selAddObject(), w);
            }
            transferred = true;
            return mutable;
        } finally {
            if (!transferred) {
                releaseObjcQuietly(s, mutable);
            }
        }
    }

    @FunctionalInterface
    interface ThrowingSegmentConsumer {
        void accept(MemorySegment block) throws Throwable;
    }

    private MemorySegment fetchShareableContent(SckApi s) throws Throwable {
        return dispatchAndAwait(
                PENDING_CONTENT,
                s.globalBlockIsa(),
                s.contentInvoke(),
                s.descriptor(),
                block -> {
                    // Block body forces javac to emit a void invokeExact call-site descriptor.
                    s.msgVoid1Obj().invokeExact(s.clsShareableContent(), s.selGetShareable(), block);
                },
                obj -> releaseObjcQuietly(s, obj),
                DEFAULT_TIMEOUT_MS);
    }

    private MemorySegment captureCgImage(SckApi s, MemorySegment filter, MemorySegment config) throws Throwable {
        return dispatchAndAwait(
                PENDING_IMAGE,
                s.globalBlockIsa(),
                s.imageInvoke(),
                s.descriptor(),
                block -> {
                    // Block body forces javac to emit a void invokeExact call-site descriptor.
                    s.msgVoid3Obj().invokeExact(
                            s.clsScreenshotManager(), s.selCaptureImage(), filter, config, block);
                },
                img -> releaseCgImageStaticQuietly(sharedStubs, img),
                DEFAULT_TIMEOUT_MS);
    }

    MemorySegment dispatchAndAwait(
            ConcurrentHashMap<Long, CompletableFuture<MemorySegment>> pending,
            MemorySegment globalBlockIsa,
            MemorySegment invoke,
            MemorySegment descriptor,
            ThrowingSegmentConsumer objcSend,
            Consumer<MemorySegment> releaseFn,
            long timeoutMs) throws Throwable {
        long token = NEXT_TOKEN.getAndIncrement();
        CompletableFuture<MemorySegment> future = new CompletableFuture<>();
        pending.put(token, future);
        BlockSlot slot = acquireBlock(globalBlockIsa, invoke, descriptor, token);
        try {
            objcSend.accept(slot.segment());
        } catch (Throwable ex) {
            pending.remove(token);
            cancelOrReleaseLate(future, releaseFn);
            releaseBlockSlot(slot);
            throw ex;
        }
        return awaitCallback(pending, token, future, slot, releaseFn, timeoutMs);
    }

    MemorySegment awaitCallback(
            ConcurrentHashMap<Long, CompletableFuture<MemorySegment>> pending,
            long token,
            CompletableFuture<MemorySegment> future,
            BlockSlot slot,
            Consumer<MemorySegment> releaseFn,
            long timeoutMs) {
        try {
            MemorySegment result = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            consecutiveTimeouts.set(0);
            releaseBlockSlot(slot);
            return result;
        } catch (TimeoutException ex) {
            pending.remove(token);
            cancelOrReleaseLate(future, releaseFn);
            int count = consecutiveTimeouts.incrementAndGet();
            if (isDisabledAfterTimeouts(count)) {
                disabled = true;
            }
            LOG.fine("ScreenCaptureKit callback timed out (count=" + count + ")");
            retireTimedOutSlot(slot);
            return MemorySegment.NULL;
        } catch (InterruptedException ex) {
            pending.remove(token);
            cancelOrReleaseLate(future, releaseFn);
            retireTimedOutSlot(slot);
            Thread.currentThread().interrupt();
            return MemorySegment.NULL;
        } catch (Throwable ex) {
            pending.remove(token);
            cancelOrReleaseLate(future, releaseFn);
            retireTimedOutSlot(slot);
            return MemorySegment.NULL;
        }
    }

    private static void cancelOrReleaseLate(
            CompletableFuture<MemorySegment> future, Consumer<MemorySegment> releaseFn) {
        if (!future.cancel(false) && !future.isCancelled()) {
            MemorySegment late = future.getNow(MemorySegment.NULL);
            if (!late.equals(MemorySegment.NULL)) {
                releaseFn.accept(late);
            }
        }
    }

    record BlockSlot(MemorySegment segment, boolean reusable) {
    }

    BlockSlot acquireBlock(
            MemorySegment globalBlockIsa, MemorySegment invoke, MemorySegment descriptor, long token) {
        MemorySegment seg;
        boolean reusable = false;
        if (reusableBlockBusy.compareAndSet(false, true)) {
            MemorySegment existing = reusableBlock;
            if (existing == null) {
                existing = Arena.global().allocate(BLOCK_LITERAL_SIZE, 8L);
                reusableBlock = existing;
            }
            seg = existing;
            reusable = true;
        } else {
            seg = Arena.global().allocate(BLOCK_LITERAL_SIZE, 8L);
        }
        writeGlobalBlockHeader(seg, globalBlockIsa, invoke, descriptor, token);
        return new BlockSlot(seg, reusable);
    }

    void releaseBlockSlot(BlockSlot slot) {
        if (slot.reusable()) {
            reusableBlockBusy.set(false);
        }
    }

    void retireTimedOutSlot(BlockSlot slot) {
        if (slot.reusable()) {
            // Abandon timed-out segment (pinned in Arena.global()) so late GCD callbacks cannot
            // see a reused token, while freeing the slot so future calls allocate a fresh block.
            reusableBlock = null;
            reusableBlockBusy.set(false);
        }
    }

    static void writeGlobalBlockHeader(
            MemorySegment block,
            MemorySegment globalBlockIsa,
            MemorySegment invoke,
            MemorySegment descriptor,
            long token) {
        block.set(ValueLayout.ADDRESS, 0L, globalBlockIsa);
        block.set(ValueLayout.JAVA_INT, 8L, BLOCK_IS_GLOBAL);
        block.set(ValueLayout.JAVA_INT, 12L, 0);
        block.set(ValueLayout.ADDRESS, 16L, invoke);
        block.set(ValueLayout.ADDRESS, 24L, descriptor);
        block.set(ValueLayout.JAVA_LONG, BLOCK_TOKEN_OFFSET, token);
    }

    static void writeBlockDescriptor(MemorySegment descriptor) {
        descriptor.set(ValueLayout.JAVA_LONG, 0L, 0L);
        descriptor.set(ValueLayout.JAVA_LONG, 8L, BLOCK_LITERAL_SIZE);
    }

    static Set<Long> normalizeExcludedIds(@Nullable Set<Long> excluded) {
        if (excluded == null || excluded.isEmpty()) {
            return Set.of();
        }
        java.util.LinkedHashSet<Long> valid = new java.util.LinkedHashSet<>();
        for (Long id : excluded) {
            if (MacOsNativeFrameSource.isValidCgWindowId(id)) {
                valid.add(id);
            }
        }
        return valid.isEmpty() ? Set.of() : Set.copyOf(valid);
    }

    static long normalizeUnsignedWindowId(int rawWindowId) {
        return Integer.toUnsignedLong(rawWindowId);
    }

    static boolean shouldRebuildFilter(
            boolean hasCached, int cachedDisplayId, int displayId, Set<Long> cachedExcluded, Set<Long> excluded) {
        return !hasCached || cachedDisplayId != displayId || !cachedExcluded.equals(excluded);
    }

    static int selectDisplayIndex(int[] displayIds, int preferredDisplayId) {
        if (displayIds.length == 0) {
            return -1;
        }
        for (int i = 0; i < displayIds.length; i++) {
            if (displayIds[i] == preferredDisplayId) {
                return i;
            }
        }
        return 0;
    }

    static int @Nullable [] matchExcludedWindowIndices(long[] windowIds, Set<Long> excludedIds) {
        if (excludedIds.isEmpty()) {
            return new int[0];
        }
        int[] indices = new int[windowIds.length];
        int found = 0;
        java.util.HashSet<Long> matched = new java.util.HashSet<>();
        for (int i = 0; i < windowIds.length; i++) {
            long id = windowIds[i];
            if (excludedIds.contains(id)) {
                indices[found++] = i;
                matched.add(id);
            }
        }
        return matched.size() == excludedIds.size() ? java.util.Arrays.copyOf(indices, found) : null;
    }

    static boolean isValidDisplaySize(long width, long height) {
        return width > 0L && height > 0L && width <= 16_384L && height <= 16_384L;
    }

    static boolean isDisabledAfterTimeouts(int timeoutCount) {
        return timeoutCount >= MAX_CONSECUTIVE_TIMEOUTS;
    }

    static void handleCallback(
            ConcurrentHashMap<Long, CompletableFuture<MemorySegment>> pending,
            long token,
            MemorySegment nativeObj,
            MemorySegment error,
            Function<MemorySegment, MemorySegment> retainFn,
            Consumer<MemorySegment> releaseFn) {
        CompletableFuture<MemorySegment> future = pending.remove(token);
        if (future == null || future.isDone()) {
            return;
        }
        if (!error.equals(MemorySegment.NULL) || nativeObj.equals(MemorySegment.NULL)) {
            future.complete(MemorySegment.NULL);
            return;
        }
        MemorySegment retained;
        try {
            retained = retainFn.apply(nativeObj);
        } catch (Throwable ex) {
            future.complete(MemorySegment.NULL);
            return;
        }
        if (retained.equals(MemorySegment.NULL)) {
            future.complete(MemorySegment.NULL);
            return;
        }
        if (!future.complete(retained)) {
            releaseFn.accept(retained);
        }
    }

    // Invoked by FFM upcall stub via MethodHandles.findStatic.
    @SuppressWarnings("UnusedMethod")
    static void onShareableContentCallback(
            MemorySegment blockPtr, MemorySegment content, MemorySegment error) {
        long token = blockPtr.reinterpret(BLOCK_LITERAL_SIZE).get(ValueLayout.JAVA_LONG, BLOCK_TOKEN_OFFSET);
        SharedCallbackStubs stubs = sharedStubs;
        handleCallback(
                PENDING_CONTENT,
                token,
                content,
                error,
                obj -> retainObjcOrNull(stubs, obj),
                obj -> releaseObjcStaticQuietly(stubs, obj));
    }

    // Invoked by FFM upcall stub via MethodHandles.findStatic.
    @SuppressWarnings("UnusedMethod")
    static void onScreenshotCallback(
            MemorySegment blockPtr, MemorySegment cgImage, MemorySegment error) {
        long token = blockPtr.reinterpret(BLOCK_LITERAL_SIZE).get(ValueLayout.JAVA_LONG, BLOCK_TOKEN_OFFSET);
        SharedCallbackStubs stubs = sharedStubs;
        handleCallback(
                PENDING_IMAGE,
                token,
                cgImage,
                error,
                img -> retainCgImageOrNull(stubs, img),
                img -> releaseCgImageStaticQuietly(stubs, img));
    }

    static MemorySegment retainObjcOrNull(@Nullable SharedCallbackStubs stubs, MemorySegment obj) {
        if (stubs == null) {
            return MemorySegment.NULL;
        }
        try {
            return (MemorySegment) stubs.retainObjc().invokeExact(obj, stubs.selRetain());
        } catch (Throwable ex) {
            return MemorySegment.NULL;
        }
    }

    static void releaseObjcStaticQuietly(@Nullable SharedCallbackStubs stubs, MemorySegment obj) {
        if (stubs == null || obj.equals(MemorySegment.NULL)) {
            return;
        }
        try {
            stubs.releaseObjc().invokeExact(obj, stubs.selRelease());
        } catch (Throwable ignored) {
            // Best-effort Objective-C release.
        }
    }

    static MemorySegment retainCgImageOrNull(@Nullable SharedCallbackStubs stubs, MemorySegment img) {
        if (stubs == null) {
            return MemorySegment.NULL;
        }
        try {
            return (MemorySegment) stubs.cgImageRetain().invokeExact(img);
        } catch (Throwable ex) {
            return MemorySegment.NULL;
        }
    }

    static void releaseCgImageStaticQuietly(@Nullable SharedCallbackStubs stubs, MemorySegment img) {
        if (stubs == null || img.equals(MemorySegment.NULL)) {
            return;
        }
        try {
            stubs.cgImageRelease().invokeExact(img);
        } catch (Throwable ignored) {
            // Best-effort CoreGraphics image release.
        }
    }

    private static SharedCallbackStubs getOrInitStubs(Linker linker) throws Throwable {
        SharedCallbackStubs existing = sharedStubs;
        if (existing != null) {
            return existing;
        }
        synchronized (STATIC_LOCK) {
            SharedCallbackStubs current = sharedStubs;
            if (current != null) {
                return current;
            }
            Arena global = Arena.global();
            // Load process-wide stub libraries in Arena.global() so closing instance #1 never breaks instance #2.
            SymbolLookup objc = SymbolLookup.libraryLookup(OBJC_RUNTIME, global);
            SymbolLookup cg = SymbolLookup.libraryLookup(CORE_GRAPHICS, global);
            SymbolLookup sys = SymbolLookup.libraryLookup(LIB_SYSTEM, global);
            MemorySegment isa = sys.find("_NSConcreteGlobalBlock").orElseThrow();
            MemorySegment desc = global.allocate(BLOCK_DESCRIPTOR_SIZE, 8L);
            writeBlockDescriptor(desc);
            FunctionDescriptor cbDesc = FunctionDescriptor.ofVoid(
                    ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS);
            MethodType cbType = MethodType.methodType(
                    void.class, MemorySegment.class, MemorySegment.class, MemorySegment.class);
            MethodHandle contentMh = MethodHandles.lookup().findStatic(
                    MacOsScreenCaptureKit.class, "onShareableContentCallback", cbType);
            MethodHandle imageMh = MethodHandles.lookup().findStatic(
                    MacOsScreenCaptureKit.class, "onScreenshotCallback", cbType);
            MemorySegment contentStub = linker.upcallStub(contentMh, cbDesc, global);
            MemorySegment imageStub = linker.upcallStub(imageMh, cbDesc, global);
            MethodHandle selRegister = linker.downcallHandle(
                    objc.find("sel_registerName").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MemorySegment selRetain;
            MemorySegment selRelease;
            try (Arena scratch = Arena.ofConfined()) {
                selRetain = sel(selRegister, scratch, "retain");
                selRelease = sel(selRegister, scratch, "release");
            }
            MemorySegment msgSend = objc.find("objc_msgSend").orElseThrow();
            MethodHandle retainObjc = linker.downcallHandle(
                    msgSend,
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle releaseObjc = linker.downcallHandle(
                    msgSend,
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle cgRetain = linker.downcallHandle(
                    cg.find("CGImageRetain").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MethodHandle cgRelease = linker.downcallHandle(
                    cg.find("CGImageRelease").orElseThrow(),
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
            SharedCallbackStubs created = new SharedCallbackStubs(
                    isa, desc, contentStub, imageStub,
                    selRetain, selRelease, retainObjc, releaseObjc, cgRetain, cgRelease);
            sharedStubs = created;
            return created;
        }
    }

    // Owned by this AutoCloseable instance and closed in close().
    @SuppressWarnings("MustBeClosedChecker")
    private synchronized @Nullable SckApi getOrInitApi() {
        if (closed || disabled) {
            return null;
        }
        if (api != null) {
            return api;
        }
        try {
            Arena shared = Arena.ofShared();
            apiArena = shared;
            SckApi resolved = resolveApi(shared);
            if (resolved == null) {
                disabled = true;
                closeArenaQuietly();
                return null;
            }
            api = resolved;
            return resolved;
        } catch (Throwable ex) {
            LOG.fine("ScreenCaptureKit initialization failed: " + ex.getMessage());
            disabled = true;
            closeArenaQuietly();
            return null;
        }
    }

    private static @Nullable SckApi resolveApi(Arena arena) throws Throwable {
        Linker linker = Linker.nativeLinker();
        SymbolLookup objc = SymbolLookup.libraryLookup(OBJC_RUNTIME, arena);
        SymbolLookup.libraryLookup(FOUNDATION, arena);
        SymbolLookup.libraryLookup(SCREEN_CAPTURE_KIT, arena);
        SymbolLookup cg = SymbolLookup.libraryLookup(CORE_GRAPHICS, arena);

        MethodHandle getClass = linker.downcallHandle(
                objc.find("objc_getClass").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        MethodHandle selReg = linker.downcallHandle(
                objc.find("sel_registerName").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        MemorySegment msgSend = objc.find("objc_msgSend").orElseThrow();

        try (Arena scratch = Arena.ofConfined()) {
            MemorySegment clsContent = (MemorySegment) getClass.invokeExact(scratch.allocateFrom("SCShareableContent"));
            MemorySegment clsFilter = (MemorySegment) getClass.invokeExact(scratch.allocateFrom("SCContentFilter"));
            MemorySegment clsConfig = (MemorySegment) getClass.invokeExact(scratch.allocateFrom("SCStreamConfiguration"));
            MemorySegment clsShot = (MemorySegment) getClass.invokeExact(scratch.allocateFrom("SCScreenshotManager"));
            MemorySegment clsMutArr = (MemorySegment) getClass.invokeExact(scratch.allocateFrom("NSMutableArray"));
            if (clsContent.equals(MemorySegment.NULL) || clsFilter.equals(MemorySegment.NULL)
                    || clsConfig.equals(MemorySegment.NULL) || clsShot.equals(MemorySegment.NULL)
                    || clsMutArr.equals(MemorySegment.NULL)) {
                return null;
            }
            SharedCallbackStubs stubs = getOrInitStubs(linker);
            return new SckApi(
                    stubs.globalBlockIsa(), stubs.descriptor(), stubs.contentInvoke(), stubs.imageInvoke(),
                    clsContent, clsFilter, clsConfig, clsShot, clsMutArr,
                    sel(selReg, scratch, "alloc"),
                    sel(selReg, scratch, "init"),
                    sel(selReg, scratch, "release"),
                    sel(selReg, scratch, "getShareableContentWithCompletionHandler:"),
                    sel(selReg, scratch, "displays"),
                    sel(selReg, scratch, "windows"),
                    sel(selReg, scratch, "displayID"),
                    sel(selReg, scratch, "width"),
                    sel(selReg, scratch, "height"),
                    sel(selReg, scratch, "windowID"),
                    sel(selReg, scratch, "count"),
                    sel(selReg, scratch, "objectAtIndex:"),
                    sel(selReg, scratch, "addObject:"),
                    sel(selReg, scratch, "initWithDisplay:excludingWindows:"),
                    sel(selReg, scratch, "setWidth:"),
                    sel(selReg, scratch, "setHeight:"),
                    sel(selReg, scratch, "setPixelFormat:"),
                    sel(selReg, scratch, "setShowsCursor:"),
                    sel(selReg, scratch, "captureImageWithFilter:configuration:completionHandler:"),
                    linker.downcallHandle(objc.find("objc_autoreleasePoolPush").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.ADDRESS)),
                    linker.downcallHandle(objc.find("objc_autoreleasePoolPop").orElseThrow(),
                            FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)),
                    linker.downcallHandle(cg.find("CGMainDisplayID").orElseThrow(),
                            FunctionDescriptor.of(ValueLayout.JAVA_INT)),
                    stubs.retainObjc(),
                    linker.downcallHandle(msgSend, FunctionDescriptor.of(
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG)),
                    linker.downcallHandle(msgSend, FunctionDescriptor.of(
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                    stubs.releaseObjc(),
                    linker.downcallHandle(msgSend, FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                    linker.downcallHandle(msgSend, FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG)),
                    linker.downcallHandle(msgSend, FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)),
                    linker.downcallHandle(msgSend, FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_BYTE)),
                    linker.downcallHandle(msgSend, FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                    linker.downcallHandle(msgSend, FunctionDescriptor.of(
                            ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                    linker.downcallHandle(msgSend, FunctionDescriptor.of(
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS)));
        }
    }

    private static MemorySegment sel(MethodHandle selReg, Arena scratch, String name) throws Throwable {
        return (MemorySegment) selReg.invokeExact(scratch.allocateFrom(name));
    }

    boolean isDisabled() {
        return disabled;
    }

    boolean hasCachedFilter() {
        return cachedFilter != null;
    }

    void cacheFilter(int displayId, Set<Long> excludedIds, MemorySegment filter, MemorySegment config) {
        cachedFilter = new CachedFilter(displayId, excludedIds, filter, config);
    }

    boolean invalidateCachedFilterIfNull(MemorySegment cgImg, Consumer<MemorySegment> releaser) {
        if (!cgImg.equals(MemorySegment.NULL)) {
            return false;
        }
        CachedFilter current = cachedFilter;
        cachedFilter = null;
        if (current != null) {
            releaser.accept(current.filter());
            releaser.accept(current.config());
        }
        return true;
    }

    private void invalidateCachedFilter(@Nullable SckApi s) {
        CachedFilter current = cachedFilter;
        cachedFilter = null;
        if (current != null && s != null) {
            releaseObjcQuietly(s, current.filter());
            releaseObjcQuietly(s, current.config());
        }
    }

    private static void releaseObjcQuietly(SckApi s, MemorySegment obj) {
        if (obj.equals(MemorySegment.NULL)) {
            return;
        }
        try {
            s.msgVoid0().invokeExact(obj, s.selRelease());
        } catch (Throwable ignored) {
            // Best-effort Objective-C release.
        }
    }

    private static void popPoolQuietly(SckApi s, MemorySegment pool) {
        if (!pool.equals(MemorySegment.NULL)) {
            try {
                s.poolPop().invokeExact(pool);
            } catch (Throwable ignored) {
                // Best-effort autorelease pool teardown.
            }
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        SckApi currentApi = api;
        api = null;
        invalidateCachedFilter(currentApi);
        closeArenaQuietly();
    }

    private void closeArenaQuietly() {
        Arena arena = apiArena;
        apiArena = null;
        if (arena != null) {
            arena.close();
        }
    }
}
