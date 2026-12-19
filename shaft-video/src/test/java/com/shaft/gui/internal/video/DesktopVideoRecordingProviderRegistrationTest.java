package com.shaft.gui.internal.video;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

public class DesktopVideoRecordingProviderRegistrationTest {
    @TempDir
    Path temp;

    @AfterEach
    public void tearDown() {
        DesktopVideoRecordingProviderRegistry.resetProviderForTesting();
    }

    @Test
    public void serviceLoaderFindsAutomationRemarksProvider() {
        assertEquals(AutomationRemarksDesktopVideoRecordingProvider.class,
                DesktopVideoRecordingProviderRegistry.findProvider().orElseThrow().getClass());
    }

    @Test
    public void idleProviderShouldNotStopOrReportRecording() {
        AutomationRemarksDesktopVideoRecordingProvider provider = new AutomationRemarksDesktopVideoRecordingProvider();

        assertFalse(provider.isRecording());
        assertNull(provider.stopRecording(true, "idle"));
    }

    @Test
    public void encodeRecordingShouldReturnMp4TargetWhenEncoderCannotReadSource() {
        AutomationRemarksDesktopVideoRecordingProvider provider = new AutomationRemarksDesktopVideoRecordingProvider();

        File target = provider.encodeRecording(temp.resolve("missing.avi").toString());

        assertEquals("missing.mp4", target.getName());
    }

    @Test
    public void encodeRecordingShouldReplaceOnlyTrailingAviExtension() {
        AutomationRemarksDesktopVideoRecordingProvider provider = new AutomationRemarksDesktopVideoRecordingProvider();

        Path nested = temp.resolve("david").resolve("navigation.avi");
        File target = provider.encodeRecording(nested.toString());

        assertEquals(temp.resolve("david").resolve("navigation.mp4").toFile(), target);
        assertEquals(temp.resolve("clip.mp4").toFile(),
                provider.encodeRecording(temp.resolve("clip.AVI").toString()));
        assertEquals(temp.resolve("already.mp4").toFile(),
                provider.encodeRecording(temp.resolve("already.mp4").toString()));
        assertEquals(temp.resolve("raw.mp4").toFile(),
                provider.encodeRecording(temp.resolve("raw").toString()));
    }
}
