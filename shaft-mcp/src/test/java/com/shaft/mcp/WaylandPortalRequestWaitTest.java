package com.shaft.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WaylandPortalRequestWaitTest {
    @TempDir
    Path temp;

    @Test
    void lateMonitorResolvesWhenSubscribeCannotStart() {
        McpProcessRunner runner = new McpProcessRunner() {
            private int starts;

            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                return new ProcessResult(0, "()", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                starts++;
                if (starts == 1) {
                    throw new IllegalStateException("subscribe unavailable");
                }
                return finished("The portal replied\n/org/freedesktop/portal/desktop/request/late: "
                        + "org.freedesktop.portal.Request.Response (uint32 0, "
                        + "{'session_handle': <'/org/freedesktop/portal/desktop/session/late'>})\n");
            }
        };
        WaylandPortalRequestWait.Subscription subscription =
                WaylandPortalRequestWait.subscribe(runner, temp, Map.of());
        assertFalse(subscription.alive());
        assertEquals("", subscription.readUntilResponse("/request/late", Duration.ofMillis(20)));
        subscription.close();
        Optional<String> session = WaylandPortalRequestWait.sessionHandle(
                runner, temp, Map.of(),
                "(objectpath '/org/freedesktop/portal/desktop/request/late',)",
                Duration.ofSeconds(1), subscription);
        assertEquals(Optional.of("/org/freedesktop/portal/desktop/session/late"), session);
    }

    @Test
    void missingMonitorAndDeniedResponsesStayEmpty() {
        McpProcessRunner throwing = new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                return new ProcessResult(0, "()", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("monitor down");
            }
        };
        assertTrue(WaylandPortalRequestWait.sessionHandle(
                throwing, temp, Map.of(), "no handle", Duration.ofMillis(20), null).isEmpty());
        assertTrue(WaylandPortalRequestWait.sessionHandle(
                throwing, temp, Map.of(),
                "(objectpath '/org/freedesktop/portal/desktop/request/missing',)",
                Duration.ofMillis(20), WaylandPortalRequestWait.Subscription.unavailable()).isEmpty());
        assertTrue(WaylandPortalRequestWait.callCompleted(
                throwing, temp, Map.of(), "()", Duration.ofMillis(20), null));
        assertFalse(WaylandPortalRequestWait.callCompleted(
                throwing, temp, Map.of(),
                "(objectpath '/org/freedesktop/portal/desktop/request/missing',)",
                Duration.ofMillis(20), null));
        assertFalse(WaylandPortalRequestWait.responseSucceeded(null));
        assertFalse(WaylandPortalRequestWait.responseSucceeded("no signal"));
        assertTrue(WaylandPortalRequestWait.responseSucceeded("Request.Response (0, {})"));
        assertTrue(WaylandPortalRequestWait.responseSucceeded("Request.Response (uint32 0, {})"));
        assertFalse(WaylandPortalRequestWait.sessionHandle(
                throwing, temp, Map.of(),
                "(objectpath '/org/freedesktop/portal/desktop/request/denied',)",
                Duration.ofMillis(20),
                liveSubscription("org.freedesktop.portal.Request.Response (uint32 1, {})")).isPresent());
    }

    @Test
    void liveMonitorWaitsForAResponseAndIgnoresUnrelatedTraffic() {
        WaylandPortalRequestWait.Subscription unrelated = liveSubscription(
                "/org/freedesktop/portal/desktop/request/other: org.freedesktop.portal.Request.Response (uint32 0, {})\n");
        assertTrue(WaylandPortalRequestWait.sessionHandle(
                unusedRunner(), temp, Map.of(),
                "(objectpath '/org/freedesktop/portal/desktop/request/wanted',)",
                Duration.ofMillis(40), unrelated).isEmpty());
        unrelated.close();

        WaylandPortalRequestWait.Subscription chunked = chunkedSubscription(
                "noise without a reply yet\n",
                "/org/freedesktop/portal/desktop/request/wanted: "
                        + "org.freedesktop.portal.Request.Response (uint32 0, "
                        + "{'session_handle': <'/org/freedesktop/portal/desktop/session/wanted'>})\n");
        assertEquals(Optional.of("/org/freedesktop/portal/desktop/session/wanted"),
                WaylandPortalRequestWait.sessionHandle(
                        unusedRunner(), temp, Map.of(),
                        "(objectpath '/org/freedesktop/portal/desktop/request/wanted',)",
                        Duration.ofSeconds(2), chunked));
        chunked.close();

        WaylandPortalRequestWait.Subscription tokened = liveSubscription(
                "/org/freedesktop/portal/desktop/request/tokened: "
                        + "org.freedesktop.portal.Request.Response (uint32 0, "
                        + "{'session_handle': <'/org/freedesktop/portal/desktop/session/tokened'>, "
                        + "'restore_token': <'tok-async'>})\n");
        WaylandPortalRequestWait.ResolvedSession resolved = WaylandPortalRequestWait.resolveSession(
                unusedRunner(), temp, Map.of(),
                "(objectpath '/org/freedesktop/portal/desktop/request/tokened',)",
                Duration.ofSeconds(2), tokened);
        assertEquals(Optional.of("/org/freedesktop/portal/desktop/session/tokened"), resolved.handle());
        assertTrue(resolved.evidence().contains("restore_token"));
        tokened.close();

        WaylandPortalRequestWait.Subscription idle = idleThenDeadSubscription();
        assertEquals("", idle.readUntilResponse("/request/idle", Duration.ofMillis(80)));
        idle.close();

        WaylandPortalRequestWait.Subscription broken = brokenSubscription();
        assertEquals("", broken.readUntilResponse("/request/broken", Duration.ofMillis(30)));
        broken.close();
    }

    private static WaylandPortalRequestWait.Subscription liveSubscription(String body) {
        return WaylandPortalRequestWait.subscribe(runnerThatStarts(finished(body)), Path.of("."), Map.of());
    }

    private static WaylandPortalRequestWait.Subscription chunkedSubscription(String first, String second) {
        return WaylandPortalRequestWait.subscribe(runnerThatStarts(chunked(first, second)), Path.of("."), Map.of());
    }

    private static WaylandPortalRequestWait.Subscription idleThenDeadSubscription() {
        return WaylandPortalRequestWait.subscribe(runnerThatStarts(new Process() {
            private int aliveChecks;

            @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
            @Override public InputStream getInputStream() {
                return new InputStream() {
                    @Override public int read() { return -1; }
                    @Override public int available() { return 0; }
                };
            }
            @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
            @Override public int waitFor() { return 0; }
            @Override public int exitValue() { return 0; }
            @Override public void destroy() { }
            @Override public boolean isAlive() { return aliveChecks++ < 2; }
        }), Path.of("."), Map.of());
    }

    private static WaylandPortalRequestWait.Subscription brokenSubscription() {
        return WaylandPortalRequestWait.subscribe(runnerThatStarts(new Process() {
            @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
            @Override public InputStream getInputStream() {
                return new InputStream() {
                    @Override public int read() throws IOException {
                        throw new IOException("monitor closed");
                    }
                };
            }
            @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
            @Override public int waitFor() { return 0; }
            @Override public int exitValue() { return 0; }
            @Override public void destroy() { }
            @Override public boolean isAlive() { return false; }
        }), Path.of("."), Map.of());
    }

    private static Process chunked(String first, String second) {
        byte[][] chunks = {
                first.getBytes(StandardCharsets.UTF_8),
                second.getBytes(StandardCharsets.UTF_8)
        };
        return new Process() {
            private int index;
            private int offset;

            @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
            @Override public InputStream getInputStream() {
                return new InputStream() {
                    @Override public int available() {
                        if (index >= chunks.length) {
                            return 0;
                        }
                        return chunks[index].length - offset;
                    }

                    @Override public int read() {
                        if (index >= chunks.length) {
                            return -1;
                        }
                        int value = chunks[index][offset++] & 0xFF;
                        if (offset >= chunks[index].length) {
                            index++;
                            offset = 0;
                        }
                        return value;
                    }

                    @Override public int read(byte[] buffer, int off, int len) {
                        if (index >= chunks.length) {
                            return -1;
                        }
                        int copied = Math.min(len, chunks[index].length - offset);
                        System.arraycopy(chunks[index], offset, buffer, off, copied);
                        offset += copied;
                        if (offset >= chunks[index].length) {
                            index++;
                            offset = 0;
                        }
                        return copied;
                    }
                };
            }
            @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
            @Override public int waitFor() { return 0; }
            @Override public int exitValue() { return 0; }
            @Override public void destroy() { }
            @Override public boolean isAlive() { return index < chunks.length; }
        };
    }

    private static Process finished(String stdout) {
        return new Process() {
            private final ByteArrayInputStream input = new ByteArrayInputStream(
                    stdout.getBytes(StandardCharsets.UTF_8));
            @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
            @Override public InputStream getInputStream() { return input; }
            @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
            @Override public int waitFor() { return 0; }
            @Override public int exitValue() { return 0; }
            @Override public void destroy() { }
            @Override public boolean isAlive() { return false; }
        };
    }

    private static McpProcessRunner runnerThatStarts(Process process) {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                return new ProcessResult(0, "()", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                return process;
            }
        };
    }

    private static McpProcessRunner unusedRunner() {
        return new McpProcessRunner() {
            @Override
            public ProcessResult run(List<String> command, Path wd, Map<String, String> env, Duration timeout) {
                return new ProcessResult(0, "()", "", false);
            }

            @Override
            public Process start(List<String> command, Path wd, Map<String, String> env) {
                throw new IllegalStateException("late monitor unused");
            }
        };
    }
}
