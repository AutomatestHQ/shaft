package com.shaft.mcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Wave CMG-SHF-E1: Pure JDK 17 grammar-constrained SHAFT/Playwright Fluent-DSL and locator oracle. */
public final class MicroGenDslAndLocatorOracle {

    /** Exclusive upper bound on cartridge file size in bytes (1 MiB). */
    public static final int MAX_CARTRIDGE_BYTES = 1_048_576;

    /** Sentinel returned when a DOM candidate is ambiguous or entropy inputs are invalid. */
    public static final String ABSTAIN_AMBIGUOUS_DOM = "ABSTAIN_AMBIGUOUS_DOM";

    private MicroGenDslAndLocatorOracle() {
    }

    /**
     * Verifies that {@code path} is a regular non-symlink file strictly between {@code 1} and {@code MAX_CARTRIDGE_BYTES - 1} bytes.
     *
     * @param path cartridge path to inspect without following symbolic links
     * @return verified cartridge size in bytes
     * @throws IOException if reading file attributes or size fails
     * @throws IllegalArgumentException if the file is a symlink, not a regular file, empty, or oversized
     */
    public static long verifyCartridgeNoFollow(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException ex) {
            throw new IllegalArgumentException("Cartridge must be a regular non-symlink file", ex);
        }
        if (!attrs.isRegularFile()) {
            throw new IllegalArgumentException("Cartridge must be a regular non-symlink file");
        }
        long size = attrs.size();
        if (size <= 0L || size >= MAX_CARTRIDGE_BYTES) {
            throw new IllegalArgumentException("Cartridge size out of bounds (1..1048575 B)");
        }
        return size;
    }

    /**
     * Computes Shannon entropy in bits for a discrete probability vector.
     * Non-finite, negative, or greater-than-one probabilities fail closed with {@link IllegalArgumentException}.
     *
     * @param probs finite probability entries in {@code [0.0, 1.0]}
     * @return entropy in bits
     * @throws IllegalArgumentException if any entry is outside {@code [0.0, 1.0]} or non-finite
     */
    public static double shannonEntropyBits(double[] probs) {
        Objects.requireNonNull(probs, "probs");
        double h = 0.0;
        for (double p : probs) {
            if (!Double.isFinite(p) || p < 0.0 || p > 1.0) {
                throw new IllegalArgumentException("Probabilities must be finite and within [0.0, 1.0]");
            }
            if (p > 1e-12) {
                h -= p * (Math.log(p) / Math.log(2.0));
            }
        }
        return h;
    }

    /**
     * Synthesizes a constrained locator string preferring accessible role/name, then CSS, then XPath.
     * Fails closed to {@link #ABSTAIN_AMBIGUOUS_DOM} when entropy exceeds threshold or either input is non-finite.
     *
     * @param domNode map of candidate DOM attributes ({@code role}, {@code name}, {@code css}, {@code xpath})
     * @param pointerKey provenance pointer tag appended as a comment
     * @param entropyBits measured selection entropy in bits
     * @param tauBits maximum permitted entropy threshold in bits
     * @return constrained locator expression or {@link #ABSTAIN_AMBIGUOUS_DOM}
     */
    public static String synthesizeLocator(
            Map<String, String> domNode, String pointerKey, double entropyBits, double tauBits) {
        Objects.requireNonNull(domNode, "domNode");
        Objects.requireNonNull(pointerKey, "pointerKey");
        if (!Double.isFinite(entropyBits) || !Double.isFinite(tauBits) || entropyBits > tauBits) {
            return ABSTAIN_AMBIGUOUS_DOM;
        }
        String role = nonNullValue(domNode, "role");
        String name = nonNullValue(domNode, "name");
        if (!role.isEmpty() && !name.isEmpty()) {
            return "role=" + role + "[name='" + sanitize(name) + "'] // " + pointerKey;
        }
        String css = nonNullValue(domNode, "css");
        if (!css.isEmpty()) {
            return "css=" + sanitize(css) + " // " + pointerKey;
        }
        String xpath = nonNullValue(domNode, "xpath");
        if (!xpath.isEmpty()) {
            return "xpath=" + sanitize(xpath) + " // " + pointerKey;
        }
        return ABSTAIN_AMBIGUOUS_DOM;
    }

    /**
     * Synthesizes a Playwright or SHAFT fluent action step for a validated locator.
     *
     * @param engine target engine name ({@code "playwright"} or SHAFT fallback), may be {@code null}
     * @param action fluent action method name
     * @param locator synthesized locator string or {@link #ABSTAIN_AMBIGUOUS_DOM}
     * @return fluent DSL step expression or {@link #ABSTAIN_AMBIGUOUS_DOM}
     */
    public static String synthesizeFluentStep(@Nullable String engine, String action, String locator) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(locator, "locator");
        if (ABSTAIN_AMBIGUOUS_DOM.equals(locator)) {
            return ABSTAIN_AMBIGUOUS_DOM;
        }
        String safeLoc = sanitize(locator);
        if ("playwright".equalsIgnoreCase(engine)) {
            return "await page.locator(\"" + safeLoc + "\")." + sanitize(action) + "();";
        }
        return "driver.element()." + sanitize(action) + "(By.cssSelector(\"" + safeLoc + "\"));";
    }

    /**
     * Estimates o200k-equivalent token throughput in tokens per second.
     *
     * @param outputs generated string outputs
     * @param elapsedNanos measured elapsed wall time in nanoseconds
     * @return estimated tokens per second
     */
    public static double estimateO200kTokensPerSec(List<String> outputs, long elapsedNanos) {
        Objects.requireNonNull(outputs, "outputs");
        long toks = 0L;
        for (String s : outputs) {
            if (s != null) {
                toks += Math.max(1L, Math.round(s.length() / 4.2));
            }
        }
        double secs = Math.max(elapsedNanos / 1_000_000_000.0, 1e-9);
        return toks / secs;
    }

    private static String nonNullValue(Map<String, String> map, String key) {
        String value = map.get(key);
        return value == null ? "" : value;
    }

    private static String sanitize(String raw) {
        return raw.replace("\"", "").replace("\n", " ").replace("\r", " ").trim();
    }
}
