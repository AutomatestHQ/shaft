package com.shaft.validation.internal.media;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.math.BigInteger;

public class OtioTimelineQcValidatorTest {
    @Test
    public void acceptsExactRationalParityAcrossNtscAnd60Fps() {
        String otio = """
                {
                  "OTIO_SCHEMA": "Timeline.1",
                  "tracks": {
                    "OTIO_SCHEMA": "Stack.1",
                    "children": [
                      {
                        "OTIO_SCHEMA": "Track.1",
                        "kind": "Video",
                        "children": [
                          {
                            "OTIO_SCHEMA": "Clip.2",
                            "name": "v1",
                            "media_reference": {"OTIO_SCHEMA": "ExternalReference.1", "target_url": "file:///v1.mp4"},
                            "source_range": {
                              "OTIO_SCHEMA": "TimeRange.1",
                              "duration": {"OTIO_SCHEMA": "RationalTime.1", "value": 30000, "rate": "30000/1001"}
                            }
                          }
                        ]
                      },
                      {
                        "OTIO_SCHEMA": "Track.1",
                        "kind": "Audio",
                        "children": [
                          {
                            "OTIO_SCHEMA": "Clip.2",
                            "name": "a1",
                            "media_reference": {"OTIO_SCHEMA": "ExternalReference.1", "target_url": "file:///a1.wav"},
                            "source_range": {
                              "OTIO_SCHEMA": "TimeRange.1",
                              "duration": {"OTIO_SCHEMA": "RationalTime.1", "value": 60060, "rate": 60}
                            }
                          }
                        ]
                      }
                    ]
                  }
                }
                """;
        String captions = """
                {
                  "aligner_model": "jonatasgrosman/wav2vec2-large-xlsr-53-arabic",
                  "license": "Apache-2.0",
                  "words": [
                    {"word": "hello", "start": "0.0", "end": "0.5"},
                    {"word": "world", "start": "0.5", "end": "1.2"}
                  ]
                }
                """;
        OtioTimelineQcValidator.ValidationReport report = OtioTimelineQcValidator.validate(otio, captions);
        Assert.assertTrue(report.passed(), "unexpected violations: " + report.violations());
        Assert.assertEquals(report.missingReferenceCount(), 0);
        Assert.assertEquals(report.videoDuration().numerator(), BigInteger.valueOf(1001));
        Assert.assertEquals(report.videoDuration().denominator(), BigInteger.ONE);
    }

    @Test
    public void rejectsMissingReferenceTrackMismatchOverlapsAndNonCommercialAligner() {
        String otio = """
                {
                  "OTIO_SCHEMA": "Timeline.1",
                  "tracks": {
                    "OTIO_SCHEMA": "Stack.1",
                    "children": [
                      {
                        "OTIO_SCHEMA": "Track.1",
                        "kind": "Video",
                        "children": [
                          {
                            "OTIO_SCHEMA": "Clip.2",
                            "name": "broken",
                            "media_reference": {"OTIO_SCHEMA": "MissingReference.1", "name": "lost.mp4"},
                            "source_range": {
                              "duration": {"value": 30, "rate": 30}
                            }
                          }
                        ]
                      },
                      {
                        "OTIO_SCHEMA": "Track.1",
                        "kind": "Audio",
                        "children": [
                          {
                            "OTIO_SCHEMA": "Clip.2",
                            "name": "short-audio",
                            "source_range": {
                              "duration": {"value": 29, "rate": 30}
                            }
                          }
                        ]
                      }
                    ]
                  }
                }
                """;
        String badCaptions = """
                {
                  "aligner_model": "MahmoudAshraf/mms-300m-1130-forced-aligner",
                  "license": "CC-BY-NC-4.0",
                  "words": [
                    {"word": "a", "start": "0.0", "end": "0.6"},
                    {"word": "b", "start": "0.5", "end": "0.9"},
                    {"word": "c", "start": "1.2", "end": "1.1"}
                  ]
                }
                """;
        OtioTimelineQcValidator.ValidationReport report = OtioTimelineQcValidator.validate(otio, badCaptions);
        Assert.assertFalse(report.passed());
        Assert.assertEquals(report.missingReferenceCount(), 1);
        Assert.assertTrue(report.violations().stream().anyMatch(v -> v.contains("MissingReference")));
        Assert.assertTrue(report.violations().stream().anyMatch(v -> v.contains("duration mismatch")));
        Assert.assertTrue(report.violations().stream().anyMatch(v -> v.contains("disallowed or missing aligner license")));
        Assert.assertTrue(report.violations().stream().anyMatch(v -> v.contains("MMS-300M")));
        Assert.assertTrue(report.violations().stream().anyMatch(v -> v.contains("overlapping")));
        Assert.assertTrue(report.violations().stream().anyMatch(v -> v.contains("non-positive word span")));
    }
}
