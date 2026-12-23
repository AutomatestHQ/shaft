package com.shaft.validation.internal.media;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java deterministic QC validator for OpenTimelineIO {@code .otio} JSON timelines
 * and forced-alignment word-caption manifests.
 *
 * <p>All duration parity comparisons use exact {@link BigInteger} rational cross-multiplication
 * ({@code num1 * den2 == num2 * den1}) so {@code 24}, {@code 30000/1001}, {@code 30}, and
 * {@code 60} fps timelines never suffer floating-point rounding drift.</p>
 */
public final class OtioTimelineQcValidator {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final int MAX_DECIMAL_SCALE = 1_000;
    private static final int MAX_SCAN_DEPTH = 64;
    private static final Set<String> ALLOWED_LICENSES = Set.of(
            "APACHE-2.0", "MIT", "BSD-2-CLAUSE", "BSD-3-CLAUSE");
    private static final List<String> BANNED_PROVENANCE_TOKENS = List.of(
            "CC-BY-NC", "AGPL", "GPL-3.0", "MMS-300M");

    private OtioTimelineQcValidator() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Exact rational number {@code numerator / denominator} with positive reduced denominator.
     *
     * @param numerator signed numerator
     * @param denominator positive denominator
     */
    public record ExactRational(BigInteger numerator, BigInteger denominator) {
        /**
         * Normalizes sign and reduces numerator and denominator by their GCD.
         */
        public ExactRational {
            if (denominator.signum() == 0) {
                throw new IllegalArgumentException("Rational denominator must not be zero");
            }
            if (denominator.signum() < 0) {
                numerator = numerator.negate();
                denominator = denominator.negate();
            }
            BigInteger gcd = numerator.gcd(denominator);
            if (!gcd.equals(BigInteger.ONE) && gcd.signum() > 0) {
                numerator = numerator.divide(gcd);
                denominator = denominator.divide(gcd);
            }
        }

        /** Zero rational constant. */
        public static final ExactRational ZERO = new ExactRational(BigInteger.ZERO, BigInteger.ONE);

        /**
         * Parses a decimal JSON value (for example {@code 29.97} or {@code "30000/1001"}) into an exact rational.
         *
         * @param node JSON scalar node
         * @return exact rational representation
         */
        public static ExactRational fromJson(JsonNode node) {
            if (node == null || node.isNull() || node.isMissingNode()) {
                return ZERO;
            }
            if (!node.isValueNode()) {
                throw new IllegalArgumentException("Expected scalar JSON number or string");
            }
            String raw = node.asText().trim();
            if (raw.length() > MAX_DECIMAL_SCALE * 2) {
                throw new IllegalArgumentException("Rational token exceeds length bound");
            }
            if (node.isString()) {
                int slash = raw.indexOf('/');
                if (slash > 0 && slash < raw.length() - 1) {
                    BigInteger num = new BigInteger(raw.substring(0, slash).trim());
                    BigInteger den = new BigInteger(raw.substring(slash + 1).trim());
                    return new ExactRational(num, den);
                }
                return fromDecimal(new BigDecimal(raw));
            }
            return fromDecimal(new BigDecimal(raw));
        }

        /**
         * Converts a {@link BigDecimal} into an exact reduced rational.
         *
         * @param value decimal value
         * @return exact rational representation
         */
        public static ExactRational fromDecimal(BigDecimal value) {
            int scale = value.scale();
            if (Math.abs((long) scale) > MAX_DECIMAL_SCALE) {
                throw new IllegalArgumentException("Rational decimal scale exceeds bound: " + scale);
            }
            if (scale <= 0) {
                return new ExactRational(value.toBigIntegerExact(), BigInteger.ONE);
            }
            BigInteger den = BigInteger.TEN.pow(scale);
            return new ExactRational(value.unscaledValue(), den);
        }

        /**
         * Adds two exact rationals without floating-point rounding.
         *
         * @param other addend
         * @return exact sum
         */
        public ExactRational add(ExactRational other) {
            BigInteger num = this.numerator.multiply(other.denominator)
                    .add(other.numerator.multiply(this.denominator));
            BigInteger den = this.denominator.multiply(other.denominator);
            return new ExactRational(num, den);
        }

        /**
         * Divides this rational by another non-zero rational.
         *
         * @param other divisor
         * @return exact quotient
         */
        public ExactRational divide(ExactRational other) {
            return new ExactRational(
                    this.numerator.multiply(other.denominator),
                    this.denominator.multiply(other.numerator));
        }

        /**
         * Compares exact equality via integer cross-multiplication.
         *
         * @param other value to compare
         * @return {@code true} when {@code num1 * den2 == num2 * den1}
         */
        public boolean equalsExact(ExactRational other) {
            return this.numerator.multiply(other.denominator)
                    .equals(other.numerator.multiply(this.denominator));
        }
    }

    /**
     * One forced-aligned word caption span in seconds.
     *
     * @param word word text
     * @param startSeconds inclusive start time in seconds
     * @param endSeconds exclusive end time in seconds
     */
    public record WordSpan(String word, ExactRational startSeconds, ExactRational endSeconds) {
    }

    /**
     * Deterministic validation outcome for an OTIO timeline and optional caption manifest.
     *
     * @param passed {@code true} when zero violations occurred
     * @param violations ordered list of concrete violations
     * @param videoDuration exact video track duration in seconds
     * @param audioDuration exact audio track duration in seconds
     * @param missingReferenceCount count of {@code MissingReference} nodes encountered
     */
    public record ValidationReport(
            boolean passed,
            List<String> violations,
            ExactRational videoDuration,
            ExactRational audioDuration,
            int missingReferenceCount) {
        /** Normalizes violation lists to immutable copies. */
        public ValidationReport {
            violations = violations == null ? List.of() : List.copyOf(violations);
        }
    }

    /**
     * Validates an OTIO JSON timeline string and optional CTC word-caption manifest JSON.
     *
     * @param otioJson OpenTimelineIO {@code Timeline.1} JSON document
     * @param captionManifestJson optional caption manifest with {@code aligner_model}, {@code license}, and {@code words}
     * @return structured validation report
     */
    public static ValidationReport validate(String otioJson, @Nullable String captionManifestJson) {
        List<String> violations = new ArrayList<>();
        if (otioJson == null || otioJson.isBlank()) {
            violations.add("otio_json is blank");
            return new ValidationReport(false, List.copyOf(violations), ExactRational.ZERO, ExactRational.ZERO, 0);
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(otioJson);
        } catch (RuntimeException ex) {
            violations.add("invalid otio_json: " + ex.getMessage());
            return new ValidationReport(false, List.copyOf(violations), ExactRational.ZERO, ExactRational.ZERO, 0);
        }
        if (!"Timeline.1".equals(root.path("OTIO_SCHEMA").asText())) {
            violations.add("expected OTIO_SCHEMA Timeline.1, got: " + root.path("OTIO_SCHEMA").asText());
        }
        int[] missingRefs = new int[] {0};
        scanMissingReferences(root, missingRefs, violations, 0);

        ExactRational videoTotal = sumTrackKindSeconds(root.path("tracks").path("children"), "Video", violations);
        ExactRational audioTotal = sumTrackKindSeconds(root.path("tracks").path("children"), "Audio", violations);
        if (hasTrackKind(root.path("tracks").path("children"), "Audio")
                && !videoTotal.equalsExact(audioTotal)) {
            violations.add("video/audio track duration mismatch: video="
                    + formatRational(videoTotal) + "s audio=" + formatRational(audioTotal) + "s");
        }

        if (captionManifestJson != null && !captionManifestJson.isBlank()) {
            validateCaptionManifest(captionManifestJson, violations);
        }
        return new ValidationReport(violations.isEmpty(), List.copyOf(violations),
                videoTotal, audioTotal, missingRefs[0]);
    }

    private static void scanMissingReferences(JsonNode node, int[] missingRefs, List<String> violations, int depth) {
        if (node == null || node.isNull()) {
            return;
        }
        if (depth > MAX_SCAN_DEPTH) {
            violations.add("OTIO nesting depth exceeds limit (" + MAX_SCAN_DEPTH + ")");
            return;
        }
        if (node.isObject()) {
            String schema = node.path("OTIO_SCHEMA").asText("");
            if (schema.startsWith("MissingReference")) {
                missingRefs[0]++;
                violations.add("MissingReference detected: " + node.path("name").asText("<unnamed>"));
            }
            Iterator<Map.Entry<String, JsonNode>> fields = node.properties().iterator();
            while (fields.hasNext()) {
                scanMissingReferences(fields.next().getValue(), missingRefs, violations, depth + 1);
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                scanMissingReferences(child, missingRefs, violations, depth + 1);
            }
        }
    }

    private static boolean hasTrackKind(JsonNode tracks, String kind) {
        if (!tracks.isArray()) {
            return false;
        }
        for (JsonNode track : tracks) {
            if (kind.equalsIgnoreCase(track.path("kind").asText(""))) {
                return true;
            }
        }
        return false;
    }

    private static ExactRational sumTrackKindSeconds(JsonNode tracks, String kind, List<String> violations) {
        if (!tracks.isArray()) {
            return ExactRational.ZERO;
        }
        ExactRational maxTrack = ExactRational.ZERO;
        for (JsonNode track : tracks) {
            if (kind.equalsIgnoreCase(track.path("kind").asText(""))) {
                ExactRational trackTotal = trackDurationSeconds(track, kind, violations);
                if (compareRationals(trackTotal, maxTrack) > 0) {
                    maxTrack = trackTotal;
                }
            }
        }
        return maxTrack;
    }

    private static ExactRational trackDurationSeconds(JsonNode track, String kind, List<String> violations) {
        ExactRational trackTotal = ExactRational.ZERO;
        for (JsonNode item : track.path("children")) {
            trackTotal = trackTotal.add(itemDurationSeconds(item, kind, violations));
        }
        return trackTotal;
    }

    private static ExactRational itemDurationSeconds(JsonNode item, String kind, List<String> violations) {
        JsonNode duration = item.path("source_range").path("duration");
        if (duration.isMissingNode() || duration.isNull()) {
            duration = item.path("available_range").path("duration");
        }
        if (duration.isMissingNode() || duration.isNull()) {
            return ExactRational.ZERO;
        }
        String name = item.path("name").asText("<unnamed>");
        try {
            ExactRational rate = ExactRational.fromJson(duration.path("rate"));
            if (rate.numerator().signum() <= 0) {
                violations.add("non-positive RationalTime rate in " + kind + " item: " + name);
                return ExactRational.ZERO;
            }
            ExactRational value = ExactRational.fromJson(duration.path("value"));
            if (value.numerator().signum() < 0) {
                violations.add("negative RationalTime duration in " + kind + " item: " + name);
                return ExactRational.ZERO;
            }
            return value.divide(rate);
        } catch (IllegalArgumentException | ArithmeticException ex) {
            violations.add("invalid RationalTime value in " + kind + " item: " + name);
            return ExactRational.ZERO;
        }
    }

    private static void validateCaptionManifest(String captionManifestJson, List<String> violations) {
        JsonNode manifest = parseCaptionManifest(captionManifestJson, violations);
        if (manifest == null) {
            return;
        }
        validateAlignerLicense(manifest, violations);
        JsonNode words = manifest.path("words");
        if (!words.isArray()) {
            return;
        }
        ExactRational prevEnd = null;
        int idx = 0;
        for (JsonNode entry : words) {
            prevEnd = validateWordEntry(entry, idx++, prevEnd, violations);
        }
    }

    private static @Nullable JsonNode parseCaptionManifest(String json, List<String> violations) {
        try {
            return MAPPER.readTree(json);
        } catch (RuntimeException ex) {
            violations.add("invalid caption_manifest_json: " + ex.getMessage());
            return null;
        }
    }

    private static void validateAlignerLicense(JsonNode manifest, List<String> violations) {
        String license = manifest.path("license").asText("").trim().toUpperCase(Locale.ROOT);
        String model = manifest.path("aligner_model").asText("").trim().toUpperCase(Locale.ROOT);
        if (license.isEmpty() || !ALLOWED_LICENSES.contains(license)) {
            violations.add("disallowed or missing aligner license: " + (license.isEmpty() ? "<missing>" : license));
        }
        for (String banned : BANNED_PROVENANCE_TOKENS) {
            if (license.contains(banned) || model.contains(banned)) {
                violations.add("banned aligner provenance token '" + banned + "' detected");
            }
        }
    }

    private static @Nullable ExactRational validateWordEntry(
            JsonNode entry, int idx, @Nullable ExactRational prevEnd, List<String> violations) {
        ExactRational start;
        ExactRational end;
        try {
            start = ExactRational.fromJson(entry.path("start"));
            end = ExactRational.fromJson(entry.path("end"));
        } catch (IllegalArgumentException | ArithmeticException ex) {
            violations.add("invalid word timestamp at index " + idx);
            return prevEnd;
        }
        String word = entry.path("word").asText("");
        boolean valid = true;
        if (start.numerator().signum() < 0) {
            violations.add("negative word start at index " + idx);
            valid = false;
        }
        if (compareRationals(end, start) <= 0) {
            violations.add("non-positive word span at index " + idx + ": " + word);
            valid = false;
        }
        if (prevEnd != null && compareRationals(start, prevEnd) < 0) {
            violations.add("overlapping or non-monotonic word span at index " + idx + ": " + word);
            valid = false;
        }
        return valid && (prevEnd == null || compareRationals(end, prevEnd) >= 0) ? end : prevEnd;
    }

    private static int compareRationals(ExactRational a, ExactRational b) {
        return a.numerator().multiply(b.denominator()).compareTo(b.numerator().multiply(a.denominator()));
    }

    private static String formatRational(ExactRational value) {
        return value.numerator() + "/" + value.denominator();
    }
}
