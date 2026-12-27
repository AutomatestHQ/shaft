package com.shaft.gui.element.internal;

import com.shaft.driver.SHAFT;
import com.shaft.gui.internal.exceptions.MultipleElementsFoundException;
import com.shaft.properties.internal.Properties;
import io.appium.java_client.AppiumDriver;
import io.appium.java_client.ios.IOSDriver;
import org.openqa.selenium.By;
import org.openqa.selenium.Capabilities;
import org.openqa.selenium.MutableCapabilities;
import org.openqa.selenium.Rectangle;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.WrapsDriver;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Test(singleThreaded = true)
public class NestedDuplicateElementResolverUnitTest {

    private static final By LOCATOR = By.xpath("//*[@name='Session ID']");

    @BeforeMethod
    public void resetPropertiesBefore() {
        Properties.clearForCurrentThread();
        SHAFT.Properties.flags.set().forceCheckElementLocatorIsUnique(true);
        SHAFT.Properties.flags.set().deduplicateNestedMobileElements(true);
        SHAFT.Properties.platform.set().targetPlatform("IOS");
        SHAFT.Properties.mobile.set().browserName("");
    }

    @AfterMethod(alwaysRun = true)
    public void resetPropertiesAfter() {
        Properties.clearForCurrentThread();
    }

    private static IOSDriver mockIosNativeDriver() {
        IOSDriver driver = mock(IOSDriver.class);
        MutableCapabilities caps = new MutableCapabilities();
        caps.setCapability("platformName", "iOS");
        caps.setCapability("appium:automationName", "XCUITest");
        when(driver.getCapabilities()).thenReturn(caps);
        return driver;
    }

    private static WebElement mockMobileElement(
            @javax.annotation.Nullable String accessible,
            @javax.annotation.Nullable String name,
            @javax.annotation.Nullable String label,
            @javax.annotation.Nullable Rectangle rect) {
        WebElement element = mock(WebElement.class);
        when(element.getAttribute("accessible")).thenReturn(accessible);
        when(element.getAttribute("name")).thenReturn(name);
        when(element.getAttribute("label")).thenReturn(label);
        when(element.getRect()).thenReturn(rect);
        when(element.isDisplayed()).thenReturn(true);
        when(element.isEnabled()).thenReturn(true);
        return element;
    }

    @Test
    public void resolvesOuterAccessibleButtonWrappingInaccessibleInnerButton() {
        IOSDriver driver = mockIosNativeDriver();
        WebElement outerButton = mockMobileElement(
                "true", "login_iamAnotherWayAlert_sessionIdButton", "Session ID", new Rectangle(20, 400, 44, 300));
        WebElement innerButton = mockMobileElement(
                "false", "login_iamAnotherWayAlert_sessionIdButton", "Session ID", new Rectangle(20, 400, 44, 300));

        Optional<WebElement> resolved = NestedDuplicateElementResolver.resolve(driver, List.of(outerButton, innerButton));
        Assert.assertTrue(resolved.isPresent());
        Assert.assertSame(resolved.get(), outerButton);

        // Verify ActionsSupport wiring narrows cleanly without throwing.
        AtomicReference<List<WebElement>> found = new AtomicReference<>(List.of(outerButton, innerButton));
        ActionsSupport.narrowOrHealOrThrowWhenAmbiguous(
                driver, LOCATOR, "click", found, new AtomicReference<>(), false, "");
        List<WebElement> narrowedList = found.get();
        Assert.assertNotNull(narrowedList);
        Assert.assertEquals(narrowedList.size(), 1);
        Assert.assertSame(narrowedList.getFirst(), outerButton);
    }

    @Test
    public void resolvesInnerAccessibleStaticTextInsideInaccessibleSheetWrapper() {
        IOSDriver driver = mockIosNativeDriver();
        WebElement outerSheet = mockMobileElement(
                "false", "Log In another way", "Log In another way", new Rectangle(0, 300, 400, 390));
        WebElement innerStaticText = mockMobileElement(
                "true", "Log In another way", "Log In another way", new Rectangle(24, 324, 28, 342));

        Optional<WebElement> resolved = NestedDuplicateElementResolver.resolve(driver, List.of(outerSheet, innerStaticText));
        Assert.assertTrue(resolved.isPresent());
        Assert.assertSame(resolved.get(), innerStaticText);
    }

    @Test
    public void resolvesThreeLevelNestedChainAroundSingleAccessibleNode() {
        IOSDriver driver = mockIosNativeDriver();
        WebElement outerWrapper = mockMobileElement(
                "false", "Continue", "Continue", new Rectangle(10, 100, 60, 320));
        WebElement middleAccessible = mockMobileElement(
                "true", "Continue", "Continue", new Rectangle(12, 102, 56, 316));
        WebElement innerOverlay = mockMobileElement(
                "false", "Continue", "Continue", new Rectangle(12, 102, 56, 316));

        Optional<WebElement> resolved = NestedDuplicateElementResolver.resolve(
                driver, List.of(outerWrapper, middleAccessible, innerOverlay));
        Assert.assertTrue(resolved.isPresent());
        Assert.assertSame(resolved.get(), middleAccessible);
    }

    @Test
    public void honorsTwoPixelContainmentToleranceAndRejectsThreePixelOverhang() {
        IOSDriver driver = mockIosNativeDriver();
        WebElement outer = mockMobileElement("true", "Submit", "Submit", new Rectangle(10, 10, 40, 100));
        WebElement innerWithin2px = mockMobileElement("false", "Submit", "Submit", new Rectangle(8, 8, 44, 104));
        WebElement innerBeyond2px = mockMobileElement("false", "Submit", "Submit", new Rectangle(7, 10, 40, 100));

        Assert.assertTrue(NestedDuplicateElementResolver.resolve(driver, List.of(outer, innerWithin2px)).isPresent());
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(driver, List.of(outer, innerBeyond2px)).isEmpty());
    }

    @Test
    public void fallsBackToXmlHierarchyWhenRectIsUnavailable() {
        IOSDriver driver = mockIosNativeDriver();
        WebElement outer = mockMobileElement("true", "Session ID", "Session ID", null);
        when(outer.getRect()).thenThrow(new WebDriverException("rect unsupported"));
        when(outer.getAttribute("type")).thenReturn("XCUIElementTypeButton");
        WebElement inner = mockMobileElement("false", "Session ID", "Session ID", null);
        when(inner.getRect()).thenThrow(new WebDriverException("rect unsupported"));
        when(inner.getAttribute("type")).thenReturn("XCUIElementTypeButton");

        String xmlHierarchy = """
                <AppiumAUT>
                  <XCUIElementTypeAlert>
                    <XCUIElementTypeButton accessible="true" name="Session ID" label="Session ID">
                      <XCUIElementTypeButton accessible="false" name="Session ID" label="Session ID"/>
                    </XCUIElementTypeButton>
                  </XCUIElementTypeAlert>
                </AppiumAUT>
                """;
        // full-source-justified: minimal synthetic XCUITest XML hierarchy exercises XML-fallback containment proof when getRect is unavailable
        when(driver.getPageSource()).thenReturn(xmlHierarchy);

        Optional<WebElement> resolved = NestedDuplicateElementResolver.resolve(driver, List.of(outer, inner));
        Assert.assertTrue(resolved.isPresent());
        Assert.assertSame(resolved.get(), outer);
    }

    @Test
    public void xmlFallbackRejectsDisjointSiblingElements() {
        IOSDriver driver = mockIosNativeDriver();
        WebElement first = mockMobileElement("true", "Session ID", "Session ID", null);
        WebElement second = mockMobileElement("false", "Session ID", "Session ID", null);
        String xmlHierarchy = """
                <AppiumAUT>
                  <XCUIElementTypeOther>
                    <XCUIElementTypeButton accessible="true" name="Session ID" label="Session ID"/>
                    <XCUIElementTypeButton accessible="false" name="Session ID" label="Session ID"/>
                  </XCUIElementTypeOther>
                </AppiumAUT>
                """;
        // full-source-justified: minimal synthetic XCUITest XML hierarchy proves disjoint XML siblings fail closed
        when(driver.getPageSource()).thenReturn(xmlHierarchy);

        Assert.assertTrue(NestedDuplicateElementResolver.resolve(driver, List.of(first, second)).isEmpty());
    }

    @Test
    public void throwsMultipleElementsFoundForSpatiallyDisjointButtonsWithSameName() {
        IOSDriver driver = mockIosNativeDriver();
        WebElement firstButton = mockMobileElement("true", "Submit", "Submit", new Rectangle(10, 100, 44, 120));
        WebElement secondButton = mockMobileElement("false", "Submit", "Submit", new Rectangle(10, 300, 44, 120));

        Assert.assertTrue(NestedDuplicateElementResolver.resolve(driver, List.of(firstButton, secondButton)).isEmpty());
        AtomicReference<List<WebElement>> found = new AtomicReference<>(List.of(firstButton, secondButton));
        Assert.expectThrows(MultipleElementsFoundException.class, () ->
                ActionsSupport.narrowOrHealOrThrowWhenAmbiguous(
                        driver, LOCATOR, "click", found, new AtomicReference<>(), false, ""));
    }

    @Test
    public void throwsMultipleElementsFoundForTwoOverlappingAccessibleTrueButtons() {
        IOSDriver driver = mockIosNativeDriver();
        WebElement first = mockMobileElement("true", "Submit", "Submit", new Rectangle(10, 100, 44, 120));
        WebElement second = mockMobileElement("true", "Submit", "Submit", new Rectangle(10, 100, 44, 120));

        Assert.assertTrue(NestedDuplicateElementResolver.resolve(driver, List.of(first, second)).isEmpty());
        AtomicReference<List<WebElement>> found = new AtomicReference<>(List.of(first, second));
        Assert.expectThrows(MultipleElementsFoundException.class, () ->
                ActionsSupport.narrowOrHealOrThrowWhenAmbiguous(
                        driver, LOCATOR, "click", found, new AtomicReference<>(), false, ""));
    }

    @Test
    public void throwsMultipleElementsFoundForTwoInaccessibleNodesOrMismatchedIdentity() {
        IOSDriver driver = mockIosNativeDriver();
        WebElement inaccessibleA = mockMobileElement("false", "Submit", "Submit", new Rectangle(10, 100, 44, 120));
        WebElement inaccessibleB = mockMobileElement("false", "Submit", "Submit", new Rectangle(10, 100, 44, 120));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(driver, List.of(inaccessibleA, inaccessibleB)).isEmpty());

        WebElement accessibleSubmit = mockMobileElement("true", "Submit", "Submit", new Rectangle(10, 100, 44, 120));
        WebElement inaccessibleCancel = mockMobileElement("false", "Cancel", "Cancel", new Rectangle(10, 100, 44, 120));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(driver, List.of(accessibleSubmit, inaccessibleCancel)).isEmpty());

        AtomicReference<List<WebElement>> found = new AtomicReference<>(List.of(accessibleSubmit, inaccessibleCancel));
        Assert.expectThrows(MultipleElementsFoundException.class, () ->
                ActionsSupport.narrowOrHealOrThrowWhenAmbiguous(
                        driver, LOCATOR, "click", found, new AtomicReference<>(), false, ""));
    }

    @Test
    public void leavesDesktopWebDriverAndMobileWebAndDisabledFlagUntouched() {
        WebDriver desktopDriver = mock(WebDriver.class);
        WebElement outer = mockMobileElement("true", "Submit", "Submit", new Rectangle(10, 100, 44, 120));
        WebElement inner = mockMobileElement("false", "Submit", "Submit", new Rectangle(10, 100, 44, 120));

        Assert.assertTrue(NestedDuplicateElementResolver.resolve(desktopDriver, List.of(outer, inner)).isEmpty());

        // Mobile web driver (browserName capability set) must not deduplicate.
        AppiumDriver mobileWebDriver = mock(AppiumDriver.class);
        Capabilities webCaps = new MutableCapabilities(java.util.Map.of("platformName", "iOS", "browserName", "Safari"));
        when(mobileWebDriver.getCapabilities()).thenReturn(webCaps);
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(mobileWebDriver, List.of(outer, inner)).isEmpty());

        // Opt-out flag disables deduplication on mobile native driver.
        IOSDriver iosDriver = mockIosNativeDriver();
        SHAFT.Properties.flags.set().deduplicateNestedMobileElements(false);
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(outer, inner)).isEmpty());
    }

    @Test
    public void failsClosedOnStaleElementExceptionAndWorksThroughWrappedDriverAndElementActionsHelper() {
        IOSDriver iosDriver = mockIosNativeDriver();
        WebElement outer = mockMobileElement("true", "Session ID", "Session ID", new Rectangle(10, 100, 44, 120));
        WebElement stale = mock(WebElement.class);
        when(stale.getAttribute("accessible")).thenThrow(new StaleElementReferenceException("stale"));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(outer, stale)).isEmpty());

        // Wrapped AppiumDriver (e.g. decorator) is unwrapped properly.
        WebElement inner = mockMobileElement("false", "Session ID", "Session ID", new Rectangle(10, 100, 44, 120));
        interface WrappedWebDriver extends WebDriver, WrapsDriver {
        }
        WrappedWebDriver wrapped = mock(WrappedWebDriver.class);
        when(wrapped.getWrappedDriver()).thenReturn(iosDriver);
        Optional<WebElement> resolved = NestedDuplicateElementResolver.resolve(wrapped, List.of(outer, inner));
        Assert.assertTrue(resolved.isPresent());
        Assert.assertSame(resolved.get(), outer);

        // ElementActionsHelper.narrowAmbiguousMatch collapses proven nested duplicates even before last-resort timeout.
        ElementActionsHelper helper = new ElementActionsHelper(false);
        List<WebElement> narrowed = helper.narrowAmbiguousMatch(
                iosDriver, LOCATOR, List.of(outer, inner), true, new AtomicBoolean(false));
        Assert.assertEquals(narrowed.size(), 1);
        Assert.assertSame(narrowed.getFirst(), outer);

        // Disjoint elements through ElementActionsHelper.narrowAmbiguousMatch still throw MultipleElementsFoundException.
        WebElement disjoint = mockMobileElement("false", "Session ID", "Session ID", new Rectangle(10, 500, 44, 120));
        Assert.expectThrows(MultipleElementsFoundException.class, () ->
                helper.narrowAmbiguousMatch(iosDriver, LOCATOR, List.of(outer, disjoint), true, new AtomicBoolean(false)));
    }

    @Test
    public void excludesDesktopAppiumWebViewStaleDuringRectAndZeroOverlapAdjacentRects() {
        WebElement outer = mockMobileElement("true", "Submit", "Submit", new Rectangle(10, 100, 44, 120));
        WebElement inner = mockMobileElement("false", "Submit", "Submit", new Rectangle(10, 100, 44, 120));

        // Desktop Appium driver (Windows/macOS/Linux) must not deduplicate.
        AppiumDriver windowsAppium = mock(AppiumDriver.class);
        when(windowsAppium.getCapabilities()).thenReturn(new MutableCapabilities(java.util.Map.of("platformName", "Windows")));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(windowsAppium, List.of(outer, inner)).isEmpty());

        // Hybrid IOSDriver switched to WEBVIEW_* context must not deduplicate.
        IOSDriver webViewIos = mockIosNativeDriver();
        when(webViewIos.getContext()).thenReturn("WEBVIEW_12345.1");
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(webViewIos, List.of(outer, inner)).isEmpty());

        // StaleElementReferenceException during getRect() must fail closed rather than falling back to XML.
        IOSDriver iosDriver = mockIosNativeDriver();
        WebElement staleDuringRect = mockMobileElement("false", "Submit", "Submit", null);
        when(staleDuringRect.getRect()).thenThrow(new StaleElementReferenceException("stale during rect"));
        // full-source-justified: minimal synthetic XML fixture verifies StaleElementReferenceException during getRect fails closed without using XML fallback
        when(iosDriver.getPageSource()).thenReturn(
                "<AppiumAUT><XCUIElementTypeButton accessible=\"true\" name=\"Submit\" label=\"Submit\">"
                        + "<XCUIElementTypeButton accessible=\"false\" name=\"Submit\" label=\"Submit\"/>"
                        + "</XCUIElementTypeButton></AppiumAUT>");
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(outer, staleDuringRect)).isEmpty());

        // Adjacent zero-overlap tiny rects (within 2px edge distance but 0 overlap area) must fail closed.
        WebElement leftTiny = mockMobileElement("true", "Dot", "Dot", new Rectangle(0, 0, 20, 2));
        WebElement rightTiny = mockMobileElement("false", "Dot", "Dot", new Rectangle(2, 0, 20, 2));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(leftTiny, rightTiny)).isEmpty());

        // Driver errors during getContext() or getCapabilities() must fail closed (never fail open).
        IOSDriver failingContextDriver = mockIosNativeDriver();
        when(failingContextDriver.getContext()).thenThrow(new WebDriverException("context error"));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(failingContextDriver, List.of(outer, inner)).isEmpty());

        IOSDriver failingCapsDriver = mock(IOSDriver.class);
        when(failingCapsDriver.getCapabilities()).thenThrow(new WebDriverException("caps error"));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(failingCapsDriver, List.of(outer, inner)).isEmpty());
    }

    @Test
    public void coversBoundaryInputsMobilePlatformsSemanticIdentityAndXmlFallbackGuards() {
        IOSDriver iosDriver = mockIosNativeDriver();
        WebElement outer = mockMobileElement("true", "Submit", "Submit", new Rectangle(10, 100, 44, 120));
        WebElement inner = mockMobileElement("false", "Submit", "Submit", new Rectangle(10, 100, 44, 120));

        // Null/short lists, null element entries, null/invalid accessible flags, and mobile-web property config.
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(null, List.of(outer, inner)).isEmpty());
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, null).isEmpty());
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(outer)).isEmpty());
        List<WebElement> listWithNull = new java.util.ArrayList<>();
        listWithNull.add(outer);
        listWithNull.add(null);
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, listWithNull).isEmpty());

        WebElement missingAccessible = mockMobileElement(null, "Submit", "Submit", new Rectangle(10, 100, 44, 120));
        WebElement invalidAccessible = mockMobileElement("maybe", "Submit", "Submit", new Rectangle(10, 100, 44, 120));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(outer, missingAccessible)).isEmpty());
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(outer, invalidAccessible)).isEmpty());

        // Mobile web configured via properties must fail closed.
        SHAFT.Properties.mobile.set().browserName("safari");
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(outer, inner)).isEmpty());
        SHAFT.Properties.mobile.set().browserName("");

        // Generic AppiumDriver with Android platform capability, null capabilities, and failing capabilities.
        AppiumDriver androidPlatformAppium = mock(AppiumDriver.class);
        when(androidPlatformAppium.getCapabilities()).thenReturn(new MutableCapabilities(java.util.Map.of("platformName", "Android")));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(androidPlatformAppium, List.of(outer, inner)).isPresent());

        AppiumDriver nullCapsAppium = mock(AppiumDriver.class);
        when(nullCapsAppium.getCapabilities()).thenReturn(null);
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(nullCapsAppium, List.of(outer, inner)).isEmpty());

        AppiumDriver throwingCapsAppium = mock(AppiumDriver.class);
        when(throwingCapsAppium.getCapabilities()).thenThrow(new WebDriverException("caps unavailable"));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(throwingCapsAppium, List.of(outer, inner)).isEmpty());

        // Self-wrapping WrapsDriver terminates safely without infinite loop.
        interface SelfWrappingDriver extends WebDriver, WrapsDriver {
        }
        SelfWrappingDriver selfWrap = mock(SelfWrappingDriver.class);
        when(selfWrap.getWrappedDriver()).thenReturn(selfWrap);
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(selfWrap, List.of(outer, inner)).isEmpty());

        // Semantic identity: match by label only when name is blank, and reject matching name with contradicting label.
        WebElement labelOnlyOuter = mockMobileElement("true", "   ", "Continue", new Rectangle(10, 100, 44, 120));
        WebElement labelOnlyInner = mockMobileElement("false", null, "Continue", new Rectangle(10, 100, 44, 120));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(labelOnlyOuter, labelOnlyInner)).isPresent());

        WebElement sameNameDiffLabel = mockMobileElement("false", "Submit", "Cancel", new Rectangle(10, 100, 44, 120));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(outer, sameNameDiffLabel)).isEmpty());

        // NATIVE_APP context on IOSDriver is explicitly allowed.
        when(iosDriver.getContext()).thenReturn("NATIVE_APP");
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(outer, inner)).isPresent());

        // XML fallback edge cases: blank source, malformed XML, missing/ambiguous XML nodes, UID matching, stale/error optional attrs, and ancestor wrapper.
        WebElement noRectOuter = mockMobileElement("false", "AlertTitle", "AlertTitle", null);
        WebElement noRectInner = mockMobileElement("true", "AlertTitle", "AlertTitle", null);
        when(noRectOuter.getAttribute("UID")).thenReturn("uid-outer");
        when(noRectInner.getAttribute("UID")).thenReturn("uid-inner");

        when(iosDriver.getPageSource()).thenReturn("   ");
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(noRectOuter, noRectInner)).isEmpty());

        when(iosDriver.getPageSource()).thenReturn("<broken-xml");
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(noRectOuter, noRectInner)).isEmpty());

        // full-source-justified: minimal synthetic XML fixture exercises missing target match in XML fallback
        when(iosDriver.getPageSource()).thenReturn("<AppiumAUT><XCUIElementTypeOther/></AppiumAUT>");
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(noRectOuter, noRectInner)).isEmpty());

        // full-source-justified: minimal synthetic XML fixture exercises UID mismatch and missing redundant node in XML fallback
        when(iosDriver.getPageSource()).thenReturn(
                "<AppiumAUT><XCUIElementTypeStaticText UID=\"uid-inner\" accessible=\"true\" name=\"AlertTitle\" label=\"AlertTitle\"/></AppiumAUT>");
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(noRectOuter, noRectInner)).isEmpty());

        // full-source-justified: minimal synthetic XML fixture exercises accessible=false ancestor wrapping accessible=true child with UID match
        when(iosDriver.getPageSource()).thenReturn(
                "<AppiumAUT><XCUIElementTypeSheet UID=\"uid-outer\" accessible=\"false\" name=\"AlertTitle\" label=\"AlertTitle\">"
                        + "<XCUIElementTypeStaticText UID=\"uid-inner\" accessible=\"true\" name=\"AlertTitle\" label=\"AlertTitle\"/>"
                        + "</XCUIElementTypeSheet></AppiumAUT>");
        Optional<WebElement> xmlAncestorResolved = NestedDuplicateElementResolver.resolve(
                iosDriver, List.of(noRectOuter, noRectInner));
        Assert.assertTrue(xmlAncestorResolved.isPresent());
        Assert.assertSame(xmlAncestorResolved.get(), noRectInner);

        // StaleElementReferenceException during optional attribute read fails closed; non-stale error degrades gracefully.
        WebElement staleType = mockMobileElement("false", "AlertTitle", "AlertTitle", null);
        when(staleType.getAttribute("type")).thenThrow(new StaleElementReferenceException("stale type"));
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(noRectInner, staleType)).isEmpty());

        WebElement unsupportedType = mockMobileElement("false", "AlertTitle", "AlertTitle", null);
        when(unsupportedType.getAttribute("type")).thenThrow(new WebDriverException("unsupported type"));
        when(unsupportedType.getAttribute("UID")).thenReturn("uid-outer");
        Assert.assertTrue(NestedDuplicateElementResolver.resolve(iosDriver, List.of(noRectInner, unsupportedType)).isPresent());
    }
}
