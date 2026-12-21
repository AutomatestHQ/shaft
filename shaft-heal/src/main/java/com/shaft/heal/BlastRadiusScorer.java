package com.shaft.heal;

/**
 * Scales heal confidence and visual-confirmation margins by reverse-caller fan-in.
 */
public final class BlastRadiusScorer {
    private BlastRadiusScorer() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * Impact receipt.
     *
     * @param impactedTestCount tests reached by reverse callers
     * @param directCallersCount direct callers
     * @param blastRadiusDepth reverse-closure depth
     * @param graphProvenance ASM or SCIP
     */
    public record Impact(int impactedTestCount, int directCallersCount, int blastRadiusDepth, String graphProvenance) {
        /**
         * Normalizes provenance.
         */
        public Impact {
            graphProvenance = graphProvenance == null || graphProvenance.isBlank() ? "asm" : graphProvenance;
        }
    }

    /**
     * Required confidence grows with impacted test count, capped at 0.99.
     *
     * @param baseMinimum configured minimum
     * @param impactedTestCount fan-in
     * @return required confidence
     */
    public static double requiredConfidence(double baseMinimum, int impactedTestCount) {
        int fanIn = Math.max(1, impactedTestCount);
        double scaled = baseMinimum + Math.min(0.20, Math.log10(fanIn) * 0.08);
        return Math.min(0.99, scaled);
    }

    /**
     * Extra visual-confirmation margin for high fan-in locators.
     *
     * @param baseMargin configured margin
     * @param impactedTestCount fan-in
     * @return required margin
     */
    public static double requiredMargin(double baseMargin, int impactedTestCount) {
        return baseMargin + Math.min(0.15, Math.max(0, impactedTestCount - 1) * 0.01);
    }

    /**
     * Reports whether locator fan-in requires review before an automatic heal.
     *
     * @param impactedTestCount fan-in
     * @return {@code true} when the heal must be reviewed instead of auto-committed
     */
    public static boolean highBlastRadius(int impactedTestCount) {
        return impactedTestCount >= 8;
    }
}
