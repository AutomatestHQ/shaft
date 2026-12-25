package com.shaft.validation.internal.media;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.Arrays;
import java.util.List;

public class CollageExplainerQcValidatorTest {
    @Test
    public void acceptsValidPlanAndAlignedLipSync() {
        List<CollageExplainerQcValidator.Beat> beats = List.of(
                new CollageExplainerQcValidator.Beat("a1", "A", 2.4, "push_in", false),
                new CollageExplainerQcValidator.Beat("c1", "C", 4.0, "static", true),
                new CollageExplainerQcValidator.Beat("h1", "Host", 3.0, "pull_out", false)
        );
        double[] signal = {0.0, 0.2, 0.9, 0.4, 0.0, 0.1, 0.8, 0.2};
        var res = CollageExplainerQcValidator.validate(beats, List.of("a1"), 30, 12, signal, signal, 40.0);
        Assert.assertTrue(res.ok(), res.violations().toString());
        Assert.assertEquals(res.estimatedLagMs(), 0.0, 1e-6);

        // Also verify integer divisor master/posterize FPS and null lip-sync series
        var noSync = CollageExplainerQcValidator.validate(beats, List.of("a1"), 24, 12, null, null, 40.0);
        Assert.assertTrue(noSync.ok(), noSync.violations().toString());
    }

    @Test
    public void flagsDroppedARollHookCameraRepeatAndLipSyncLag() {
        List<CollageExplainerQcValidator.Beat> beats = List.of(
                new CollageExplainerQcValidator.Beat("a1", "A", 4.2, "push_in", false),
                new CollageExplainerQcValidator.Beat("c1", "C", 3.0, "push_in", false)
        );
        double[] audio = {0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0};
        double[] mouth = {0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0};
        var res = CollageExplainerQcValidator.validate(beats, List.of("a1", "a2"), 30, 12, mouth, audio, 40.0);
        Assert.assertFalse(res.ok());
        Assert.assertTrue(res.violations().stream().anyMatch(v -> v.startsWith("beat1_hook_out_of_bounds")));
        Assert.assertTrue(res.violations().stream().anyMatch(v -> v.startsWith("adjacent_camera_repeat")));
        Assert.assertTrue(res.violations().stream().anyMatch(v -> v.startsWith("croll_missing_anchor_freeze")));
        Assert.assertTrue(res.violations().contains("dropped_aroll_beat:a2"));
        Assert.assertTrue(res.violations().stream().anyMatch(v -> v.startsWith("lip_sync_lag_exceeded")));
    }

    @Test
    @SuppressWarnings("NullAway")
    public void handlesEmptyBeatsInvalidFpsNullEntriesAndDegenerateSignals() {
        var empty = CollageExplainerQcValidator.validate(List.of(), List.of(), 30, 12, null, null, 40.0);
        Assert.assertFalse(empty.ok());
        Assert.assertTrue(empty.violations().contains("empty_beats"));

        List<CollageExplainerQcValidator.Beat> withNullAndBlankCam = Arrays.asList(
                null,
                new CollageExplainerQcValidator.Beat("a1", "A", 1.5, " ", false),
                null
        );
        var nullRes = CollageExplainerQcValidator.validate(withNullAndBlankCam, List.of(), 24, 10, null, null, 40.0);
        Assert.assertFalse(nullRes.ok());
        Assert.assertTrue(nullRes.violations().contains("null_beat:0"));
        Assert.assertTrue(nullRes.violations().contains("null_beat:2"));
        Assert.assertTrue(nullRes.violations().contains("non_integer_frame_hold:24/10"));

        var badFps = CollageExplainerQcValidator.validate(
                List.of(new CollageExplainerQcValidator.Beat("a1", "A", -1.0, null, false)),
                List.of(), 24, 30, null, null, 40.0);
        Assert.assertTrue(badFps.violations().stream().anyMatch(v -> v.startsWith("beat1_hook_out_of_bounds")));
        Assert.assertTrue(badFps.violations().contains("invalid_posterize_fps:24/30"));

        // Degenerate / non-finite lip-sync signals return 0.0 safely
        Assert.assertEquals(CollageExplainerQcValidator.estimateNormalizedLagMs(null, new double[] {1, 2, 3}, 40.0), 0.0);
        Assert.assertEquals(CollageExplainerQcValidator.estimateNormalizedLagMs(new double[] {1, 2}, new double[] {1, 2}, 40.0), 0.0);
        Assert.assertEquals(CollageExplainerQcValidator.estimateNormalizedLagMs(new double[] {1, 2, 3}, new double[] {1, 2, 3}, 0.0), 0.0);
        Assert.assertEquals(CollageExplainerQcValidator.estimateNormalizedLagMs(new double[] {1, Double.NaN, 3}, new double[] {1, 2, 3}, 40.0), 0.0);
        Assert.assertEquals(CollageExplainerQcValidator.estimateNormalizedLagMs(new double[] {5, 5, 5, 5}, new double[] {5, 5, 5, 5}, 40.0), 0.0);

        // QcResult defensive copy on null violations
        var normalized = new CollageExplainerQcValidator.QcResult(true, null, 0.0);
        Assert.assertTrue(normalized.violations().isEmpty());

        // Non-positive/non-finite durations on beat i >= 1 and invalid non-null lip-sync series
        List<CollageExplainerQcValidator.Beat> badDurations = List.of(
                new CollageExplainerQcValidator.Beat("a1", "A", 2.0, "push_in", false),
                new CollageExplainerQcValidator.Beat("c1", "C", 0.0, "static", true),
                new CollageExplainerQcValidator.Beat("h1", "Host", Double.NaN, "pull_out", false));
        var badDurRes = CollageExplainerQcValidator.validate(
                badDurations, List.of("a1"), 30, 12, new double[] {1.0, 2.0}, new double[] {1.0, 2.0, 3.0}, 40.0);
        Assert.assertFalse(badDurRes.ok());
        Assert.assertTrue(badDurRes.violations().contains("invalid_beat_duration:1"));
        Assert.assertTrue(badDurRes.violations().contains("invalid_beat_duration:2"));
        Assert.assertTrue(badDurRes.violations().contains("invalid_lip_sync_series"));

        var halfNullSync = CollageExplainerQcValidator.validate(
                List.of(new CollageExplainerQcValidator.Beat("a1", "A", 2.0, "push_in", false)),
                List.of("a1"), 30, 12, new double[] {0.0, 1.0, 0.0}, null, 40.0);
        Assert.assertTrue(halfNullSync.violations().contains("invalid_lip_sync_series"));
    }
}
