package com.shaft.tools.io.internal;

import io.qameta.allure.Allure;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * D12: Allure attachment helpers must stay silent when a background thread has no
 * bound Allure test or fixture lifecycle.
 *
 * <p>Allure 3 stores lifecycle in an {@link InheritableThreadLocal}, so the worker
 * clears inherited keys before attaching. SHAFT's console appender is INFO-threshold,
 * so this test listens on the AllureLifecycle Log4j logger at WARN.
 */
public class AllureAttachmentsUnboundLifecycleUnitTest {

    @Test
    public void backgroundThreadWithoutAllureLifecycleDoesNotWarnOnAttachment() throws Exception {
        List<String> messages = new CopyOnWriteArrayList<>();
        Logger logger = (Logger) LogManager.getLogger("io.qameta.allure.AllureLifecycle");
        AbstractAppender appender = new AbstractAppender(
                "d12-allure-lifecycle", null, null, false, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                if (event != null && event.getMessage() != null) {
                    messages.add(event.getMessage().getFormattedMessage());
                }
            }
        };
        appender.start();
        Level previousLevel = logger.getLevel();
        logger.addAppender(appender);
        logger.setLevel(Level.WARN);
        AtomicReference<Throwable> workerError = new AtomicReference<>();
        AtomicReference<Boolean> unbound = new AtomicReference<>();
        try {
            Thread worker = new Thread(() -> {
                try {
                    Allure.getLifecycle().clearCurrent();
                    unbound.set(Allure.getLifecycle().getCurrentExecutableKey().isEmpty()
                            && Allure.getLifecycle().getCurrentRootKey().isEmpty());
                    AllureAttachments.add("dashboard-route", "text/plain", "background attachment");
                    AllureAttachments.add("dashboard-bytes", "text/plain", new byte[] {1, 2, 3}, ".txt");
                    java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
                    java.io.InputStream trackable = new java.io.ByteArrayInputStream(new byte[] {1}) {
                        @Override
                        public void close() throws java.io.IOException {
                            closed.set(true);
                            super.close();
                        }
                    };
                    AllureAttachments.add("dashboard-stream", "text/plain", trackable, ".txt");
                    Assert.assertTrue(closed.get(), "unbound attachment must close caller stream");
                } catch (Throwable t) {
                    workerError.set(t);
                }
            }, "d12-unbound-allure-attachment");
            worker.start();
            worker.join(5000);
            Assert.assertFalse(worker.isAlive(), "attachment worker must finish");
            Assert.assertNull(workerError.get(), String.valueOf(workerError.get()));
            Assert.assertEquals(unbound.get(), Boolean.TRUE,
                    "worker must run without Allure executable or root keys");
        } finally {
            logger.removeAppender(appender);
            logger.setLevel(previousLevel);
            appender.stop();
        }

        String combined = String.join("\n", messages);
        Assert.assertFalse(combined.contains("Could not add attachment"), combined);
        Assert.assertFalse(combined.contains("no test or fixture running"), combined);
    }
}
