package com.shaft.gui.element.internal;

import com.shaft.driver.internal.DriverFactory.DriverFactoryHelper;
import com.shaft.gui.element.ElementActions;
import io.appium.java_client.AppiumBy;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class PageSourcePresenceTest {

    private static final String SAMPLE_XML = """
            <hierarchy>
              <node id="header_id" resource-id="com.example.app:id/title_label" content-desc="header_desc" text="Welcome"/>
              <node resource-id="com.example.app:id/action_btn" content-desc="primary_action" name="Submit" displayed="false"/>
              <node name="footer_text" text="v1.0"/>
            </hierarchy>
            """;

    @Test
    public void nullXPathNodesAreRejected() {
        Assert.assertThrows(IllegalArgumentException.class, () -> PageSourcePresence.xpathNodeCount(null));
    }

    @Test
    public void parseSnapshotEvaluatesMultipleStrategiesOnce() {
        PageSourcePresence.Snapshot snapshot = PageSourcePresence.parseSnapshot(SAMPLE_XML);
        Assert.assertFalse(snapshot.isEmpty());

        By byId = By.id("title_label");
        By byA11y = AppiumBy.accessibilityId("primary_action");
        By byName = By.name("footer_text");
        By byXpath = By.xpath("//*[@text='Welcome']");
        By missing = By.id("does_not_exist");

        Map<By, Integer> counts = snapshot.countAll(List.of(byId, byA11y, byName, byXpath, missing));
        Assert.assertEquals(counts.get(byId), Integer.valueOf(1));
        Assert.assertEquals(counts.get(byA11y), Integer.valueOf(1));
        Assert.assertEquals(counts.get(byName), Integer.valueOf(1));
        Assert.assertEquals(counts.get(byXpath), Integer.valueOf(1));
        Assert.assertEquals(counts.get(missing), Integer.valueOf(0));
        Assert.assertEquals(snapshot.missing(List.of(byId, byA11y, missing)), List.of(missing));
        Assert.assertTrue(snapshot.isPresent(byA11y));
        Assert.assertFalse(snapshot.isPresent(missing));
    }

    @Test
    public void blankOrNullSnapshotHandlesEmptyAndRejectsInvalidLocator() {
        PageSourcePresence.Snapshot empty = PageSourcePresence.parseSnapshot("   ");
        Assert.assertTrue(empty.isEmpty());
        Assert.assertEquals(empty.count(By.id("a")), 0);
        Assert.assertEquals(empty.missing(List.of(By.id("a"), By.id("b"))), List.of(By.id("a"), By.id("b")));
        Assert.assertTrue(PageSourcePresence.parseSnapshot(null).isEmpty());
        Assert.assertThrows(IllegalArgumentException.class, () -> empty.count(null));
    }

    @Test
    public void elementActionsBatchMethodsFetchPageSourceExactlyOnce() {
        AtomicInteger calls = new AtomicInteger();
        WebDriver stubDriver = (WebDriver) Proxy.newProxyInstance(
                WebDriver.class.getClassLoader(),
                new Class<?>[]{WebDriver.class},
                (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "getPageSource" -> {
                            calls.incrementAndGet();
                            yield SAMPLE_XML;
                        }
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        case "toString" -> "StubWebDriver";
                        default -> throw new UnsupportedOperationException("Unexpected WebDriver call: " + method.getName());
                    };
                });
        DriverFactoryHelper helper = new DriverFactoryHelper(stubDriver);
        ElementActions actions = new ElementActions(helper);

        By[] presentLocators = new By[]{
                By.id("title_label"),
                AppiumBy.accessibilityId("primary_action"),
                By.name("footer_text"),
                By.xpath("//*[@text='Welcome']"),
                By.xpath("//*[@name='Submit']")
        };

        Map<By, Integer> counts = actions.getPageSourceElementsCounts(presentLocators);
        Assert.assertEquals(counts.size(), 5);
        Assert.assertEquals(calls.get(), 1);

        calls.set(0);
        Assert.assertTrue(actions.areAllPresentInPageSource(presentLocators));
        Assert.assertEquals(calls.get(), 1);

        calls.set(0);
        Assert.assertSame(actions.assertAllPresentInPageSource(presentLocators), actions);
        Assert.assertEquals(calls.get(), 1);

        calls.set(0);
        By miss1 = By.id("missing_one");
        By miss2 = By.id("missing_two");
        AssertionError err = Assert.expectThrows(AssertionError.class,
                () -> actions.assertAllPresentInPageSource(By.id("title_label"), miss1, miss2));
        Assert.assertTrue(err.getMessage().contains("missing_one"), err.getMessage());
        Assert.assertTrue(err.getMessage().contains("missing_two"), err.getMessage());
        Assert.assertEquals(calls.get(), 1);

        Assert.assertThrows(IllegalArgumentException.class, actions::assertAllPresentInPageSource);
    }
}
