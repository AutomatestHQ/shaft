package com.shaft.driver.internal.DriverFactory;

import org.openqa.selenium.Capabilities;
import org.openqa.selenium.MutableCapabilities;
import org.openqa.selenium.Proxy;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class CapabilityRedactionUnitTest {

    @Test
    public void redactCapabilitiesForLogMasksCloudAccessKeysAndNestedSecretsWithoutMutatingLiveCaps() {
        Map<String, Object> bstackOptions = new LinkedHashMap<>();
        bstackOptions.put("userName", "mohab_user");
        bstackOptions.put("accessKey", "bs-super-secret-key-999");
        bstackOptions.put("deviceName", "iPhone 16 Pro");
        bstackOptions.put("platformVersion", "27.0");
        bstackOptions.put("buildName", "ios-27-smoke");

        Map<String, Object> sauceOptions = new LinkedHashMap<>();
        sauceOptions.put("accessKey", "sauce-secret-456");
        sauceOptions.put("name", "checkout-suite");

        Map<String, Object> ltOptions = new LinkedHashMap<>();
        ltOptions.put("accessKey", "lt-secret-789");
        ltOptions.put("build", "nightly");

        Map<String, Object> envMap = new LinkedHashMap<>();
        envMap.put("API_KEY", "api-key-secret-abc");
        envMap.put("AUTH_TOKEN", "jwt-token-secret-xyz");
        envMap.put("DB_PASSWORD", "db-pass-secret-123");
        envMap.put("APP_ENV", "staging");

        List<String> processArgs = new ArrayList<>(List.of(
                "--env=staging",
                "--endpoint=https://alice:topSecretPass@hub-cloud.browserstack.com/wd/hub"));
        Map<String, Object> processArguments = new LinkedHashMap<>();
        processArguments.put("args", processArgs);
        processArguments.put("env", envMap);

        MutableCapabilities caps = new MutableCapabilities();
        caps.setCapability("platformName", "iOS");
        caps.setCapability("appium:automationName", "XCUITest");
        caps.setCapability("bstack:options", bstackOptions);
        caps.setCapability("sauce:options", sauceOptions);
        caps.setCapability("LT:Options", ltOptions);
        caps.setCapability("appium:processArguments", processArguments);
        caps.setCapability("customPasswd", "raw-passwd-val");
        caps.setCapability("clientSecret", "raw-secret-val");
        caps.setCapability("authorization", "Bearer raw-auth-val");
        caps.setCapability("cookie", "SESSION=raw-cookie-val");
        caps.setCapability("credential", "raw-credential-val");
        caps.setCapability("privateKey", "-----BEGIN KEY-----");
        caps.setCapability("basicAuth", "raw-basic-auth-val");
        caps.setCapability("api_key", "raw-api-key-val");
        caps.setCapability("access_key", "raw-access-key-val");
        caps.setCapability("hubUri", URI.create("https://bob:hubSecret@grid.internal:4444/wd/hub"));

        Proxy proxy = new Proxy();
        proxy.setHttpProxy("http://proxyUser:proxySecret@proxy.internal:8080");
        caps.setCapability("proxy", proxy);

        String redacted = DriverFactoryHelperSupport.redactCapabilitiesForLog(caps);

        // No secret value may appear in plaintext anywhere in the formatted capability log.
        for (String leakedSecret : List.of(
                "bs-super-secret-key-999",
                "sauce-secret-456",
                "lt-secret-789",
                "api-key-secret-abc",
                "jwt-token-secret-xyz",
                "db-pass-secret-123",
                "topSecretPass",
                "raw-passwd-val",
                "raw-secret-val",
                "raw-auth-val",
                "raw-cookie-val",
                "raw-credential-val",
                "BEGIN KEY",
                "raw-basic-auth-val",
                "raw-api-key-val",
                "raw-access-key-val",
                "hubSecret",
                "proxySecret")) {
            Assert.assertFalse(redacted.contains(leakedSecret),
                    "Expected secret '" + leakedSecret + "' to be redacted, but found in: " + redacted);
        }

        // Non-secret capabilities must remain readable.
        for (String expected : List.of(
                "deviceName=iPhone 16 Pro",
                "platformVersion=27.0",
                "buildName=ios-27-smoke",
                "appium:automationName=XCUITest",
                "userName=mohab_user",
                "APP_ENV=staging",
                "accessKey=***",
                "https://***:***@hub-cloud.browserstack.com/wd/hub",
                "https://***:***@grid.internal:4444/wd/hub",
                "http://***:***@proxy.internal:8080")) {
            Assert.assertTrue(redacted.contains(expected),
                    "Expected '" + expected + "' to be preserved in: " + redacted);
        }

        // Live capabilities and nested maps/collections sent to WebDriver must remain untouched.
        Assert.assertEquals(bstackOptions.get("accessKey"), "bs-super-secret-key-999");
        Assert.assertEquals(sauceOptions.get("accessKey"), "sauce-secret-456");
        Assert.assertEquals(ltOptions.get("accessKey"), "lt-secret-789");
        Assert.assertEquals(envMap.get("API_KEY"), "api-key-secret-abc");
        Assert.assertEquals(processArgs.get(1),
                "--endpoint=https://alice:topSecretPass@hub-cloud.browserstack.com/wd/hub");
        Map<?, ?> liveBstack = (Map<?, ?>) caps.getCapability("bstack:options");
        Assert.assertNotNull(liveBstack);
        Assert.assertEquals(liveBstack.get("accessKey"), "bs-super-secret-key-999");
    }

    @Test
    public void redactCapabilitiesForLogHandlesNullNestedCapabilitiesArraysAndCycles() {
        Assert.assertEquals(DriverFactoryHelperSupport.redactCapabilitiesForLog(null), "null");

        MutableCapabilities nested = new MutableCapabilities();
        nested.setCapability("token", "nested-token-secret");
        nested.setCapability("author", "qa-team");

        Map<String, Object> cyclic = new LinkedHashMap<>();
        cyclic.put("password", "cyclic-pass-secret");
        cyclic.put("self", cyclic);

        MutableCapabilities root = new MutableCapabilities();
        root.setCapability("nestedCaps", nested);
        root.setCapability("cyclicMap", cyclic);
        root.setCapability("urls", new String[]{
                "https://user:pass@example.com/path",
                "https://example.com/@public-handle"
        });

        String redacted = DriverFactoryHelperSupport.redactCapabilitiesForLog(root);

        Assert.assertFalse(redacted.contains("nested-token-secret"));
        Assert.assertFalse(redacted.contains("cyclic-pass-secret"));
        Assert.assertFalse(redacted.contains("user:pass"));
        Assert.assertTrue(redacted.contains("author=qa-team"));
        Assert.assertTrue(redacted.contains("self=<circular>"));
        Assert.assertTrue(redacted.contains("https://***:***@example.com/path"));
        Assert.assertTrue(redacted.contains("https://example.com/@public-handle"));
        Capabilities liveNested = (Capabilities) root.getCapability("nestedCaps");
        Assert.assertNotNull(liveNested);
        Assert.assertEquals(String.valueOf(liveNested.getCapability("token")), "nested-token-secret");
    }

    @Test
    public void redactUriAndCapabilitiesHandleEncodedUserinfoAtSignInPasswordAndSchemelessProxy() {
        // Percent-encoded userinfo in valid URI must be redacted via getRawUserInfo().
        String encodedRedacted = DriverFactoryHelperSupport.redactUriCredentials(
                "https://alice:p%40ss%3Aword@hub-cloud.browserstack.com/wd/hub");
        Assert.assertEquals(encodedRedacted, "https://***:***@hub-cloud.browserstack.com/wd/hub");
        Assert.assertFalse(encodedRedacted.contains("p%40ss"));

        // Raw '@' inside password must redact through the final '@' before host.
        String rawAtRedacted = DriverFactoryHelperSupport.redactUriCredentials(
                "https://alice:p@ssword123@hub-cloud.browserstack.com/wd/hub");
        Assert.assertEquals(rawAtRedacted, "https://***:***@hub-cloud.browserstack.com/wd/hub");
        Assert.assertFalse(rawAtRedacted.contains("ssword123"));

        // Scheme-less proxy credentials and extra secret key names must be redacted while preserving authority/mailto.
        Proxy schemelessProxy = new Proxy();
        schemelessProxy.setHttpProxy("proxyUser:proxySecret@proxy.internal:8080");
        MutableCapabilities caps = new MutableCapabilities();
        caps.setCapability("proxy", schemelessProxy);
        caps.setCapability("args", List.of(
                "--proxy-server=argUser:argSecret@proxy.corp:3128",
                "mailto:qa@example.com"));
        caps.setCapability("passphrase", "secret-passphrase");
        caps.setCapability("bearer", "secret-bearer");
        caps.setCapability("pwd", "secret-pwd");
        caps.setCapability("authority", "hub.browserstack.com");

        String redacted = DriverFactoryHelperSupport.redactCapabilitiesForLog(caps);
        for (String secret : List.of("proxySecret", "argSecret", "secret-passphrase", "secret-bearer", "secret-pwd")) {
            Assert.assertFalse(redacted.contains(secret), "Leaked secret '" + secret + "' in: " + redacted);
        }
        Assert.assertTrue(redacted.contains("***:***@proxy.internal:8080"));
        Assert.assertTrue(redacted.contains("--proxy-server=***:***@proxy.corp:3128"));
        Assert.assertTrue(redacted.contains("mailto:qa@example.com"));
        Assert.assertTrue(redacted.contains("authority=hub.browserstack.com"));

        // Malformed URL errors must also redact credentials.
        java.net.MalformedURLException malformed = Assert.expectThrows(java.net.MalformedURLException.class,
                () -> DriverFactoryHelperSupport.normalizeRemoteServerPingBaseUrl("https://u:p@ss@bad host:4444/wd/hub"));
        Assert.assertNotNull(malformed.getMessage());
        Assert.assertFalse(malformed.getMessage().contains("p@ss"));

        // Secondary embedded URI credentials in query string must also be redacted.
        String chainedUrl = DriverFactoryHelperSupport.redactUriCredentials(
                "https://alice:first@hub.example.com/wd/hub?next=https://bob:second@grid.example.com");
        Assert.assertFalse(chainedUrl.contains("first"));
        Assert.assertFalse(chainedUrl.contains("second"));
        Assert.assertEquals(chainedUrl,
                "https://***:***@hub.example.com/wd/hub?next=https://***:***@grid.example.com");

        // Quoted JSON proxy string, IPv6 proxy host, and camelCase *Pwd / pwd* keys must be redacted.
        Proxy ipv6Proxy = new Proxy();
        ipv6Proxy.setHttpProxy("proxyUser:ipv6Secret@[::1]:8080");
        MutableCapabilities extraCaps = new MutableCapabilities();
        extraCaps.setCapability("extraJson", "{\"httpProxy\":\"proxyUser:jsonProxySecret@proxy.corp:3128\"}");
        extraCaps.setCapability("ipv6Proxy", ipv6Proxy);
        extraCaps.setCapability("dbPwd", "secret-db-pwd");
        extraCaps.setCapability("proxyPwd", "secret-proxy-pwd");
        extraCaps.setCapability("pwdHash", "secret-pwd-hash");
        String extraRedacted = DriverFactoryHelperSupport.redactCapabilitiesForLog(extraCaps);
        for (String secret : List.of("jsonProxySecret", "ipv6Secret", "secret-db-pwd", "secret-proxy-pwd", "secret-pwd-hash")) {
            Assert.assertFalse(extraRedacted.contains(secret), "Leaked secret '" + secret + "' in: " + extraRedacted);
        }
        Assert.assertTrue(extraRedacted.contains("\"***:***@proxy.corp:3128\""));
        Assert.assertTrue(extraRedacted.contains("***:***@[::1]:8080"));

        // Depth cap, failing Proxy.toJson() fallback, custom object scalar, email without colon, and null URI.
        Assert.assertEquals(DriverFactoryHelperSupport.redactUriCredentials(null), "");
        Map<String, Object> deep = new LinkedHashMap<>();
        Map<String, Object> cursor = deep;
        for (int i = 0; i < 36; i++) {
            Map<String, Object> next = new LinkedHashMap<>();
            cursor.put("level" + i, next);
            cursor = next;
        }
        Proxy brokenProxy = new Proxy() {
            @Override
            public Map<String, Object> toJson() {
                throw new IllegalStateException("broken proxy json");
            }

            @Override
            public String toString() {
                return "Proxy(http=http://brokenUser:brokenSecret@proxy.local:8080)";
            }
        };
        Object customHolder = new Object() {
            @Override
            public String toString() {
                return "endpoint=https://customUser:customSecret@grid.local/wd/hub";
            }
        };
        Map<String, Object> nestedNulls = new LinkedHashMap<>();
        nestedNulls.put("nullPassword", null);
        nestedNulls.put("nullNote", null);
        MutableCapabilities edgeCaps = new MutableCapabilities();
        edgeCaps.setCapability("deep", deep);
        edgeCaps.setCapability("brokenProxy", brokenProxy);
        edgeCaps.setCapability("customHolder", customHolder);
        edgeCaps.setCapability("nestedNulls", nestedNulls);
        edgeCaps.setCapability("contactEmail", "qa@example.com");
        edgeCaps.setCapability("flag", true);
        edgeCaps.setCapability("count", 42);

        String edgeRedacted = DriverFactoryHelperSupport.redactCapabilitiesForLog(edgeCaps);
        Assert.assertTrue(edgeRedacted.contains("<max-depth>"));
        Assert.assertFalse(edgeRedacted.contains("brokenSecret"));
        Assert.assertFalse(edgeRedacted.contains("customSecret"));
        Assert.assertTrue(edgeRedacted.contains("http://***:***@proxy.local:8080"));
        Assert.assertTrue(edgeRedacted.contains("https://***:***@grid.local/wd/hub"));
        Assert.assertTrue(edgeRedacted.contains("contactEmail=qa@example.com"));
        Assert.assertTrue(edgeRedacted.contains("flag=true"));
        Assert.assertTrue(edgeRedacted.contains("count=42"));
    }
}
