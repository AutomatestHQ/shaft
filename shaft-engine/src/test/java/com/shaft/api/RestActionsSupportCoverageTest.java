package com.shaft.api;

import io.restassured.builder.RequestSpecBuilder;
import io.restassured.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestActionsSupportCoverageTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path temp;

    @Test
    void parseJsonBodyHandlesInputStreamNodesMapsAndStrings() throws Exception {
        InputStream streamArr = new ByteArrayInputStream("[1,2]".getBytes(StandardCharsets.UTF_8));
        assertTrue(new String(RestActionsSupport.parseJsonBody(streamArr).readAllBytes(), StandardCharsets.UTF_8)
                .contains("1"));

        InputStream streamObj = new ByteArrayInputStream("{\"a\":1}".getBytes(StandardCharsets.UTF_8));
        assertTrue(new String(RestActionsSupport.parseJsonBody(streamObj).readAllBytes(), StandardCharsets.UTF_8)
                .contains("\"a\""));

        ObjectNode obj = MAPPER.createObjectNode().put("k", "v");
        assertTrue(new String(RestActionsSupport.parseJsonBody(obj).readAllBytes(), StandardCharsets.UTF_8)
                .contains("\"k\""));

        ArrayNode arr = MAPPER.createArrayNode().add("x");
        assertTrue(new String(RestActionsSupport.parseJsonBody(arr).readAllBytes(), StandardCharsets.UTF_8)
                .contains("\"x\""));

        assertTrue(new String(RestActionsSupport.parseJsonBody(Map.of("m", 42)).readAllBytes(), StandardCharsets.UTF_8)
                .contains("42"));
        assertTrue(new String(RestActionsSupport.parseJsonBody("[10]").readAllBytes(), StandardCharsets.UTF_8)
                .contains("10"));
    }

    @Test
    void compareJsonRootsCoversScalarsArraysAndContainsBranches() throws Exception {
        var scalarA = MAPPER.readTree("42");
        var scalarB = MAPPER.readTree("42");
        assertTrue(RestActionsSupport.compareJsonRoots(scalarA, scalarB, "EQUALS", "",
                MAPPER::createArrayNode, List::of));
        assertTrue(RestActionsSupport.compareJsonRoots(scalarA, scalarB, "EQUALS_IGNORING_ORDER", "",
                MAPPER::createArrayNode, List::of));
        assertFalse(RestActionsSupport.compareJsonRoots(scalarA, scalarB, "UNKNOWN", "",
                MAPPER::createArrayNode, List::of));

        ArrayNode actualArr = (ArrayNode) MAPPER.readTree("[{\"id\":2},{\"id\":1}]");
        ArrayNode expectedArr = (ArrayNode) MAPPER.readTree("[{\"id\":1},{\"id\":2}]");
        ArrayNode wrongArr = (ArrayNode) MAPPER.readTree("[{\"id\":3}]");
        assertTrue(RestActionsSupport.compareJSONEqualsIgnoringOrder(null, expectedArr, null, actualArr));
        assertFalse(RestActionsSupport.compareJSONEqualsIgnoringOrder(null, wrongArr, null, actualArr));

        ObjectNode badActual = (ObjectNode) MAPPER.readTree("{\"x\":1}");
        ObjectNode badExpected = (ObjectNode) MAPPER.readTree("{\"x\":2}");
        assertFalse(RestActionsSupport.compareJSONEqualsIgnoringOrder(badExpected, null, badActual, null));
        assertFalse(RestActionsSupport.compareJSONEqualsIgnoringOrder(null, null, null, null));

        assertTrue(RestActionsSupport.compareJsonRoots(actualArr, expectedArr, "EQUALS_IGNORING_ORDER", "$.items",
                () -> actualArr, List::of));
        assertTrue(RestActionsSupport.compareJsonRoots(badActual, badActual, "CONTAINS", "",
                MAPPER::createArrayNode, List::of));
        assertFalse(RestActionsSupport.compareJsonRoots(badActual, expectedArr, "CONTAINS", "",
                MAPPER::createArrayNode, List::of));
        assertTrue(RestActionsSupport.compareJSONContains(null, wrongArr, null, null, "$.items",
                () -> List.of(Map.of("id", 3))));
        assertFalse(RestActionsSupport.compareJSONContains(null, wrongArr, null, null, "$.items",
                () -> List.of(Map.of("id", 99))));
        assertFalse(RestActionsSupport.compareJSONContains(null, null, null, null, "", List::of));
    }

    @Test
    void compareJsonContainsFindsElementsInRootArray() throws Exception {
        var actual = MAPPER.readTree("[{\"id\":1},{\"id\":2},{\"id\":3}]");

        for (String expected : List.of("[{\"id\":1},{\"id\":2},{\"id\":3}]", "[{\"id\":1}]", "[{\"id\":3},{\"id\":1}]")) {
            assertTrue(RestActionsSupport.compareJsonRoots(actual, MAPPER.readTree(expected), "CONTAINS", "",
                    MAPPER::createArrayNode, List::of), expected);
        }
        assertFalse(RestActionsSupport.compareJsonRoots(actual, MAPPER.readTree("[{\"id\":1},{\"id\":4}]"), "CONTAINS", "",
                MAPPER::createArrayNode, List::of));
    }

    @Test
    void compareJsonEnforcesNumericEquivalenceMultiplicityNullSafetyAndNoNestedFalsePositives() throws Exception {
        assertTrue(RestActionsSupport.compareJsonRoots(
                MAPPER.readTree("[{\"v\":1.0},100]"),
                MAPPER.readTree("[{\"v\":1},1e2]"),
                "CONTAINS", "", MAPPER::createArrayNode, List::of));
        assertTrue(RestActionsSupport.compareJSONContains(
                null, (ArrayNode) MAPPER.readTree("[1]"), null, null, "$.nums", () -> List.of(1.0d)));
        assertFalse(RestActionsSupport.compareJsonRoots(
                MAPPER.readTree("[{\"id\":1}]"),
                MAPPER.readTree("[{\"id\":1},{\"id\":1}]"),
                "CONTAINS", "", MAPPER::createArrayNode, List::of));
        assertFalse(RestActionsSupport.compareJsonRoots(
                MAPPER.readTree("{\"wrapper\":{\"a\":1}}"),
                MAPPER.readTree("{\"a\":1}"),
                "CONTAINS", "", MAPPER::createArrayNode, List::of));
        assertFalse(RestActionsSupport.compareJSONContains(
                null, (ArrayNode) MAPPER.readTree("[1]"), null, null, "$.missing", () -> null));
        assertTrue(RestActionsSupport.compareJsonRoots(
                MAPPER.readTree("[{\"a\":1,\"b\":2}]"),
                MAPPER.readTree("[{\"b\":2,\"a\":1}]"),
                "EQUALS", null, MAPPER::createArrayNode, List::of));
        assertTrue(RestActionsSupport.compareJsonRoots(
                MAPPER.readTree("42"), MAPPER.readTree("42.0"),
                "CONTAINS", null, MAPPER::createArrayNode, List::of));
        assertEquals("42", new String(RestActionsSupport.parseJsonBody("42").readAllBytes(), StandardCharsets.UTF_8));
        assertEquals("\"ok\"", new String(
                RestActionsSupport.parseJsonBody(new ByteArrayInputStream("\"ok\"".getBytes(StandardCharsets.UTF_8))).readAllBytes(),
                StandardCharsets.UTF_8));

        // Cover RestAssured empty/non-empty body, JSONObject scalar wrapping, and deep equality mismatch branches.
        io.restassured.response.ResponseBody<?> emptyBody = org.mockito.Mockito.mock(io.restassured.response.ResponseBody.class);
        org.mockito.Mockito.when(emptyBody.asString()).thenReturn("");
        assertEquals("", new String(RestActionsSupport.parseJsonBody(emptyBody).readAllBytes(), StandardCharsets.UTF_8));
        org.mockito.Mockito.when(emptyBody.asString()).thenReturn("{\"ok\":true}");
        assertTrue(new String(RestActionsSupport.parseJsonBody(emptyBody).readAllBytes(), StandardCharsets.UTF_8)
                .contains("\"ok\""));
        assertTrue(new String(RestActionsSupport.parseJsonBody(new ScalarJsonObjectStub()).readAllBytes(),
                StandardCharsets.UTF_8).contains("\"value\""));

        assertTrue(RestActionsSupport.jsonNodesEqual(null, null));
        assertFalse(RestActionsSupport.jsonNodesEqual(null, MAPPER.readTree("1")));
        assertFalse(RestActionsSupport.jsonNodesEqual(MAPPER.readTree("1"), null));
        assertFalse(RestActionsSupport.jsonNodesEqual(MAPPER.readTree("{\"a\":1}"), MAPPER.readTree("{\"a\":1,\"b\":2}")));
        assertFalse(RestActionsSupport.jsonNodesEqual(MAPPER.readTree("{\"a\":1}"), MAPPER.readTree("{\"a\":2}")));
        assertFalse(RestActionsSupport.jsonNodesEqual(MAPPER.readTree("{\"a\":1}"), MAPPER.readTree("{\"b\":1}")));
        assertTrue(RestActionsSupport.jsonNodesEqual(MAPPER.readTree("[1,2.0]"), MAPPER.readTree("[1.0,2]")));
        assertTrue(RestActionsSupport.jsonNodesEqual(
                MAPPER.getNodeFactory().numberNode(Double.NaN),
                MAPPER.getNodeFactory().numberNode(Double.NaN)));
        assertTrue(RestActionsSupport.jsonNodesEqual(
                MAPPER.getNodeFactory().numberNode(Double.POSITIVE_INFINITY),
                MAPPER.getNodeFactory().numberNode(Double.POSITIVE_INFINITY)));
        assertFalse(RestActionsSupport.jsonNodesEqual(
                MAPPER.getNodeFactory().numberNode(Double.POSITIVE_INFINITY),
                MAPPER.getNodeFactory().numberNode(Double.NEGATIVE_INFINITY)));
        assertFalse(RestActionsSupport.jsonNodesEqual(
                MAPPER.getNodeFactory().numberNode(Double.POSITIVE_INFINITY),
                MAPPER.getNodeFactory().numberNode(new java.math.BigInteger("1" + "0".repeat(400)))));
        assertFalse(RestActionsSupport.jsonNodesEqual(
                MAPPER.getNodeFactory().numberNode(new java.math.BigDecimal("1e400")),
                MAPPER.getNodeFactory().numberNode(new java.math.BigDecimal("2e400"))));
        assertFalse(RestActionsSupport.jsonNodesEqual(
                MAPPER.getNodeFactory().numberNode(new java.math.BigDecimal("1e400")),
                MAPPER.getNodeFactory().numberNode(Double.POSITIVE_INFINITY)));
        assertTrue(RestActionsSupport.jsonNodesEqual(
                MAPPER.getNodeFactory().numberNode(new java.math.BigDecimal("1e400")),
                MAPPER.getNodeFactory().numberNode(new java.math.BigDecimal("1e400").toBigIntegerExact())));
        assertTrue(RestActionsSupport.jsonNodesEqual(
                MAPPER.getNodeFactory().numberNode(Float.NaN),
                MAPPER.getNodeFactory().numberNode(Double.NaN)));
        assertFalse(RestActionsSupport.jsonNodesEqual(
                MAPPER.getNodeFactory().numberNode(1.0),
                MAPPER.getNodeFactory().numberNode(Float.POSITIVE_INFINITY)));
        assertTrue(RestActionsSupport.jsonNodesEqual(
                MAPPER.getNodeFactory().numberNode(1.5f),
                MAPPER.getNodeFactory().numberNode(1.5d)));
        assertFalse(RestActionsSupport.jsonNodesEqual(MAPPER.readTree("[1,2]"), MAPPER.readTree("[1]")));
        assertFalse(RestActionsSupport.jsonNodesEqual(MAPPER.readTree("[1,2]"), MAPPER.readTree("[1,3]")));
        assertFalse(RestActionsSupport.compareJSONEquals(null, null, null, null));
        assertFalse(RestActionsSupport.compareJsonRoots(
                MAPPER.readTree("{\"a\":1}"), MAPPER.readTree("[1]"), "EQUALS", "",
                MAPPER::createArrayNode, List::of));
        assertFalse(RestActionsSupport.compareJsonRoots(
                MAPPER.readTree("[1]"), MAPPER.readTree("{\"a\":1}"), "CONTAINS", "",
                MAPPER::createArrayNode, List::of));
        assertFalse(RestActionsSupport.compareJsonRoots(
                MAPPER.readTree("{\"a\":1}"), MAPPER.readTree("{\"a\":2}"), "CONTAINS", "",
                MAPPER::createArrayNode, List::of));
        assertEquals(null, RestActionsSupport.actualJsonArrayFromList(null));
    }

    @Test
    void coversRemainingEqualityDispatchAndDuplicateArrayBranches() throws Exception {
        ObjectNode objA = (ObjectNode) MAPPER.readTree("{\"a\":1,\"b\":2}");
        ObjectNode objB = (ObjectNode) MAPPER.readTree("{\"a\":1,\"b\":3}");
        ArrayNode arrA = (ArrayNode) MAPPER.readTree("[1,1]");
        ArrayNode arrB = (ArrayNode) MAPPER.readTree("[1,2]");

        assertTrue(RestActionsSupport.compareJsonRoots(objA, objA, "EQUALS", "", MAPPER::createArrayNode, List::of));
        assertFalse(RestActionsSupport.compareJsonRoots(objA, objB, "EQUALS", "", MAPPER::createArrayNode, List::of));
        assertTrue(RestActionsSupport.compareJSONEquals(objA, null, objA, null));
        assertTrue(RestActionsSupport.compareJSONEquals(null, arrA, null, arrA));
        assertFalse(RestActionsSupport.compareJSONEquals(objA, null, null, arrA));
        assertFalse(RestActionsSupport.compareJsonRoots(
                arrA, arrA, "EQUALS", "$.items", () -> null, List::of));
        assertTrue(RestActionsSupport.compareJsonRoots(arrA, arrA, "CONTAINS", "", MAPPER::createArrayNode, List::of));
        assertFalse(RestActionsSupport.compareJsonRoots(arrA, arrB, "CONTAINS", "", MAPPER::createArrayNode, List::of));
        assertTrue(RestActionsSupport.compareJSONContains(
                null, (ArrayNode) MAPPER.readTree("[1]"), objA, null, "$.items", () -> List.of(1)));

        assertFalse(RestActionsSupport.jsonNodesEqual(MAPPER.readTree("1"), MAPPER.readTree("2.0")));
        assertFalse(RestActionsSupport.jsonNodesEqual(MAPPER.readTree("1"), MAPPER.readTree("\"1\"")));
        assertFalse(RestActionsSupport.jsonNodesEqual(objA, arrA));
        assertFalse(RestActionsSupport.jsonNodesEqual(arrA, MAPPER.readTree("\"x\"")));
        assertTrue(RestActionsSupport.jsonNodesEqual(MAPPER.readTree("\"a\""), MAPPER.readTree("\"a\"")));
        assertFalse(RestActionsSupport.jsonNodesEqual(MAPPER.readTree("\"a\""), MAPPER.readTree("\"b\"")));
        assertFalse(RestActionsSupport.compareJsonRoots(
                MAPPER.readTree("42"), MAPPER.readTree("43"), "EQUALS", "", MAPPER::createArrayNode, List::of));
        assertFalse(RestActionsSupport.compareJsonRoots(
                MAPPER.readTree("42"), MAPPER.readTree("43"), "CONTAINS", "", MAPPER::createArrayNode, List::of));
        assertTrue(RestActionsSupport.compareJsonRoots(
                objA, MAPPER.readTree("[1]"), "CONTAINS", "$.items", MAPPER::createArrayNode, () -> List.of(1)));
        assertTrue(RestActionsSupport.compareJSONContains(null, arrA, null, arrA, null, List::of));
        assertFalse(RestActionsSupport.compareJSONContains(null, null, objA, null, "", List::of));
    }

    @Test
    void prepareMultipartAndCookieConversionsCoverAllBranches() throws Exception {
        Path file = temp.resolve("sample.txt");
        Files.writeString(file, "hello");
        RequestSpecBuilder builder = new RequestSpecBuilder();
        RestActionsSupport.prepareMultipartBody(builder, List.of(
                List.of("upload", file.toFile()),
                List.of("field", "value")));
        assertNotNull(builder.build());

        Cookie bare = new Cookie.Builder("sid", "abc").build();
        Cookie withDomain = RestActionsSupport.withOriginHost(bare, "example.test");
        assertEquals("example.test", withDomain.getDomain());
        assertEquals("example.test", RestActionsSupport.withOriginHost(withDomain, "other.test").getDomain());

        var entry = new RestActionsSupport.StorageStateCookieEntry();
        entry.name = "auth";
        entry.domain = ".example.test";
        entry.path = "/app";
        entry.expiry = 1_800_000_000_000L;
        entry.secure = true;
        entry.httpOnly = true;
        entry.sameSite = "Lax";
        Cookie converted = RestActionsSupport.toRestAssuredCookie(entry);
        assertEquals("auth", converted.getName());
        assertEquals("/app", converted.getPath());

        org.openqa.selenium.Cookie selCookie = new org.openqa.selenium.Cookie.Builder("sel", "v")
                .domain(".Example.Test")
                .path("/root")
                .expiresOn(new Date(1_800_000_000_000L))
                .isSecure(true)
                .isHttpOnly(true)
                .sameSite("Strict")
                .build();
        assertEquals("sel", RestActionsSupport.toRestAssuredCookie(selCookie).getName());
        assertTrue(RestActionsSupport.matchesBrowserCookieFilter(selCookie, "example.test", "/root"));
        assertFalse(RestActionsSupport.matchesBrowserCookieFilter(selCookie, "other.test", "/root"));
    }

    private static final class ScalarJsonObjectStub {
        @Override
        public String toString() {
            return "7";
        }
    }
}
