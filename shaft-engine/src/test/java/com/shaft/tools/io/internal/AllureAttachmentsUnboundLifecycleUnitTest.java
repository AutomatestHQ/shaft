package com.shaft.tools.io.internal;

import io.qameta.allure.Allure;
import io.qameta.allure.AllureExternalKey;
import io.qameta.allure.AllureLifecycle;
import io.qameta.allure.AllureResultsWriteException;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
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
                    AtomicBoolean closed = new AtomicBoolean();
                    InputStream trackable = new ByteArrayInputStream(new byte[] {1}) {
                        @Override
                        public void close() throws IOException {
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

    @Test
    public void closeQuietlyHandlesNullThrowingStreamAndWriteFailure() {
        AllureLifecycle mockLifecycle = Mockito.mock(AllureLifecycle.class);
        try (MockedStatic<Allure> allureMock = Mockito.mockStatic(Allure.class)) {
            allureMock.when(Allure::getLifecycle).thenReturn(mockLifecycle);
            Mockito.when(mockLifecycle.getCurrentExecutableKey()).thenReturn(Optional.empty());
            Mockito.when(mockLifecycle.getCurrentRootKey()).thenReturn(Optional.empty());

            AllureAttachments.add("null-stream", "text/plain", (InputStream) null, ".txt");
            InputStream throwingStream = new ByteArrayInputStream(new byte[]{1}) {
                @Override
                public void close() throws IOException {
                    throw new IOException("close failure");
                }
            };
            AllureAttachments.add("throwing-stream", "text/plain", throwingStream, ".txt");

            Mockito.when(mockLifecycle.getCurrentExecutableKey())
                    .thenReturn(Optional.of(AllureExternalKey.random(AllureAttachmentsUnboundLifecycleUnitTest.class)));
            Mockito.doThrow(new AllureResultsWriteException("disk full", new IOException("io")))
                    .when(mockLifecycle)
                    .addAttachment(Mockito.anyString(), Mockito.anyString(), Mockito.any(), Mockito.any());
            AtomicBoolean closedOnWriteError = new AtomicBoolean();
            InputStream trackable = new ByteArrayInputStream(new byte[]{1}) {
                @Override
                public void close() throws IOException {
                    closedOnWriteError.set(true);
                    super.close();
                }
            };
            AllureAttachments.add("fail-write", "text/plain", trackable, ".txt");
            Assert.assertTrue(closedOnWriteError.get(), "write failure must close caller stream");
        }
    }
}
