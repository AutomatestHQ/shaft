package com.shaft.cli;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Reads stdout/stderr from a local process using {@link InputStream#available()}-gated polling
 * so the reader thread never blocks indefinitely in native pipe {@code read()} when a background
 * child process inherits stdout/stderr past shell exit or command timeout (JDK 25
 * {@code ProcessPipeInputStream.close()} cannot unblock a thread already inside native read).
 */
final class LocalProcessStreamReader {
    private static final int READ_BUFFER_SIZE = 4096;

    private LocalProcessStreamReader() {
    }

    static String read(Process process, InputStream stream, StringWriter logs,
                       AtomicBoolean stopReading, Consumer<String> lineConsumer) throws IOException {
        LineDecoder lineDecoder = new LineDecoder(lineConsumer);
        byte[] raw = new byte[READ_BUFFER_SIZE];
        boolean postExitDrained = false;

        try {
            while (true) {
                int status = drainAvailableBytes(stream, raw, lineDecoder);
                if (status < 0) {
                    break;
                }
                if (status > 0) {
                    postExitDrained = false;
                    continue;
                }
                if (shouldStopPolling(process, stopReading, postExitDrained)) {
                    break;
                }
                postExitDrained = !process.isAlive();
                if (!sleepPollInterval(postExitDrained ? 25L : 10L)) {
                    break;
                }
            }
        } finally {
            lineDecoder.finish();
        }
        return snapshotOutput(logs);
    }

    static String snapshotOutput(StringWriter receivedOutput) {
        synchronized (receivedOutput.getBuffer()) {
            return receivedOutput.toString();
        }
    }

    static void destroyProcessTree(Process process) {
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (UnsupportedOperationException ignored) {
            // Fall back to destroying the direct process handle.
        }
        process.destroyForcibly();
    }

    static void closeQuietly(Closeable stream) {
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // Best-effort cleanup so blocked stream readers exit promptly.
            }
        }
    }

    private static int drainAvailableBytes(InputStream stream, byte[] raw, LineDecoder lineDecoder)
            throws IOException {
        int available = stream.available();
        if (available <= 0) {
            return 0;
        }
        int bytesRead = stream.read(raw, 0, Math.min(raw.length, available));
        if (bytesRead > 0) {
            lineDecoder.accept(raw, bytesRead);
        }
        return bytesRead;
    }

    private static boolean shouldStopPolling(Process process, AtomicBoolean stopReading, boolean postExitDrained) {
        return stopReading.get()
                || Thread.currentThread().isInterrupted()
                || (!process.isAlive() && postExitDrained);
    }

    private static boolean sleepPollInterval(long millis) {
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    static final class LineDecoder {
        private final CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        private final ByteBuffer pendingBytes = ByteBuffer.allocate(READ_BUFFER_SIZE + 16);
        private final CharBuffer decodedChars = CharBuffer.allocate(READ_BUFFER_SIZE + 16);
        private final StringBuilder currentLine = new StringBuilder();
        private final Consumer<String> lineConsumer;
        private boolean skipNextLineFeed;

        LineDecoder(Consumer<String> lineConsumer) {
            this.lineConsumer = lineConsumer;
        }

        void accept(byte[] raw, int length) {
            pendingBytes.put(raw, 0, length);
            decodePending(false);
        }

        void finish() {
            decodePending(true);
            flushDecoder();
            if (!currentLine.isEmpty()) {
                flushLine();
            }
        }

        private void decodePending(boolean endOfInput) {
            pendingBytes.flip();
            while (true) {
                decodedChars.clear();
                var result = decoder.decode(pendingBytes, decodedChars, endOfInput);
                decodedChars.flip();
                consumeDecodedChars();
                if (!result.isOverflow()) {
                    break;
                }
            }
            pendingBytes.compact();
        }

        private void flushDecoder() {
            while (true) {
                decodedChars.clear();
                var flushResult = decoder.flush(decodedChars);
                decodedChars.flip();
                consumeDecodedChars();
                if (!flushResult.isOverflow()) {
                    break;
                }
            }
        }

        private void consumeDecodedChars() {
            while (decodedChars.hasRemaining()) {
                consumeChar(decodedChars.get());
            }
        }

        private void consumeChar(char ch) {
            if (skipNextLineFeed) {
                skipNextLineFeed = false;
                if (ch == '\n') {
                    return;
                }
            }
            if (ch == '\r') {
                flushLine();
                skipNextLineFeed = true;
            } else if (ch == '\n') {
                flushLine();
            } else {
                currentLine.append(ch);
            }
        }

        private void flushLine() {
            lineConsumer.accept(currentLine.toString());
            currentLine.setLength(0);
        }
    }
}
