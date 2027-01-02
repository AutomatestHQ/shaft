package com.shaft.mcp.governance;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Governance oracle verifying ISO-639-3 Egyptian Arabic dialect retention,
 * combining-mark harakat integrity, and hard VRAM budget compliance.
 */
public final class EgyptianDialectAndHarakatRetentionOracle {

    /** Maximum permitted peak VRAM estimate in MiB for training runs. */
    public static final int HARD_VRAM_CEILING_MIB = 4740;

    /** ISO-639-3 codes for Arabic dialects protected against silent collapse to {@code ar}. */
    public static final Set<String> PROTECTED_DIALECTS = Set.of("arz", "avl", "aec", "apc", "ary");

    private EgyptianDialectAndHarakatRetentionOracle() {
    }

    /**
     * Checks whether a requested ISO-639-3 dialect tag is faithfully retained by the effective language tag.
     *
     * @param requestedIso requested ISO-639-3 dialect code, may be {@code null}
     * @param effectiveLang effective language code resolved by the pipeline, may be {@code null}
     * @param verifiedEgyptianT3 {@code true} when verified Egyptian T3 routing permits {@code arz -&gt; ar}
     * @return {@code true} when dialect retention rules are satisfied
     */
    public static boolean isDialectRetained(
            @Nullable String requestedIso, @Nullable String effectiveLang, boolean verifiedEgyptianT3) {
        if (requestedIso == null || effectiveLang == null) {
            return false;
        }
        String req = requestedIso.strip().toLowerCase(Locale.ROOT);
        String eff = effectiveLang.strip().toLowerCase(Locale.ROOT);
        if ("arz".equals(req) && "ar".equals(eff)) {
            return verifiedEgyptianT3;
        }
        if (PROTECTED_DIALECTS.contains(req)) {
            return req.equals(eff);
        }
        return true;
    }

    /**
     * Returns {@code true} when {@code c} is an Arabic combining harakat mark ({@code U+064B..U+065F} or {@code U+0670}).
     *
     * @param c character to inspect
     * @return {@code true} if {@code c} is a combining mark
     */
    public static boolean isCombiningMark(char c) {
        return (c >= '\u064B' && c <= '\u065F') || c == '\u0670';
    }

    /**
     * Verifies that a non-empty chunk list contains no empty entries and never starts a chunk with a combining mark.
     *
     * @param chunks ordered text chunks, may be {@code null}
     * @return {@code true} when every chunk preserves harakat attachment boundaries
     */
    public static boolean areChunksHarakatSafe(@Nullable List<String> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return false;
        }
        for (String chunk : chunks) {
            if (chunk == null || chunk.isEmpty() || isCombiningMark(chunk.charAt(0))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks whether estimated peak VRAM stays within {@link #HARD_VRAM_CEILING_MIB} with gradient checkpointing enabled.
     *
     * @param estimatedPeakMib estimated peak VRAM usage in MiB (must be in {@code [0, 4740]})
     * @param gradientCheckpointing {@code true} when gradient checkpointing is enabled
     * @return {@code true} when VRAM budget and checkpointing requirements pass
     */
    public static boolean isVramWithinCeiling(int estimatedPeakMib, boolean gradientCheckpointing) {
        return estimatedPeakMib >= 0 && estimatedPeakMib <= HARD_VRAM_CEILING_MIB && gradientCheckpointing;
    }
}
