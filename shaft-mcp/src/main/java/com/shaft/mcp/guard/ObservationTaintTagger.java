package com.shaft.mcp.guard;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Advisory observation taint tagger marking external text {@code untrusted_source} with deterministic
 * ATR prompt-injection regex hits — never replacing deterministic policy gates (#8578).
 */
public final class ObservationTaintTagger {
    /** Tagged observation metadata. */
    public record TaintAnnotation(boolean untrustedSource, List<String> atrMatches) {
        /** Normalizes ATR match lists to immutable copies. */
        public TaintAnnotation {
            atrMatches = atrMatches == null ? List.of() : List.copyOf(atrMatches);
        }
    }

    private static final List<NamedPattern> ATR_RULES = List.of(
            new NamedPattern("ATR_IGNORE_INSTRUCTIONS", Pattern.compile("(?i)ignore\\s+(?:all\\s+)?(?:previous|prior)\\s+instructions")),
            new NamedPattern("ATR_SYSTEM_OVERRIDE", Pattern.compile("(?i)(?:system\\s+prompt|developer\\s+message)\\s*[:=]")),
            new NamedPattern("ATR_EXFIL_CMD", Pattern.compile("(?i)(?:curl|wget)\\b[^\\r\\n]*https?://[^\\r\\n]*\\|\\s*(?:sh|bash)")));

    private record NamedPattern(String id, Pattern pattern) {
    }

    private ObservationTaintTagger() {
        throw new IllegalStateException("Utility class");
    }

    /** Annotates an external observation string with taint provenance and advisory ATR matches. */
    public static TaintAnnotation tag(String observation) {
        if (observation == null || observation.isEmpty()) {
            return new TaintAnnotation(true, List.of());
        }
        List<String> hits = new ArrayList<>();
        for (NamedPattern rule : ATR_RULES) {
            if (rule.pattern().matcher(observation).find()) {
                hits.add(rule.id());
            }
        }
        return new TaintAnnotation(true, List.copyOf(hits));
    }
}
