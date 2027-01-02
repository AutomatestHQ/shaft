package com.shaft.validation.internal;

import com.shaft.driver.SHAFT;
import com.shaft.gui.element.ElementActions;
import com.shaft.gui.element.internal.ElementActionsHelper;
import com.shaft.gui.internal.image.ScreenshotManager;
import com.shaft.properties.internal.Properties;
import com.shaft.tools.io.internal.ProgressBarLogger;
import com.shaft.validation.ValidationEnums;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.Rectangle;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class ValidateElementExistsWaitUnitTest {
    @AfterMethod(alwaysRun = true)
    public void cleanup() {
        Properties.clearForCurrentThread();
        ValidationsHelper.resetVerificationStateAfterFailing();
    }

    private static void configureMinimalReporting() {
        SHAFT.Properties.reporting.set().captureElementName(false);
        SHAFT.Properties.flags.set().forceCheckElementLocatorIsUnique(false);
        SHAFT.Properties.visuals.set().createAnimatedGif(false);
        SHAFT.Properties.visuals.set().screenshotParamsWhenToTakeAScreenshot("Never");
        SHAFT.Properties.visuals.set().whenToTakePageSourceSnapshot("Never");
        SHAFT.Properties.timeouts.set().defaultElementIdentificationTimeout(1);
    }

    @Test(description = "validateElementExists probes driver.findElements directly without nested ElementActions waits")
    public void validateElementExistsUsesSingleProbeAndPassesPreLocatedElement() {
        configureMinimalReporting();
        By locator = By.id("single-probe");
        WebDriver driver = mock(WebDriver.class, Mockito.withSettings().extraInterfaces(TakesScreenshot.class));
        WebElement element = mock(WebElement.class);
        when(driver.findElements(locator)).thenReturn(List.of(element));
        ValidationsHelper helper = new ValidationsHelper(ValidationEnums.ValidationCategory.HARD_ASSERT);

        try (MockedConstruction<ElementActions> elementActions = Mockito.mockConstruction(ElementActions.class);
             MockedConstruction<ScreenshotManager> screenshots = Mockito.mockConstruction(ScreenshotManager.class,
                     (mock, context) -> {
                         when(mock.takeScreenshot(any(), any(), any(), anyString(), anyBoolean())).thenReturn(List.of());
                         when(mock.takeScreenshot(any(), any(), anyString(), anyBoolean())).thenReturn(List.of());
                     })) {
            helper.validateElementExists(driver, locator, ValidationEnums.ValidationType.POSITIVE);

            Assert.assertTrue(elementActions.constructed().isEmpty(),
                    "validateElementExists must not construct ElementActions inside fluentWait");
            verify(driver).findElements(locator);
            verify(driver, never()).findElement(locator);
            Assert.assertEquals(screenshots.constructed().size(), 1);
            ScreenshotManager manager = screenshots.constructed().getFirst();
            verify(manager).takeScreenshot(driver, locator, element, "Assert", true);
            verify(manager, never()).takeScreenshot(driver, locator, "Assert", true);
        }
    }

    @Test(description = "validateElementExists falls back to findElement().isDisplayed() only when findElements is empty")
    public void validateElementExistsFallsBackWhenFindElementsIsEmpty() {
        configureMinimalReporting();
        By locator = By.id("flutter-fallback");
        WebDriver driver = mock(WebDriver.class, Mockito.withSettings().extraInterfaces(TakesScreenshot.class));
        WebElement element = mock(WebElement.class);
        when(driver.findElements(locator)).thenReturn(List.of());
        when(driver.findElement(locator)).thenReturn(element);
        when(element.isDisplayed()).thenReturn(true);
        ValidationsHelper helper = new ValidationsHelper(ValidationEnums.ValidationCategory.HARD_ASSERT);

        try (MockedConstruction<ElementActions> elementActions = Mockito.mockConstruction(ElementActions.class);
             MockedConstruction<ScreenshotManager> screenshots = Mockito.mockConstruction(ScreenshotManager.class,
                     (mock, context) -> when(mock.takeScreenshot(any(), any(), any(), anyString(), anyBoolean()))
                             .thenReturn(List.of()))) {
            helper.validateElementExists(driver, locator, ValidationEnums.ValidationType.POSITIVE);

            Assert.assertTrue(elementActions.constructed().isEmpty());
            verify(driver).findElements(locator);
            verify(driver).findElement(locator);
            verify(element).isDisplayed();
            verify(screenshots.constructed().getFirst()).takeScreenshot(driver, locator, element, "Assert", true);
        }
    }

    @Test(description = "ScreenshotManager uses pre-located WebElement without duplicate findElements lookup")
    public void screenshotManagerUsesPreLocatedElementWithoutDuplicateLookup() {
        SHAFT.Properties.visuals.set().screenshotParamsWhenToTakeAScreenshot("ValidationPointsOnly");
        SHAFT.Properties.visuals.set().screenshotParamsScreenshotType("ELEMENT");
        SHAFT.Properties.visuals.set().screenshotParamsHighlightMethod("AI");
        SHAFT.Properties.visuals.set().screenshotParamsHighlightElements(true);
        SHAFT.Properties.visuals.set().screenshotParamsWatermark(false);
        SHAFT.Properties.visuals.set().createAnimatedGif(false);

        By locator = By.id("prelocated");
        WebDriver driver = mock(WebDriver.class, Mockito.withSettings().extraInterfaces(TakesScreenshot.class));
        WebElement preLocated = mock(WebElement.class);
        when(preLocated.getRect()).thenReturn(new Rectangle(1, 2, 20, 10));
        when(preLocated.getScreenshotAs(OutputType.BYTES)).thenReturn(new byte[]{1, 2, 3});

        List<Object> attachment = new ScreenshotManager().takeScreenshot(driver, locator, preLocated, "Assert", true);

        Assert.assertNotNull(attachment);
        Assert.assertFalse(attachment.isEmpty());
        verify(preLocated).getRect();
        verify(preLocated).getScreenshotAs(OutputType.BYTES);
        verify(driver, never()).findElements(any());
        verify(driver, never()).findElement(any());
    }

    @Test(description = "ValidationsExecutor closes ProgressBarLogger before ScreenshotManager.takeScreenshot runs")
    public void progressBarLoggerClosesBeforeScreenshotCapture() {
        configureMinimalReporting();
        By locator = By.id("progress-scope");
        WebDriver driver = mock(WebDriver.class, Mockito.withSettings().extraInterfaces(TakesScreenshot.class));
        WebElement element = mock(WebElement.class);
        when(driver.findElements(locator)).thenReturn(List.of(element));

        List<String> events = new ArrayList<>();
        try (MockedConstruction<ProgressBarLogger> progressBars = Mockito.mockConstruction(ProgressBarLogger.class,
                (mock, context) -> doAnswer(invocation -> {
                    events.add("progressBar.close");
                    return null;
                }).when(mock).close());
             MockedConstruction<ScreenshotManager> screenshots = Mockito.mockConstruction(ScreenshotManager.class,
                     (mock, context) -> when(mock.takeScreenshot(any(), any(), any(), anyString(), anyBoolean()))
                             .thenAnswer(invocation -> {
                                 events.add("screenshot.take");
                                 return List.of();
                             }))) {
            new ValidationsBuilder(ValidationEnums.ValidationCategory.HARD_ASSERT)
                    .element(driver, locator)
                    .exists()
                    .perform();

            Assert.assertFalse(progressBars.constructed().isEmpty());
            Assert.assertFalse(screenshots.constructed().isEmpty());
        }

        int closeIndex = events.indexOf("progressBar.close");
        int screenshotIndex = events.indexOf("screenshot.take");
        Assert.assertTrue(closeIndex >= 0, "Expected ProgressBarLogger.close() to run: " + events);
        Assert.assertTrue(screenshotIndex > closeIndex,
                "Expected ProgressBarLogger.close() before ScreenshotManager.takeScreenshot(): " + events);
    }

    @Test(description = "StaleElementReferenceException on pre-located WebElement degrades cleanly without crashing reporting")
    public void stalePreLocatedElementDegradesCleanlyDuringScreenshotCapture() {
        SHAFT.Properties.visuals.set().screenshotParamsWhenToTakeAScreenshot("ValidationPointsOnly");
        SHAFT.Properties.visuals.set().screenshotParamsScreenshotType("VIEWPORT");
        SHAFT.Properties.visuals.set().screenshotParamsHighlightMethod("AI");
        SHAFT.Properties.visuals.set().screenshotParamsHighlightElements(true);
        SHAFT.Properties.visuals.set().screenshotParamsWatermark(false);
        SHAFT.Properties.visuals.set().createAnimatedGif(false);

        By locator = By.id("stale-prelocated");
        WebDriver driver = mock(WebDriver.class, Mockito.withSettings().extraInterfaces(TakesScreenshot.class));
        when(((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES)).thenReturn(new byte[]{1, 2, 3});
        WebElement staleElement = mock(WebElement.class);
        when(staleElement.getRect()).thenThrow(new StaleElementReferenceException("detached"));

        List<Object> attachment = new ScreenshotManager().takeScreenshot(driver, locator, staleElement, "Assert", true);

        Assert.assertNotNull(attachment);
        Assert.assertFalse(attachment.isEmpty());
        verify(driver, never()).findElements(any());
    }

    @Test(description = "JavaScript highlight covers pass/fail with existing and empty style and resets style after capture")
    public void javascriptHighlightAppliesAndResetsStyleForPassAndFail() {
        SHAFT.Properties.visuals.set().screenshotParamsWhenToTakeAScreenshot("ValidationPointsOnly");
        SHAFT.Properties.visuals.set().screenshotParamsScreenshotType("VIEWPORT");
        SHAFT.Properties.visuals.set().screenshotParamsHighlightMethod("JavaScript");
        SHAFT.Properties.visuals.set().screenshotParamsHighlightElements(true);
        SHAFT.Properties.visuals.set().screenshotParamsWatermark(false);
        SHAFT.Properties.visuals.set().createAnimatedGif(false);

        By locator = By.id("js-highlight");
        WebDriver driver = mock(WebDriver.class,
                Mockito.withSettings().extraInterfaces(TakesScreenshot.class, JavascriptExecutor.class));
        when(((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES)).thenReturn(new byte[]{4, 5, 6});
        JavascriptExecutor js = (JavascriptExecutor) driver;

        WebElement styledElement = mock(WebElement.class);
        when(styledElement.getDomProperty("style")).thenReturn("color: blue;");
        List<Object> passAttachment = new ScreenshotManager().takeScreenshot(driver, locator, styledElement, "Assert", true);
        Assert.assertNotNull(passAttachment);
        Assert.assertFalse(passAttachment.isEmpty());
        verify(js).executeScript(contains("cssText"), eq(styledElement), contains("#46aad2"));
        verify(js).executeScript(contains("setAttribute('style'"), eq(styledElement), eq("color: blue;"));

        WebElement unstyledElement = mock(WebElement.class);
        when(unstyledElement.getDomProperty("style")).thenReturn("");
        List<Object> failAttachment = new ScreenshotManager().takeScreenshot(driver, locator, unstyledElement, "Assert", false);
        Assert.assertNotNull(failAttachment);
        Assert.assertFalse(failAttachment.isEmpty());
        verify(js).executeScript(contains("setAttribute('style'"), eq(unstyledElement), contains("#FF0000"));
        verify(js).executeScript(contains("setAttribute('style'"), eq(unstyledElement), eq(""));
    }

    @Test(description = "JavaScript highlight degrades gracefully when element goes stale before highlight or during reset")
    public void javascriptHighlightHandlesStaleBeforeAndAfterCapture() {
        SHAFT.Properties.visuals.set().screenshotParamsWhenToTakeAScreenshot("ValidationPointsOnly");
        SHAFT.Properties.visuals.set().screenshotParamsScreenshotType("VIEWPORT");
        SHAFT.Properties.visuals.set().screenshotParamsHighlightMethod("JavaScript");
        SHAFT.Properties.visuals.set().screenshotParamsHighlightElements(true);
        SHAFT.Properties.visuals.set().screenshotParamsWatermark(false);
        SHAFT.Properties.visuals.set().createAnimatedGif(false);

        By locator = By.id("js-stale");
        WebDriver driver = mock(WebDriver.class,
                Mockito.withSettings().extraInterfaces(TakesScreenshot.class, JavascriptExecutor.class));
        when(((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES)).thenReturn(new byte[]{7, 8, 9});
        JavascriptExecutor js = (JavascriptExecutor) driver;

        WebElement staleBefore = mock(WebElement.class);
        when(staleBefore.getDomProperty("style")).thenThrow(new StaleElementReferenceException("stale before"));
        List<Object> beforeAttachment = new ScreenshotManager().takeScreenshot(driver, locator, staleBefore, "Assert", true);
        Assert.assertNotNull(beforeAttachment);
        Assert.assertFalse(beforeAttachment.isEmpty());

        WebElement staleReset = mock(WebElement.class);
        when(staleReset.getDomProperty("style")).thenReturn("display: block;");
        doThrow(new StaleElementReferenceException("stale reset"))
                .when(js).executeScript(contains("setAttribute('style'"), eq(staleReset), eq("display: block;"));
        List<Object> afterAttachment = new ScreenshotManager().takeScreenshot(driver, locator, staleReset, "Assert", true);
        Assert.assertNotNull(afterAttachment);
        Assert.assertFalse(afterAttachment.isEmpty());
    }

    @Test(description = "JavaScript highlight resolves element lookup when preLocatedElement is null (1 match vs 0 matches)")
    public void javascriptHighlightLookupWithoutPreLocatedElement() {
        SHAFT.Properties.visuals.set().screenshotParamsWhenToTakeAScreenshot("ValidationPointsOnly");
        SHAFT.Properties.visuals.set().screenshotParamsScreenshotType("VIEWPORT");
        SHAFT.Properties.visuals.set().screenshotParamsHighlightMethod("JavaScript");
        SHAFT.Properties.visuals.set().screenshotParamsHighlightElements(true);
        SHAFT.Properties.visuals.set().screenshotParamsWatermark(false);
        SHAFT.Properties.visuals.set().createAnimatedGif(false);

        By locator = By.id("js-lookup");
        WebDriver driver = mock(WebDriver.class,
                Mockito.withSettings().extraInterfaces(TakesScreenshot.class, JavascriptExecutor.class));
        when(((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES)).thenReturn(new byte[]{1, 2, 3});
        WebElement found = mock(WebElement.class);
        when(found.getDomProperty("style")).thenReturn("opacity: 1;");

        try (MockedConstruction<ElementActionsHelper> helpers = Mockito.mockConstruction(ElementActionsHelper.class,
                (mock, context) -> when(mock.identifyUniqueElementIgnoringVisibility(driver, locator))
                        .thenReturn(
                                List.of(1, found, locator, "", "", "", "", new Rectangle(0, 0, 10, 10)),
                                Arrays.asList(0, null, locator, "", "", "", "", null)))) {
            ScreenshotManager manager = new ScreenshotManager();
            Assert.assertFalse(manager.takeScreenshot(driver, locator, "Assert", true).isEmpty());
            Assert.assertFalse(manager.takeScreenshot(driver, locator, "Assert", true).isEmpty());
            Assert.assertFalse(helpers.constructed().isEmpty());
        }
    }

    @Test(description = "ELEMENT capture falls back to viewport screenshot when preLocatedElement.getScreenshotAs throws stale")
    public void elementScreenshotFallsBackToViewportWhenStale() {
        SHAFT.Properties.visuals.set().screenshotParamsWhenToTakeAScreenshot("ValidationPointsOnly");
        SHAFT.Properties.visuals.set().screenshotParamsScreenshotType("ELEMENT");
        SHAFT.Properties.visuals.set().screenshotParamsHighlightMethod("AI");
        SHAFT.Properties.visuals.set().screenshotParamsHighlightElements(false);
        SHAFT.Properties.visuals.set().screenshotParamsWatermark(false);
        SHAFT.Properties.visuals.set().createAnimatedGif(false);

        By locator = By.id("el-stale");
        WebDriver driver = mock(WebDriver.class, Mockito.withSettings().extraInterfaces(TakesScreenshot.class));
        when(((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES)).thenReturn(new byte[]{9, 9, 9});
        WebElement staleElement = mock(WebElement.class);
        when(staleElement.getScreenshotAs(OutputType.BYTES)).thenThrow(new StaleElementReferenceException("detached"));

        List<Object> attachment = new ScreenshotManager().takeScreenshot(driver, locator, staleElement, "Assert", true);

        Assert.assertNotNull(attachment);
        Assert.assertFalse(attachment.isEmpty());
        verify((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES);
    }

    @Test(description = "validateElementExists handles multi-element match and NEGATIVE validation when absent")
    public void validateElementExistsMultiMatchAndNegativeAbsent() {
        configureMinimalReporting();
        By multiLocator = By.cssSelector(".item");
        WebDriver driver = mock(WebDriver.class, Mockito.withSettings().extraInterfaces(TakesScreenshot.class));
        WebElement el1 = mock(WebElement.class);
        WebElement el2 = mock(WebElement.class);
        when(driver.findElements(multiLocator)).thenReturn(List.of(el1, el2));
        ValidationsHelper helper = new ValidationsHelper(ValidationEnums.ValidationCategory.HARD_ASSERT);

        try (MockedConstruction<ScreenshotManager> screenshots = Mockito.mockConstruction(ScreenshotManager.class,
                (mock, context) -> when(mock.takeScreenshot(any(), any(), any(), anyString(), anyBoolean()))
                        .thenReturn(List.of()))) {
            helper.validateElementExists(driver, multiLocator, ValidationEnums.ValidationType.POSITIVE);
            verify(screenshots.constructed().getFirst()).takeScreenshot(eq(driver), eq(multiLocator), isNull(), eq("Assert"), eq(true));
        }

        By absentLocator = By.id("absent");
        when(driver.findElements(absentLocator)).thenReturn(List.of());
        when(driver.findElement(absentLocator)).thenThrow(new NoSuchElementException("absent"));
        try (MockedConstruction<ScreenshotManager> screenshots = Mockito.mockConstruction(ScreenshotManager.class,
                (mock, context) -> when(mock.takeScreenshot(any(), any(), any(), anyString(), anyBoolean()))
                        .thenReturn(List.of()))) {
            helper.validateElementExists(driver, absentLocator, ValidationEnums.ValidationType.NEGATIVE);
            verify(screenshots.constructed().getFirst()).takeScreenshot(eq(driver), isNull(), isNull(), eq("Assert"), eq(true));
        }
    }
}
