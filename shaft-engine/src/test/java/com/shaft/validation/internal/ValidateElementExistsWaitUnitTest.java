package com.shaft.validation.internal;

import com.shaft.driver.SHAFT;
import com.shaft.gui.element.ElementActions;
import com.shaft.gui.internal.image.ScreenshotManager;
import com.shaft.properties.internal.Properties;
import com.shaft.tools.io.internal.ProgressBarLogger;
import com.shaft.validation.ValidationEnums;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;
import org.openqa.selenium.By;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.Rectangle;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.testng.Assert;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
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
        when(staleElement.getRect()).thenThrow(new org.openqa.selenium.StaleElementReferenceException("detached"));

        List<Object> attachment = new ScreenshotManager().takeScreenshot(driver, locator, staleElement, "Assert", true);

        Assert.assertNotNull(attachment);
        Assert.assertFalse(attachment.isEmpty());
        verify(driver, never()).findElements(any());
    }
}
