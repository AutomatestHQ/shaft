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

    @Test
    public void coversMalformedTimelinesAvailableRangeAndExactRationalEdgeCases() {
        Assert.assertFalse(OtioTimelineQcValidator.validate(" ", null).passed());
        Assert.assertFalse(OtioTimelineQcValidator.validate("{not-json", null).passed());
        Assert.assertFalse(OtioTimelineQcValidator.validate("{\"OTIO_SCHEMA\":\"Wrong.1\"}", null).passed());

        String edgeOtio = """
                {
                  "OTIO_SCHEMA": "Timeline.1",
                  "tracks": {
                    "OTIO_SCHEMA": "Stack.1",
                    "children": [
                      {
                        "OTIO_SCHEMA": "Track.1",
                        "kind": "Video",
                        "children": [
                          {"name": "avail", "available_range": {"duration": {"value": 10, "rate": 10}}},
                          {"name": "missing-dur"},
                          {"name": "zero-rate", "source_range": {"duration": {"value": 5, "rate": 0}}},
                          {"name": "neg-dur", "source_range": {"duration": {"value": -1, "rate": 10}}},
                          {"name": "bad-num", "source_range": {"duration": {"value": "abc", "rate": 10}}}
                        ]
                      }
                    ]
                  }
                }
                """;
        OtioTimelineQcValidator.ValidationReport r1 = OtioTimelineQcValidator.validate(edgeOtio, "{bad");
        Assert.assertFalse(r1.passed());
        Assert.assertTrue(r1.violations().stream().anyMatch(v -> v.contains("non-positive RationalTime rate")));
        Assert.assertTrue(r1.violations().stream().anyMatch(v -> v.contains("negative RationalTime duration")));
        Assert.assertTrue(r1.violations().stream().anyMatch(v -> v.contains("invalid RationalTime value")));
        Assert.assertTrue(r1.violations().stream().anyMatch(v -> v.contains("invalid caption_manifest_json")));

        OtioTimelineQcValidator.ValidationReport r2 = OtioTimelineQcValidator.validate(edgeOtio,
                "{\"license\":\"MIT\",\"words\":[{\"word\":\"x\",\"start\":\"bad\",\"end\":\"1\"},{\"word\":\"y\",\"start\":\"-0.5\",\"end\":\"0.2\"}]}");
        Assert.assertTrue(r2.violations().stream().anyMatch(v -> v.contains("invalid word timestamp")));
        Assert.assertTrue(r2.violations().stream().anyMatch(v -> v.contains("negative word start")));
        Assert.assertTrue(OtioTimelineQcValidator.validate(edgeOtio, "{\"license\":\"Apache-2.0\"}").passed() == false);

        OtioTimelineQcValidator.ExactRational neg = new OtioTimelineQcValidator.ExactRational(
                BigInteger.valueOf(2), BigInteger.valueOf(-4));
        Assert.assertEquals(neg.numerator(), BigInteger.valueOf(-1));
        Assert.assertEquals(neg.denominator(), BigInteger.valueOf(2));
        Assert.expectThrows(IllegalArgumentException.class,
                () -> new OtioTimelineQcValidator.ExactRational(BigInteger.ONE, BigInteger.ZERO));
        Assert.assertEquals(OtioTimelineQcValidator.ExactRational.fromJson(null), OtioTimelineQcValidator.ExactRational.ZERO);
        Assert.assertTrue(OtioTimelineQcValidator.validate(
                "{\"OTIO_SCHEMA\":\"Timeline.1\",\"tracks\":{\"children\":\"not-array\"}}", "{\"license\":\"MIT\",\"words\":{}}").passed());
        Assert.assertTrue(OtioTimelineQcValidator.validate(
                "{\"OTIO_SCHEMA\":\"Timeline.1\",\"tracks\":{\"children\":[{\"kind\":\"Video\",\"children\":["
                        + "{\"source_range\":{\"duration\":{\"value\":\"1.5\",\"rate\":\"1\"}}},"
                        + "{\"source_range\":{\"duration\":{\"value\":\"30\",\"rate\":\"60\"}}}]}]}}",
                "{\"license\":\"BSD-3-Clause\",\"words\":{}}").passed());
        Assert.assertFalse(OtioTimelineQcValidator.validate(null, null).passed());
        Assert.assertFalse(OtioTimelineQcValidator.validate("  ", "").passed());
        Assert.assertFalse(OtioTimelineQcValidator.validate(
                "{\"OTIO_SCHEMA\":\"Timeline.1\",\"tracks\":{\"children\":["
                        + "{\"kind\":\"Video\",\"children\":[{\"source_range\":{\"duration\":{\"value\":1,\"rate\":1}}}]},"
                        + "{\"kind\":\"Video\",\"children\":[{\"source_range\":{\"duration\":{\"value\":3,\"rate\":1}}}]}"
                        + "]}}",
                "{\"license\":\"\",\"words\":[]}").passed());
        Assert.assertEquals(new OtioTimelineQcValidator.ValidationReport(
                true, null, OtioTimelineQcValidator.ExactRational.ZERO, OtioTimelineQcValidator.ExactRational.ZERO, 0).violations(),
                java.util.List.of());
        var ws = new OtioTimelineQcValidator.WordSpan("hi",
                OtioTimelineQcValidator.ExactRational.ZERO,
                new OtioTimelineQcValidator.ExactRational(BigInteger.ONE, BigInteger.ONE));
        Assert.assertEquals(ws.word(), "hi");
        Assert.expectThrows(NumberFormatException.class,
                () -> OtioTimelineQcValidator.ExactRational.fromJson(
                        tools.jackson.databind.json.JsonMapper.builder().build().readTree("\"/5\"")));
        Assert.expectThrows(NumberFormatException.class,
                () -> OtioTimelineQcValidator.ExactRational.fromJson(
                        tools.jackson.databind.json.JsonMapper.builder().build().readTree("\"5/\"")));
        Assert.assertTrue(OtioTimelineQcValidator.validate(
                "{\"OTIO_SCHEMA\":\"Timeline.1\",\"tracks\":{\"children\":[null,"
                        + "{\"kind\":\"Video\",\"children\":[{\"source_range\":{\"duration\":{\"value\":3,\"rate\":1}}}]},"
                        + "{\"kind\":\"Video\",\"children\":[{\"source_range\":{\"duration\":{\"value\":1,\"rate\":1}}}]}"
                        + "]}}",
                "   ").passed());
        Assert.assertEquals(new OtioTimelineQcValidator.ExactRational(BigInteger.ZERO, BigInteger.ONE),
                OtioTimelineQcValidator.ExactRational.ZERO);

        // Security review regressions: bounded scale, zero denominator, depth limit, monotonic prevEnd.
        Assert.assertFalse(OtioTimelineQcValidator.validate(
                "{\"OTIO_SCHEMA\":\"Timeline.1\",\"tracks\":{\"children\":[{\"kind\":\"Video\",\"children\":["
                        + "{\"source_range\":{\"duration\":{\"value\":\"1e5000\",\"rate\":1}}},"
                        + "{\"source_range\":{\"duration\":{\"value\":\"1/0\",\"rate\":1}}}"
                        + "]}]}}",
                null).passed());
        String deep = "{\"OTIO_SCHEMA\":\"Timeline.1\",\"extra\":" + "{\"n\":".repeat(70) + "{}" + "}".repeat(70) + "}";
        Assert.assertFalse(OtioTimelineQcValidator.validate(deep, null).passed());
        var monotonic = OtioTimelineQcValidator.validate(
                "{\"OTIO_SCHEMA\":\"Timeline.1\",\"tracks\":{\"children\":[]}}",
                "{\"license\":\"MIT\",\"words\":["
                        + "{\"word\":\"a\",\"start\":\"0\",\"end\":\"5\"},"
                        + "{\"word\":\"b\",\"start\":\"1\",\"end\":\"2\"},"
                        + "{\"word\":\"c\",\"start\":\"3\",\"end\":\"4\"}]}");
        Assert.assertTrue(monotonic.violations().stream().filter(v -> v.contains("overlapping")).count() >= 2);
        Assert.assertFalse(OtioTimelineQcValidator.validate(
                "{\"OTIO_SCHEMA\":\"Timeline.1\",\"tracks\":{\"children\":[{\"kind\":\"Video\",\"children\":["
                        + "{\"source_range\":{\"duration\":{\"value\":{\"obj\":1},\"rate\":1}}},"
                        + "{\"source_range\":{\"duration\":{\"value\":\"" + "9".repeat(2_100) + "\",\"rate\":1}}}"
                        + "]}]}}",
                null).passed());
    }
}
