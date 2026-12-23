package com.shaft.gui.internal.ax;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Modal/dialog-prioritized CDP Accessibility Tree budgeter anchored on
 * {@code (frameId, backendNodeId, role, accessibleNameHash, siblingOrdinal)}.
 *
 * <p>Guarantees Tier-0 open dialogs ({@code <dialog open>}, {@code aria-modal="true"},
 * {@code role=dialog|alertdialog}, active popover layer) survive aggressive character caps
 * ahead of Tier-1 viewport controls and Tier-2 off-viewport landmarks.</p>
 */
public final class ModalPrioritizedAxDistiller {
    private static final Set<String> MODAL_ROLES = Set.of("dialog", "alertdialog");

    private ModalPrioritizedAxDistiller() {
        throw new IllegalStateException("Utility class");
    }

    /**
     * One distilled accessibility node with stable identity anchoring.
     *
     * @param frameId CDP frame identifier
     * @param backendNodeId CDP backend DOM node id
     * @param role ARIA role
     * @param accessibleName visible or ARIA accessible name
     * @param siblingOrdinal zero-based ordinal among same-role siblings
     * @param inModalLayer {@code true} when inside an open modal, alertdialog, or active popover
     * @param inViewportUnoccluded {@code true} when intersecting the viewport and unoccluded
     * @param interactive {@code true} when user-actionable
     */
    public record AxNode(
            String frameId,
            long backendNodeId,
            String role,
            String accessibleName,
            int siblingOrdinal,
            boolean inModalLayer,
            boolean inViewportUnoccluded,
            boolean interactive) {
        /** Computes the deterministic tier (0 modal, 1 viewport interactive, 2 background). */
        public int tier() {
            String normRole = role == null ? "" : role.toLowerCase(Locale.ROOT);
            if (inModalLayer || MODAL_ROLES.contains(normRole)) {
                return 0;
            }
            if (inViewportUnoccluded && interactive) {
                return 1;
            }
            return 2;
        }

        /** Computes the stable anchor string surviving attribute-only mutations. */
        public String stableAnchor() {
            return frameId + "#" + backendNodeId + ":" + role + ":"
                    + shortHash(accessibleName == null ? "" : accessibleName) + "[" + siblingOrdinal + "]";
        }
    }

    /**
     * Distilled bounded AX output.
     *
     * @param text serialized lines capped at {@code maxChars}
     * @param retainedCount total nodes retained
     * @param tier0RetainedCount Tier-0 modal nodes retained
     * @param truncated {@code true} when at least one node was omitted due to budget
     */
    public record DistilledTree(String text, int retainedCount, int tier0RetainedCount, boolean truncated) {
    }

    /**
     * Serializes AX nodes within {@code maxChars}, strictly prioritizing Tier-0 modals over
     * Tier-1 viewport controls and Tier-2 off-viewport landmarks.
     *
     * @param nodes candidate AX nodes
     * @param maxChars strict character budget
     * @return distilled bounded tree
     */
    public static DistilledTree distill(List<AxNode> nodes, int maxChars) {
        int cap = Math.max(0, maxChars);
        List<AxNode> sorted = new ArrayList<>(nodes == null ? List.of() : nodes);
        sorted.sort(Comparator.comparingInt(AxNode::tier)
                .thenComparingInt(n -> n.interactive() ? 0 : 1)
                .thenComparingLong(AxNode::backendNodeId));
        StringBuilder out = new StringBuilder();
        int retained = 0;
        int tier0 = 0;
        boolean truncated = false;
        for (AxNode node : sorted) {
            String line = "T" + node.tier() + " " + node.role() + " \"" + sanitize(node.accessibleName())
                    + "\" @" + node.stableAnchor() + "\n";
            if (out.length() + line.length() > cap) {
                truncated = true;
                break;
            }
            out.append(line);
            retained++;
            if (node.tier() == 0) {
                tier0++;
            }
        }
        return new DistilledTree(out.toString(), retained, tier0, truncated);
    }

    private static String sanitize(String value) {
        return value == null ? "" : value.replace('\n', ' ').replace('\r', ' ').replace('"', '\'').trim();
    }

    private static String shortHash(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8))).substring(0, 8);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
