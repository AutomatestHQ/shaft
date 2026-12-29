package com.shaft.tools.io.internal;

import com.shaft.api.ShaftRestAssuredFilter;
import io.restassured.filter.FilterContext;
import io.restassured.http.Cookie;
import io.restassured.http.Cookies;
import io.restassured.http.Header;
import io.restassured.http.Headers;
import io.restassured.response.Response;
import io.restassured.response.ResponseBody;
import io.restassured.specification.FilterableRequestSpecification;
import io.restassured.specification.FilterableResponseSpecification;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class SecretRedactionParityUnitTest {

    @Test
    public void failureTraceRedactorMasksAllSecretVariantsAcrossFormats() {
        List<String> samples = List.of(
                "https://example.test/items?api_key=S_API_1&api-key=S_API_2&apikey=S_API_3&x-api-key=S_XAPI_4",
                "https://example.test/auth?token=S_TOK_1&access_token=S_ATOK_2&refresh_token=S_RTOK_3&id_token=S_ITOK_4",
                "password=S_PWD_1 passwd=S_PWD_2 pwd=S_PWD_3 secret=S_SEC_4 client_secret=S_CSEC_5 access_key=S_AKEY_6 access-key=S_AKEY_7",
                "Authorization: Bearer S_BEARER_1\nProxy-Authorization: Basic S_BASIC_2\n"
                        + "Authorization: Negotiate S_NEG_1\nAuthorization: NTLM S_NTLM_1\n"
                        + "Cookie: session=S_COOKIE_1\nSet-Cookie: sid=S_COOKIE_2",
                "{\"api_key\":\"S_J1\",\"x-api-key\":\"S_J2\",\"access_token\":\"S_J3\",\"refresh_token\":\"S_J4\","
                        + "\"id_token\":\"S_J5\",\"client_secret\":\"S_J6\",\"access_key\":\"S_J7\","
                        + "\"Authorization\":\"Bearer S_J8\",\"Cookie\":\"session=S_J9\",\"pwd\":\"S_J10\","
                        + "\"token\":12345678}",
                "password: \"S_Q_DOUBLE space\" 'secret': 'S_Q_SINGLE'",
                "<input name=\"client_secret\" value=\"S_XML_1\" password=\"S_XML_2\" api-key=\"S_XML_3\"/>",
                "<input value=\"S_HTML_REV\" name=\"password\">",
                "<input name=\"password\" type=\"hidden\" class=\"secret-field\" value=\"S_HTML_INT\">",
                "X-Custom-Note: Bearer S_CUSTOM_BEARER and Basic S_CUSTOM_BASIC"
        );
        List<String> sentinels = List.of(
                "S_API_1", "S_API_2", "S_API_3", "S_XAPI_4",
                "S_TOK_1", "S_ATOK_2", "S_RTOK_3", "S_ITOK_4",
                "S_PWD_1", "S_PWD_2", "S_PWD_3", "S_SEC_4", "S_CSEC_5", "S_AKEY_6", "S_AKEY_7",
                "S_BEARER_1", "S_BASIC_2", "S_NEG_1", "S_NTLM_1", "S_COOKIE_1", "S_COOKIE_2",
                "S_J1", "S_J2", "S_J3", "S_J4", "S_J5", "S_J6", "S_J7", "S_J8", "S_J9", "S_J10",
                "12345678", "S_Q_DOUBLE", "S_Q_SINGLE",
                "S_XML_1", "S_XML_2", "S_XML_3", "S_HTML_REV", "S_HTML_INT",
                "S_CUSTOM_BEARER", "S_CUSTOM_BASIC"
        );

        String combined = String.join("\n", samples.stream().map(FailureTraceRedactor::redact).toList());
        Assert.assertTrue(combined.contains("********"), combined);
        for (String sentinel : sentinels) {
            Assert.assertFalse(combined.contains(sentinel), "Leaked " + sentinel + " in: " + combined);
        }
    }

    @Test
    public void sensitiveKeyParityAcrossBrowserAndContractRecorders() {
        List<String> sensitiveKeys = List.of(
                "Authorization", "Proxy-Authorization", "Cookie", "Set-Cookie",
                "api_key", "api-key", "apikey", "X-Api-Key",
                "token", "access_token", "refresh_token", "id_token",
                "password", "passwd", "pwd", "secret", "client_secret",
                "access_key", "access-key", "private_key", "session_id", "credential"
        );
        for (String key : sensitiveKeys) {
            Assert.assertTrue(FailureTraceRedactor.isSensitiveKey(key), "FailureTraceRedactor missed " + key);
            Assert.assertEquals(BrowserObservabilityRecorder.retainedNetworkHeaderValue(key, "RAW_HDR_VALUE"),
                    "********", "BrowserObservabilityRecorder missed " + key);
            Assert.assertTrue(HttpContractRecorder.isSensitiveKey(key), "HttpContractRecorder missed " + key);
        }
        Assert.assertEquals(BrowserObservabilityRecorder.retainedNetworkHeaderValue("Content-Type", "application/json"),
                "application/json");
        Assert.assertEquals(BrowserObservabilityRecorder.retainedNetworkText("X-Info: Bearer RAW_INLINE_TOKEN"),
                "X-Info: Bearer ********");
    }

    @Test
    public void failureDiagnosticsRedactorAchievesJsonAndQueryParity() {
        FailureDiagnosticsReporter.Redactor redactor = new FailureDiagnosticsReporter.Redactor();
        String input = "GET /v1?refresh_token=RAW_RT&client_secret=RAW_CS&x-api-key=RAW_XAK\n"
                + "{\"access_token\":\"RAW_AT\",\"id_token\":\"RAW_IT\",\"Authorization\":\"Basic RAW_BASIC\"}";
        String output = redactor.redact(input);
        for (String sentinel : List.of("RAW_RT", "RAW_CS", "RAW_XAK", "RAW_AT", "RAW_IT", "RAW_BASIC")) {
            Assert.assertFalse(output.contains(sentinel), "Leaked " + sentinel + " in: " + output);
        }
        Assert.assertTrue(redactor.rulesApplied().contains("secret-url-query"), redactor.rulesApplied().toString());
    }

    @Test
    public void shaftRestAssuredFilterRedactsExtendedSecretKeysAndNestedBearerValues() throws Exception {
        ShaftRestAssuredFilter filter = new ShaftRestAssuredFilter();
        FilterableRequestSpecification requestSpec = Mockito.mock(FilterableRequestSpecification.class);
        FilterableResponseSpecification responseSpec = Mockito.mock(FilterableResponseSpecification.class);
        FilterContext filterContext = Mockito.mock(FilterContext.class);
        Response response = Mockito.mock(Response.class);
        ResponseBody<?> responseBody = Mockito.mock(ResponseBody.class);

        Mockito.when(requestSpec.getMethod()).thenReturn("POST");
        Mockito.when(requestSpec.getURI()).thenReturn("https://example.test/api;token=RAW_PATH_TOK");
        Mockito.when(requestSpec.getHeaders()).thenReturn(new Headers(
                new Header("X-Api-Key", "RAW_XAPI_VAL"),
                new Header("X-Custom", "Bearer RAW_INLINE_BEARER")));
        Mockito.when(requestSpec.getCookies()).thenReturn(new Cookies(new Cookie.Builder("sid", "RAW_SID").build()));
        Mockito.when(requestSpec.getFormParams()).thenReturn(new LinkedHashMap<>(Map.of("client_secret", "RAW_FORM_SEC")));
        Mockito.when(requestSpec.getBody()).thenReturn(
                "{\"access_key\":\"RAW_AKEY\",\"refresh_token\":\"RAW_RTOK\",\"note\":\"Basic RAW_NOTE_BASIC\"}");
        Mockito.when(requestSpec.getContentType()).thenReturn("application/json");

        Mockito.when(filterContext.next(requestSpec, responseSpec)).thenReturn(response);
        Mockito.when(response.getStatusLine()).thenReturn("HTTP/1.1 200 OK token=RAW_STATUS_TOK");
        Mockito.when(response.getStatusCode()).thenReturn(200);
        Mockito.when(response.getTime()).thenReturn(5L);
        Mockito.when(response.getHeaders()).thenReturn(new Headers(new Header("Content-Type", "text/xml")));
        Mockito.when(response.getContentType()).thenReturn("text/xml");
        Mockito.when(response.getBody()).thenReturn(responseBody);
        Mockito.when(responseBody.asString()).thenReturn("<root><access_key>RAW_XML_AKEY</access_key></root>");

        try (MockedStatic<AllureAttachments> allure = Mockito.mockStatic(AllureAttachments.class)) {
            filter.filter(requestSpec, responseSpec, filterContext);

            ArgumentCaptor<String> names = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<InputStream> streams = ArgumentCaptor.forClass(InputStream.class);
            allure.verify(() -> AllureAttachments.add(names.capture(),
                    Mockito.anyString(), streams.capture(), Mockito.anyString()), Mockito.times(4));
            for (String attachmentName : names.getAllValues()) {
                for (String s : List.of("RAW_PATH_TOK", "RAW_XAPI_VAL", "RAW_INLINE_BEARER",
                        "RAW_SID", "RAW_FORM_SEC", "RAW_AKEY", "RAW_RTOK", "RAW_NOTE_BASIC",
                        "RAW_XML_AKEY", "RAW_STATUS_TOK")) {
                    Assert.assertFalse(attachmentName.contains(s),
                            "Leaked " + s + " in attachment name: " + attachmentName);
                }
            }
            for (int i = 0; i < names.getAllValues().size(); i++) {
                String name = names.getAllValues().get(i);
                String payload = new String(streams.getAllValues().get(i).readAllBytes(), StandardCharsets.UTF_8);
                for (String s : List.of("RAW_PATH_TOK", "RAW_XAPI_VAL", "RAW_INLINE_BEARER",
                        "RAW_SID", "RAW_FORM_SEC", "RAW_AKEY", "RAW_RTOK", "RAW_NOTE_BASIC",
                        "RAW_XML_AKEY", "RAW_STATUS_TOK")) {
                    Assert.assertFalse(payload.contains(s),
                            "Leaked " + s + " in attachment " + name + ": " + payload);
                }
                if (name.startsWith("API Response Body - ")) {
                    Assert.assertTrue(payload.contains("<access_key>********</access_key>"), payload);
                }
            }
        }
    }

    @Test
    public void reportSecretsMasksCookieSetCookieAndPwdKeys() {
        for (String key : List.of("Cookie", "Set-Cookie", "pwd", "apikey", "accesskey", "privatekey", "sessionid")) {
            Assert.assertTrue(ReportSecrets.isSensitiveKey(key), "ReportSecrets missed " + key);
            Assert.assertEquals(ReportSecrets.publishableValue(key, "RAW_SECRET_VAL"), ReportSecrets.MASK, key);
        }
    }

    @Test
    public void reportManagerHelperRedactsTextInputStreamAttachmentsAndDiscreteThrowables() throws Exception {
        try (MockedStatic<AttachmentReporter> reporter = Mockito.mockStatic(AttachmentReporter.class)) {
            ReportManagerHelper.attach("text/plain", "screenshot-auth-error?api_key=RAW_NAME_KEY",
                    new java.io.ByteArrayInputStream("Authorization: Bearer RAW_STREAM_BEARER\n{\"pwd\":\"RAW_STREAM_PWD\"}"
                            .getBytes(StandardCharsets.UTF_8)));
            ReportManagerHelper.attach("application/json", "pdf-upload-request",
                    new java.io.ByteArrayInputStream("{\"token\":\"RAW_JSON_STREAM_TOK\"}"
                            .getBytes(StandardCharsets.UTF_8)));
            ReportManagerHelper.logDiscrete(new RuntimeException("boom api_key=RAW_DISC_ERR"));

            ArgumentCaptor<String> names = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<java.io.ByteArrayOutputStream> contents =
                    ArgumentCaptor.forClass(java.io.ByteArrayOutputStream.class);
            ArgumentCaptor<String> descriptions = ArgumentCaptor.forClass(String.class);
            reporter.verify(() -> AttachmentReporter.attachBasedOnFileType(
                    Mockito.anyString(), names.capture(), contents.capture(), descriptions.capture()),
                    Mockito.times(2));
            String allNames = String.join("\n", names.getAllValues()) + "\n" + String.join("\n", descriptions.getAllValues());
            Assert.assertFalse(allNames.contains("RAW_NAME_KEY"), allNames);
            Assert.assertTrue(allNames.contains("api_key=********"), allNames);
            String combinedPayloads = contents.getAllValues().stream()
                    .map(out -> out.toString(StandardCharsets.UTF_8))
                    .reduce("", (a, b) -> a + "\n" + b);
            for (String sentinel : List.of("RAW_STREAM_BEARER", "RAW_STREAM_PWD", "RAW_JSON_STREAM_TOK")) {
                Assert.assertFalse(combinedPayloads.contains(sentinel), "Leaked " + sentinel + " in: " + combinedPayloads);
            }
            Assert.assertTrue(combinedPayloads.contains("********"), combinedPayloads);
        }
    }

    @Test
    public void reportManagerHelperRedactsTextAttachmentsAndTestLogs() throws Exception {
        try (MockedStatic<AttachmentReporter> reporter = Mockito.mockStatic(AttachmentReporter.class)) {
            ReportManagerHelper.attach("text/plain", "dump",
                    "Authorization: Bearer RAW_RMH_BEARER\n{\"client_secret\":\"RAW_RMH_SECRET\"}");
            ReportManagerHelper.attachTestLog("testMethod",
                    "GET /x?refresh_token=RAW_RMH_RTOK&access_key=RAW_RMH_AKEY");

            ArgumentCaptor<java.io.ByteArrayOutputStream> contents =
                    ArgumentCaptor.forClass(java.io.ByteArrayOutputStream.class);
            reporter.verify(() -> AttachmentReporter.attachBasedOnFileType(
                    Mockito.anyString(), Mockito.anyString(), contents.capture(), Mockito.anyString()),
                    Mockito.times(2));
            String combined = contents.getAllValues().stream()
                    .map(out -> out.toString(StandardCharsets.UTF_8))
                    .reduce("", (a, b) -> a + "\n" + b);
            for (String sentinel : List.of("RAW_RMH_BEARER", "RAW_RMH_SECRET", "RAW_RMH_RTOK", "RAW_RMH_AKEY")) {
                Assert.assertFalse(combined.contains(sentinel), "Leaked " + sentinel + " in: " + combined);
            }
            Assert.assertTrue(combined.contains("********"), combined);
        }
    }
}
