package testPackage.legacy;

import com.shaft.driver.SHAFT;
import com.shaft.properties.internal.Properties;
import com.shaft.validation.Validations;
import org.openqa.selenium.By;
import org.testng.annotations.AfterClass;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

@SuppressWarnings({"EqualsBetweenInconvertibleTypes", "ResultOfMethodCallIgnored"})
public class NewValidationHelperTests {
    private static final double SHORT_ELEMENT_IDENTIFICATION_TIMEOUT_SECONDS = 1.0;
    private static final String TEST_PAGE_URL =
            "data:text/html;charset=utf-8,<html><body><h1>Welcome to the-internet</h1><div></div></body></html>";
    private static final ThreadLocal<SHAFT.GUI.WebDriver> driver = new ThreadLocal<>();
    private static final ThreadLocal<Double> previousElementIdentificationTimeout = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> previousWaitForLazyLoading = new ThreadLocal<>();
    private static final Queue<SHAFT.GUI.WebDriver> driversToQuit = new ConcurrentLinkedQueue<>();

    @Test(expectedExceptions = AssertionError.class)
    public void forceFail() {
            Validations.assertThat().forceFail().perform();
    }

    @Test(expectedExceptions = AssertionError.class)
    public void forceFail2() {
            Validations.assertThat().forceFail().withCustomReportMessage("Custom Message").perform();
    }

    @Test
    public void f1() {
        String longString = "1dassssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssss1dassssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssss1dassssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssss1dassssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssss1dassssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssss1dassssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssssss";
        Validations.assertThat().object(longString).isEqualTo(longString).withCustomReportMessage("Checking valid user data").perform();
    }

    @Test(expectedExceptions = AssertionError.class)
    public void f2() {
            Validations.assertThat().number(2).equals(1);
    }

    @Test
    public void f3() {
        Validations.assertThat().number(2).doesNotEqual(1).perform();
    }

    @Test
    public void f3_1() {
        Validations.assertThat().object(null).equals(null);
    }

    @Test
    public void f4() {
        Validations.assertThat().object("123").contains("1").perform();
    }

    @Test
    public void f5() {
        Validations.assertThat().object(1).isNotNull().perform();
    }

    @Test(expectedExceptions = AssertionError.class)
    public void f6() {
            Validations.assertThat().object("NULL").isNull()
                    .withCustomReportMessage("Making sure that null string is not equal to null object").perform();
    }

    @Test(expectedExceptions = AssertionError.class)
    public void f6_1() {
            Validations.assertThat().object(null).isNotNull().perform();
    }

    @Test(expectedExceptions = AssertionError.class)
    public void f6_2() {
            Validations.assertThat().object("not null").isNull()
                    .withCustomReportMessage("Making sure that null string is not equal to null object").perform();
    }

    @Test
    public void f7() {
        Validations.assertThat().object(null).isNull();
    }

    @Test(groups = {"browserBasedTests"})
    public void f8() {
        driver.get().element().assertThat(By.tagName("h1")).exists().perform();
    }

    @Test(groups = {"browserBasedTests"}, expectedExceptions = AssertionError.class)
    public void f9() {
            driver.get().element().assertThat(By.tagName("h3")).exists().perform();
    }

    @Test(groups = {"browserBasedTests"})
    public void f10() {
        driver.get().element().assertThat(By.tagName("div")).exists().perform();
    }

    @Test(groups = {"browserBasedTests"})
    public void f11() {
        driver.get().element().assertThat(By.tagName("h3")).doesNotExist()
                .withCustomReportMessage("Checking that false tag doesn't exist").perform();
    }

    @Test(groups = {"browserBasedTests"}, expectedExceptions = AssertionError.class)
    public void f12() {
        driver.get().element().assertThat(By.tagName("h1")).doesNotExist().perform();
    }

    @Test(groups = {"browserBasedTests"}, expectedExceptions = AssertionError.class)
    public void f13() {
        driver.get().element().assertThat(By.tagName("div")).doesNotExist().perform();
    }

    @Test(groups = {"browserBasedTests"})
    public void f14() {
        driver.get().element().assertThat(By.tagName("h1")).text().isEqualTo("Welcome to the-internet")
                .withCustomReportMessage("Asserting that the header text is correct").perform();
    }

    @Test(groups = {"browserBasedTests"}, expectedExceptions = AssertionError.class)
    public void f15() {
            driver.get().element().assertThat(By.tagName("h1")).text().doesNotContain("Welcome").perform();
    }

    @Test(groups = {"browserBasedTests"}, expectedExceptions = RuntimeException.class)
    public void f16() {
        driver.get().element().assertThat(By.tagName("h3")).text().doesNotContain("Welcome").perform();
    }

    @Test(groups = {"browserBasedTests"})
    public void f17() {
        driver.get().element().assertThat(By.tagName("h1")).attribute("text2").doesNotContain("Welcome").perform();
    }

    @Test(groups = {"browserBasedTests"})
    public void f18() {
        driver.get().element().assertThat(By.tagName("h1")).attribute("text").doesNotContain("no").perform();
    }

    @Test(groups = {"browserBasedTests"})
    public void f20() {
        driver.get().element().assertThat(By.tagName("h1")).attribute("size").doesNotContain("a").perform();
    }

    @Test(groups = {"browserBasedTests"}, expectedExceptions = RuntimeException.class)
    public void f21() {
            driver.get().element().assertThat(By.tagName("h3")).attribute("text").contains("Welcome").perform();
    }

    @Test(groups = {"browserBasedTests"}, expectedExceptions = AssertionError.class)
    public void f22() {
            driver.get().element().assertThat(By.tagName("h1")).attribute("text").contains("yyy").perform();
    }

    @Test
    public void f23() {
        Validations.assertThat().number(1).isGreaterThanOrEquals(1).withCustomReportMessage("confirming that the actual is greater than or equal to the expected").perform();
    }

    @Test
    public void f24() {
        Validations.assertThat().number(10).isGreaterThanOrEquals(1).perform();
    }

    @Test
    public void f25() {
        Validations.assertThat().number(1).equals(1);
    }

    @Test
    public void f26() {
        Validations.assertThat().number(5).isGreaterThan(1).perform();
    }

    @Test
    public void f27() {
        Validations.assertThat().number(5).isLessThan(11).perform();
    }

    @Test
    public void f28() {
        Validations.assertThat().number(5).isLessThanOrEquals(11).perform();
    }

    @Test
    public void f29() {
        Validations.assertThat().number(11).isLessThanOrEquals(11).perform();
    }

    @Test(expectedExceptions = AssertionError.class)
    public void f30() {
        Validations.assertThat().number(11).isLessThanOrEquals(-9).perform();
    }

    @Test
    public void f31() {
        Validations.assertThat().object(true).isTrue().perform();
    }

    @Test
    public void f32() {
        Validations.assertThat().object(false).isFalse().perform();
    }

    @Test(expectedExceptions = AssertionError.class)
    public void f33() {
            Validations.assertThat().object(true).isFalse().perform();
    }

    @Test(expectedExceptions = AssertionError.class)
    public void f34() {
            Validations.assertThat().object(false).isTrue().perform();
    }

    @Test
    public void f35() {
        Validations.assertThat().file("", "pom.xml").exists().perform();
    }

    @Test(expectedExceptions = AssertionError.class)
    public void f37() {
            Validations.assertThat().file("", "pom.xml").doesNotExist().perform();
    }

    @BeforeMethod(onlyForGroups = {"browserBasedTests"})
    public void openBrowser() {
        previousElementIdentificationTimeout.set(SHAFT.Properties.timeouts.defaultElementIdentificationTimeout());
        previousWaitForLazyLoading.set(SHAFT.Properties.timeouts.waitForLazyLoading());
        SHAFT.Properties.timeouts.set()
                .defaultElementIdentificationTimeout(SHORT_ELEMENT_IDENTIFICATION_TIMEOUT_SECONDS)
                .waitForLazyLoading(false);
        if (driver.get() == null) {
            SHAFT.GUI.WebDriver webDriver = new SHAFT.GUI.WebDriver();
            driver.set(webDriver);
            driversToQuit.add(webDriver);
            webDriver.browser().navigateToURL(TEST_PAGE_URL);
        }
    }

    @AfterMethod(onlyForGroups = {"browserBasedTests"}, alwaysRun = true)
    public void restoreTimeouts() {
        try {
            Double prevTimeout = previousElementIdentificationTimeout.get();
            Boolean prevLazy = previousWaitForLazyLoading.get();
            if (prevTimeout != null) {
                SHAFT.Properties.timeouts.set().defaultElementIdentificationTimeout(prevTimeout);
            }
            if (prevLazy != null) {
                SHAFT.Properties.timeouts.set().waitForLazyLoading(prevLazy);
            }
        } finally {
            previousElementIdentificationTimeout.remove();
            previousWaitForLazyLoading.remove();
            Properties.clearForCurrentThread();
        }
    }

    @AfterClass(alwaysRun = true)
    public void closeBrowser() {
        RuntimeException firstFailure = null;
        try {
            SHAFT.GUI.WebDriver activeDriver;
            while ((activeDriver = driversToQuit.poll()) != null) {
                try {
                    activeDriver.quit();
                } catch (RuntimeException failure) {
                    if (firstFailure == null) {
                        firstFailure = failure;
                    } else {
                        firstFailure.addSuppressed(failure);
                    }
                }
            }
        } finally {
            driver.remove();
            previousElementIdentificationTimeout.remove();
            previousWaitForLazyLoading.remove();
            Properties.clearForCurrentThread();
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
    }
}

