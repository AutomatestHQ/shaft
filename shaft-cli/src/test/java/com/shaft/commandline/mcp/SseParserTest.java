package com.shaft.commandline.mcp;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SseParserTest {

    @Test
    void extractsSingleDataFrame() {
        String body = "id:abc123\nevent:message\ndata:{\"jsonrpc\":\"2.0\",\"id\":2}\n\n";
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":2}", SseParser.extractData(body));
    }

    @Test
    void stripsSingleLeadingSpaceAfterColon() {
        assertEquals("{\"a\":1}", SseParser.extractData("data: {\"a\":1}\n"));
    }

    @Test
    void joinsMultipleDataLinesWithNewline() {
        assertEquals("line1\nline2", SseParser.extractData("data:line1\ndata:line2\n"));
    }

    @Test
    void handlesCarriageReturns() {
        assertEquals("{\"a\":1}", SseParser.extractData("event:message\r\ndata:{\"a\":1}\r\n"));
    }

    @Test
    void chaosHubAguiStreamPathUsesRunId() {
        assertEquals("/api/v1/agui/runs/run-42/stream", SseParser.chaosHubAguiStreamPath("run-42"));
        assertEquals("/api/v1/agui/runs//stream", SseParser.chaosHubAguiStreamPath(null));
    }

    @Test
    void parsesMultiEventAguiStreamFrames() {
        String stream = "event: message\ndata: {\"type\":\"RUN_STARTED\"}\n\n"
                + "event: message\r\ndata:{\"type\":\"CUSTOM\",\r\ndata: \"name\":\"chaoshub:shaft_autoheal\"}\r\n\r\n"
                + "data: {\"type\":\"RUN_FINISHED\"}\n";
        assertEquals(
                java.util.List.of(
                        "{\"type\":\"RUN_STARTED\"}",
                        "{\"type\":\"CUSTOM\",\n\"name\":\"chaoshub:shaft_autoheal\"}",
                        "{\"type\":\"RUN_FINISHED\"}"),
                SseParser.parseAguiEvents(stream));
        assertEquals(java.util.List.of(), SseParser.parseAguiEvents("   "));
        assertEquals(java.util.List.of(), SseParser.parseAguiEvents(null));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> SseParser.parseAguiEvents("a".repeat(4 * 1024 * 1024 + 1)));
    }
}
