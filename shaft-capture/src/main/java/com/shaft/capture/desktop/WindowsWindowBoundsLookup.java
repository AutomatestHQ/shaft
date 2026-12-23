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

/**
 * Resolves native Windows window bounds using Win32 {@code GetWindowRect} via JDK 25 FFM.
 */
public final class WindowsWindowBoundsLookup implements WindowBoundsLookup {
    @Override
    public @Nullable Rectangle bounds(long windowId) {
        if (!WindowsNativeFrameSource.isWindows() || windowId == 0L) {
            return null;
        }
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup user32 = SymbolLookup.libraryLookup("user32", arena);
            MethodHandle getWindowRect = linker.downcallHandle(
                    user32.find("GetWindowRect").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MemorySegment rect = arena.allocate(16L, 4L);
            int ok = (int) getWindowRect.invokeExact(MemorySegment.ofAddress(windowId), rect);
            if (ok == 0) {
                return null;
            }
            return rectFromSegment(rect);
        } catch (Throwable ex) {
            return null;
        }
    }

    static @Nullable Rectangle rectFromSegment(MemorySegment rect) {
        int left = rect.get(ValueLayout.JAVA_INT, 0L);
        int top = rect.get(ValueLayout.JAVA_INT, 4L);
        int right = rect.get(ValueLayout.JAVA_INT, 8L);
        int bottom = rect.get(ValueLayout.JAVA_INT, 12L);
        long w = (long) right - left;
        long h = (long) bottom - top;
        return (w > 0L && h > 0L && w <= Integer.MAX_VALUE && h <= Integer.MAX_VALUE)
                ? new Rectangle(left, top, (int) w, (int) h)
                : null;
    }
}
