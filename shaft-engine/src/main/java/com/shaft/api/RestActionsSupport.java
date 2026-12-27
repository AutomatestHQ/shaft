package com.shaft.api;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import io.restassured.builder.MultiPartSpecBuilder;
import io.restassured.builder.RequestSpecBuilder;
import io.restassured.http.Cookie;
import io.restassured.response.ResponseBody;
import org.json.JSONException;
import org.jspecify.annotations.Nullable;
import org.skyscreamer.jsonassert.JSONAssert;
import org.skyscreamer.jsonassert.JSONCompare;
import org.skyscreamer.jsonassert.JSONCompareMode;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Package-private JSON parsing/comparison, multipart assembly, and cookie helpers extracted from
 * {@code RestActions}.
 */
final class RestActionsSupport {
    private static final ObjectMapper JACKSON_MAPPER = new ObjectMapper();
    private static final Gson GSON = new Gson();
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();

    private RestActionsSupport() {
    }

    static InputStream parseJsonBody(Object body) throws IOException {
        ParsedJson parsed = readParsedJson(body);
        if (parsed.object != null) {
            return utf8Json(PRETTY_GSON.toJson(JsonParser.parseString(parsed.object.toString())));
        }
        if (parsed.array != null) {
            return utf8Json(PRETTY_GSON.toJson(JsonParser.parseString(parsed.array.toString())));
        }
        if (parsed.scalar != null) {
            return utf8Json(parsed.scalar.toString());
        }
        return utf8Json("");
    }

    private static ParsedJson readParsedJson(Object body) throws IOException {
        String typeName = body.getClass().getName().toLowerCase(Locale.ROOT);
        if (typeName.contains("restassured")) {
            String bodyString = ((ResponseBody<?>) body).asString();
            return bodyString.isEmpty() ? ParsedJson.empty() : classifyJson(JACKSON_MAPPER.readTree(bodyString), false);
        }
        if (body instanceof InputStream bodyStream) {
            return classifyJson(JACKSON_MAPPER.readTree(bodyStream), false);
        }
        if (body instanceof ObjectNode obj) {
            return new ParsedJson(obj, null, null);
        }
        if (body instanceof ArrayNode arr) {
            return new ParsedJson(null, arr, null);
        }
        if (typeName.contains("jsonobject")) {
            return classifyJson(JACKSON_MAPPER.readTree(body.toString()), true);
        }
        if (body instanceof Map<?, ?> bodyMap) {
            return new ParsedJson(JACKSON_MAPPER.valueToTree(bodyMap), null, null);
        }
        return classifyJson(JACKSON_MAPPER.readTree(body.toString()), false);
    }

    private static ParsedJson classifyJson(JsonNode root, boolean wrapScalarAsValue) {
        if (root instanceof ObjectNode obj) {
            return new ParsedJson(obj, null, null);
        }
        if (root instanceof ArrayNode arr) {
            return new ParsedJson(null, arr, null);
        }
        if (wrapScalarAsValue) {
            return new ParsedJson(JACKSON_MAPPER.createObjectNode().set("value", root), null, null);
        }
        return new ParsedJson(null, null, root);
    }

    private static InputStream utf8Json(String json) {
        return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
    }

    private record ParsedJson(@Nullable ObjectNode object, @Nullable ArrayNode array, @Nullable JsonNode scalar) {
        static ParsedJson empty() {
            return new ParsedJson(null, null, null);
        }
    }

    static boolean compareJSONEquals(
            @Nullable ObjectNode expectedJsonObject, @Nullable ArrayNode expectedJsonArray,
            @Nullable ObjectNode actualJsonObject, @Nullable ArrayNode actualJsonArray) {
        if (expectedJsonObject != null && actualJsonObject != null) {
            return jsonNodesEqual(expectedJsonObject, actualJsonObject);
        }
        if (expectedJsonArray != null && actualJsonArray != null) {
            return jsonNodesEqual(expectedJsonArray, actualJsonArray);
        }
        return false;
    }

    static boolean compareJSONEqualsIgnoringOrder(
            ObjectNode expectedJsonObject, ArrayNode expectedJsonArray,
            ObjectNode actualJsonObject, ArrayNode actualJsonArray) {
        if (expectedJsonObject != null && actualJsonObject != null) {
            try {
                JSONAssert.assertEquals(expectedJsonObject.toString(), actualJsonObject.toString(),
                        JSONCompareMode.NON_EXTENSIBLE);
                return true;
            } catch (JSONException | AssertionError e) {
                return false;
            }
        }
        if (expectedJsonArray != null && actualJsonArray != null) {
            try {
                JSONAssert.assertEquals(expectedJsonArray.toString(), actualJsonArray.toString(),
                        JSONCompareMode.NON_EXTENSIBLE);
                return true;
            } catch (JSONException | AssertionError e) {
                return false;
            }
        }
        return false;
    }

    @FunctionalInterface
    interface JsonPathArraySupplier {
        ArrayNode get() throws IOException;
    }

    static boolean compareJsonRoots(
            @Nullable JsonNode actualRoot,
            @Nullable JsonNode expectedRoot,
            String comparisonTypeName,
            @Nullable String jsonPathToTargetArray,
            JsonPathArraySupplier jsonPathArraySupplier,
            Supplier<@Nullable List<Object>> actualJsonListSupplier) throws JSONException, IOException {
        String safeJsonPath = jsonPathToTargetArray == null ? "" : jsonPathToTargetArray;
        ObjectNode actualJsonObject = actualRoot instanceof ObjectNode obj ? obj : null;
        ArrayNode actualJsonArray = actualRoot instanceof ArrayNode arr ? arr : null;
        ObjectNode expectedJsonObject = expectedRoot instanceof ObjectNode obj ? obj : null;
        ArrayNode expectedJsonArray = expectedRoot instanceof ArrayNode arr ? arr : null;
        if (!safeJsonPath.isEmpty() && expectedJsonArray != null && !"CONTAINS".equals(comparisonTypeName)) {
            actualJsonObject = null;
            actualJsonArray = jsonPathArraySupplier.get();
        }
        return dispatchJsonComparison(actualRoot, expectedRoot, expectedJsonObject, expectedJsonArray,
                actualJsonObject, actualJsonArray, comparisonTypeName, safeJsonPath, actualJsonListSupplier);
    }

    private static boolean dispatchJsonComparison(
            @Nullable JsonNode actualRoot,
            @Nullable JsonNode expectedRoot,
            @Nullable ObjectNode expectedJsonObject,
            @Nullable ArrayNode expectedJsonArray,
            @Nullable ObjectNode actualJsonObject,
            @Nullable ArrayNode actualJsonArray,
            String comparisonTypeName,
            String jsonPathToTargetArray,
            Supplier<@Nullable List<Object>> actualJsonListSupplier) throws JSONException, IOException {
        boolean scalarRoots = expectedJsonObject == null && expectedJsonArray == null
                && actualJsonObject == null && actualJsonArray == null;
        return switch (comparisonTypeName) {
            case "EQUALS", "EQUALS_IGNORING_ORDER" -> scalarRoots
                    ? jsonNodesEqual(expectedRoot, actualRoot)
                    : ("EQUALS".equals(comparisonTypeName)
                            ? compareJSONEquals(expectedJsonObject, expectedJsonArray, actualJsonObject, actualJsonArray)
                            : compareJSONEqualsIgnoringOrder(expectedJsonObject, expectedJsonArray, actualJsonObject, actualJsonArray));
            case "CONTAINS" -> scalarRoots
                    ? jsonNodesEqual(expectedRoot, actualRoot)
                    : compareJSONContains(expectedJsonObject, expectedJsonArray, actualJsonObject,
                            actualJsonArray, jsonPathToTargetArray, actualJsonListSupplier);
            default -> false;
        };
    }

    static boolean compareJSONContains(
            @Nullable ObjectNode expectedJsonObject,
            @Nullable ArrayNode expectedJsonArray,
            @Nullable ObjectNode actualJsonObject,
            @Nullable ArrayNode actualJsonArray,
            @Nullable String jsonPathToTargetArray,
            Supplier<@Nullable List<Object>> actualJsonListSupplier) throws JSONException, IOException {
        String safeJsonPath = jsonPathToTargetArray == null ? "" : jsonPathToTargetArray;
        if (hasIncompatibleTypes(expectedJsonObject, expectedJsonArray, actualJsonObject, actualJsonArray, safeJsonPath)) {
            return false;
        }
        if (expectedJsonArray != null) {
            ArrayNode actualArray = safeJsonPath.isEmpty()
                    ? actualJsonArray : actualJsonArrayFromList(actualJsonListSupplier.get());
            return actualArray != null && containsAllArrayElements(expectedJsonArray, actualArray);
        }
        if (expectedJsonObject != null && actualJsonObject != null) {
            return JSONCompare.compareJSON(
                    expectedJsonObject.toString(), actualJsonObject.toString(), JSONCompareMode.LENIENT).passed();
        }
        return false;
    }

    private static boolean hasIncompatibleTypes(@Nullable ObjectNode expectedJsonObject, @Nullable ArrayNode expectedJsonArray,
                                                @Nullable ObjectNode actualJsonObject, @Nullable ArrayNode actualJsonArray,
                                                String jsonPathToTargetArray) {
        return (expectedJsonArray != null && actualJsonArray == null && jsonPathToTargetArray.isEmpty())
                || (expectedJsonObject != null && actualJsonObject == null);
    }

    private static boolean containsAllArrayElements(ArrayNode expectedJsonArray, ArrayNode actualFromPath) {
        if (expectedJsonArray.size() > actualFromPath.size()) {
            return false;
        }
        boolean[] matched = new boolean[actualFromPath.size()];
        for (JsonNode expectedElement : expectedJsonArray) {
            int idx = findUnmatchedElementIndex(actualFromPath, expectedElement, matched);
            if (idx < 0) {
                return false;
            }
            matched[idx] = true;
        }
        return true;
    }

    private static int findUnmatchedElementIndex(ArrayNode actualFromPath, JsonNode expectedElement, boolean[] matched) {
        for (int i = 0; i < actualFromPath.size(); i++) {
            if (!matched[i] && jsonNodesEqual(expectedElement, actualFromPath.get(i))) {
                return i;
            }
        }
        return -1;
    }

    static boolean jsonNodesEqual(@Nullable JsonNode expected, @Nullable JsonNode actual) {
        if (expected == null || actual == null) {
            return expected == null && actual == null;
        }
        if (expected.isNumber() && actual.isNumber()) {
            return numericNodesEqual(expected, actual);
        }
        if (expected instanceof ObjectNode expObj && actual instanceof ObjectNode actObj) {
            return objectNodesEqual(expObj, actObj);
        }
        if (expected instanceof ArrayNode expArr && actual instanceof ArrayNode actArr) {
            return arrayNodesEqual(expArr, actArr);
        }
        return expected.equals(actual);
    }

    private static boolean numericNodesEqual(JsonNode expected, JsonNode actual) {
        boolean expNonFinite = isNonFiniteFloat(expected);
        boolean actNonFinite = isNonFiniteFloat(actual);
        if (expNonFinite || actNonFinite) {
            return expNonFinite && actNonFinite
                    && Double.compare(expected.doubleValue(), actual.doubleValue()) == 0;
        }
        return expected.decimalValue().compareTo(actual.decimalValue()) == 0;
    }

    private static boolean isNonFiniteFloat(JsonNode node) {
        return (node.isDouble() || node.isFloat()) && !Double.isFinite(node.doubleValue());
    }

    private static boolean objectNodesEqual(ObjectNode expected, ObjectNode actual) {
        if (expected.size() != actual.size()) {
            return false;
        }
        for (var entry : expected.properties()) {
            if (!actual.has(entry.getKey()) || !jsonNodesEqual(entry.getValue(), actual.get(entry.getKey()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean arrayNodesEqual(ArrayNode expected, ArrayNode actual) {
        if (expected.size() != actual.size()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            if (!jsonNodesEqual(expected.get(i), actual.get(i))) {
                return false;
            }
        }
        return true;
    }

    static @Nullable ArrayNode actualJsonArrayFromList(@Nullable List<Object> items) throws IOException {
        if (items == null) {
            return null;
        }
        return (ArrayNode) JACKSON_MAPPER.readTree(GSON.toJsonTree(items).getAsJsonArray().toString());
    }

    static void prepareMultipartBody(RequestSpecBuilder builder, List<List<Object>> parameters) {
        boolean hasAnyPart = false;
        for (List<Object> param : parameters) {
            String name = String.valueOf(param.get(0));
            Object value = param.get(1);
            if (value instanceof File file) {
                MultiPartSpecBuilder mp = new MultiPartSpecBuilder(file)
                        .controlName(name)
                        .fileName(file.getName())
                        .mimeType(probeMimeType(file));
                builder.addMultiPart(mp.build());
                hasAnyPart = true;
            } else {
                MultiPartSpecBuilder mp = new MultiPartSpecBuilder(String.valueOf(value))
                        .controlName(name)
                        .mimeType("text/plain")
                        .charset(StandardCharsets.UTF_8);
                builder.addMultiPart(mp.build());
                hasAnyPart = true;
            }
        }
        if (hasAnyPart) {
            builder.setContentType("multipart/form-data");
        }
    }

    private static String probeMimeType(File file) {
        String mimeType = URLConnection.guessContentTypeFromName(file.getName());
        if (mimeType == null) {
            try {
                mimeType = Files.probeContentType(file.toPath());
            } catch (IOException ignored) {
                // Fall through to application/octet-stream.
            }
        }
        return mimeType == null ? "application/octet-stream" : mimeType;
    }

    static Cookie withOriginHost(Cookie cookie, String originHost) {
        if (cookie.hasDomain() || originHost == null || originHost.isBlank()) {
            return cookie;
        }
        Cookie.Builder builder = new Cookie.Builder(cookie.getName(), cookie.hasValue() ? cookie.getValue() : "");
        builder.setDomain(originHost);
        if (cookie.hasPath()) builder.setPath(cookie.getPath());
        if (cookie.hasExpiryDate()) builder.setExpiryDate(cookie.getExpiryDate());
        builder.setSecured(cookie.isSecured());
        builder.setHttpOnly(cookie.isHttpOnly());
        if (cookie.hasSameSite()) builder.setSameSite(cookie.getSameSite());
        return builder.build();
    }

    static Cookie toRestAssuredCookie(org.openqa.selenium.Cookie cookie) {
        Cookie.Builder builder = new Cookie.Builder(cookie.getName(), cookie.getValue());
        if (cookie.getDomain() != null) builder.setDomain(cookie.getDomain());
        if (cookie.getPath() != null) builder.setPath(cookie.getPath());
        if (cookie.getExpiry() != null) builder.setExpiryDate(cookie.getExpiry());
        builder.setSecured(cookie.isSecure());
        builder.setHttpOnly(cookie.isHttpOnly());
        if (cookie.getSameSite() != null) builder.setSameSite(cookie.getSameSite());
        return builder.build();
    }

    static Cookie toRestAssuredCookie(StorageStateCookieEntry cookie) {
        Cookie.Builder builder = new Cookie.Builder(cookie.name, cookie.value == null ? "" : cookie.value);
        if (cookie.domain != null && !cookie.domain.isBlank()) builder.setDomain(cookie.domain);
        if (cookie.path != null && !cookie.path.isBlank()) builder.setPath(cookie.path);
        if (cookie.expiry != null) builder.setExpiryDate(new Date(cookie.expiry));
        builder.setSecured(cookie.secure);
        builder.setHttpOnly(cookie.httpOnly);
        if (cookie.sameSite != null && !cookie.sameSite.isBlank()) builder.setSameSite(cookie.sameSite);
        return builder.build();
    }

    static boolean matchesBrowserCookieFilter(
            org.openqa.selenium.Cookie cookie, String domainFilter, String pathFilter) {
        return matchesFilter(cookie.getDomain(), domainFilter, true)
                && matchesFilter(cookie.getPath(), pathFilter, false);
    }

    private static boolean matchesFilter(String actual, String filter, boolean domain) {
        if (filter == null || filter.isBlank()) return true;
        if (actual == null || actual.isBlank()) return false;
        String normalizedActual = domain ? normalizeDomain(actual) : actual;
        String normalizedFilter = domain ? normalizeDomain(filter) : filter;
        return normalizedActual.equals(normalizedFilter);
    }

    private static String normalizeDomain(String domain) {
        String normalized = domain.toLowerCase(Locale.ROOT);
        while (normalized.startsWith(".")) {
            normalized = normalized.substring(1);
        }
        return normalized;
    }

    @SuppressWarnings("java:S1104")
    static class StorageStateCookies {
        public String schemaVersion;
        public String origin;
        public List<StorageStateCookieEntry> cookies = List.of();
        public List<Object> origins = List.of();
    }

    @SuppressWarnings("java:S1104")
    static class StorageStateCookieEntry {
        public String name;
        public String value;
        public String domain;
        public String path;
        public Long expiry;
        public boolean secure;
        public boolean httpOnly;
        public String sameSite;
    }
}
