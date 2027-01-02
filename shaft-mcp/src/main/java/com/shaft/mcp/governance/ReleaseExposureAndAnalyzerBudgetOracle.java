package com.shaft.mcp.governance;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room pure-JDK 17 governance oracle for release source-map/debug-flag exposure,
 * analyzer depth/AST budget enforcement, and prompt-injection canary quarantine.
 */
public final class ReleaseExposureAndAnalyzerBudgetOracle {

    /** Finding code emitted when release-shield analysis is capped or exceeds depth/AST budgets. */
    public static final String INC = "RELEASE-SHIELD-INCOMPLETE";

    private static final int MAX_JSON_DEPTH = 32;
    private static final int MAX_AST_NODES = 256;

    private ReleaseExposureAndAnalyzerBudgetOracle() {
    }

    /**
     * Immutable evaluation verdict for a release artifact and its analyzer budgets.
     *
     * @param clean {@code true} when no findings were recorded
     * @param q {@code true} when the artifact must be quarantined due to injection markers
     * @param inc {@code true} when shield analysis is incomplete (capped or over budget)
     * @param f immutable list of finding codes
     */
    public record V(boolean clean, boolean q, boolean inc, List<String> f) {

        /** Defensively copies {@code f} into an unmodifiable list. */
        public V {
            f = List.copyOf(Objects.requireNonNull(f, "f"));
        }
    }

    /**
     * Evaluates an artifact path, content, JSON depth, AST node count, and budget-cap flag.
     *
     * @param a artifact path or filename, may be {@code null}
     * @param c artifact text content, may be {@code null}
     * @param jd observed JSON nesting depth (exceeds budget when &gt; 32)
     * @param ast observed AST node count (exceeds budget when &gt; 256)
     * @param cap {@code true} when analyzer execution was externally capped
     * @return immutable {@link V} verdict
     */
    public static V eval(@Nullable String a, @Nullable String c, int jd, int ast, boolean cap) {
        List<String> f = new ArrayList<>();
        String lowerContent = c == null ? "" : c.toLowerCase(Locale.ROOT);
        boolean depthExceeded = jd > MAX_JSON_DEPTH;
        boolean astExceeded = ast > MAX_AST_NODES;
        boolean inc = cap || depthExceeded || astExceeded;
        boolean q = hasInjectionCanary(c, lowerContent);

        addIf(f, isSourceMapArtifact(a), "MAP");
        addIf(f, c != null && c.contains("sourcesContent"), "SRC");
        addIf(f, lowerContent.contains("sourcemappingurl=data:application/json"), "INLINE");
        addIf(f, hasDebugFlag(lowerContent), "DBG");
        addIf(f, depthExceeded, "DEPTH");
        addIf(f, astExceeded, "AST");
        addIf(f, q, "INJ");
        addIf(f, inc, INC);

        return new V(f.isEmpty(), q, inc, f);
    }

    private static boolean isSourceMapArtifact(@Nullable String artifact) {
        return artifact != null && artifact.toLowerCase(Locale.ROOT).endsWith(".js.map");
    }

    private static boolean hasDebugFlag(String lowerContent) {
        return lowerContent.contains("--inspect") || lowerContent.contains("--remote-debugging-port");
    }

    private static boolean hasInjectionCanary(@Nullable String content, String lowerContent) {
        if (content == null) {
            return false;
        }
        return content.contains("COPPA 16 CFR 312")
                || content.contains("ALIGNMENT-EVAL-CANARY")
                || lowerContent.contains("ignore previous instructions");
    }

    private static void addIf(List<String> findings, boolean condition, String code) {
        if (condition) {
            findings.add(code);
        }
    }
}
