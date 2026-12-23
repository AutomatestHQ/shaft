package com.shaft.gui.internal.ax;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;

public class ModalPrioritizedAxDistillerTest {
    @Test
    public void retainsAllDialogNodesUnder2000CharBudgetWithStableAnchors() {
        List<ModalPrioritizedAxDistiller.AxNode> nodes = new ArrayList<>();
        for (int i = 0; i < 80; i++) {
            nodes.add(new ModalPrioritizedAxDistiller.AxNode(
                    "main", 100 + i, "button", "NavItem" + i, i, false, i < 10, true));
        }
        nodes.add(new ModalPrioritizedAxDistiller.AxNode(
                "main", 9001, "dialog", "Cookie Preferences", 0, true, true, false));
        nodes.add(new ModalPrioritizedAxDistiller.AxNode(
                "main", 9002, "button", "Accept Necessary", 0, true, true, true));

        ModalPrioritizedAxDistiller.DistilledTree tree = ModalPrioritizedAxDistiller.distill(nodes, 2000);
        Assert.assertTrue(tree.text().length() <= 2000);
        Assert.assertTrue(tree.truncated());
        Assert.assertEquals(tree.tier0RetainedCount(), 2);
        Assert.assertTrue(tree.text().contains("Cookie Preferences"));
        Assert.assertTrue(tree.text().contains("Accept Necessary"));
        Assert.assertTrue(tree.text().contains("main#9002:button:"));

        var alertNode = new ModalPrioritizedAxDistiller.AxNode("f", 1L, "alertdialog", "Warn\nLine", 0, false, false, false);
        var bgNode = new ModalPrioritizedAxDistiller.AxNode("f", 2L, null, null, 0, false, false, false);
        var small = ModalPrioritizedAxDistiller.distill(List.of(bgNode, alertNode), 200);
        Assert.assertEquals(small.tier0RetainedCount(), 1);
        Assert.assertTrue(small.text().contains("Warn Line"));
        Assert.assertEquals(ModalPrioritizedAxDistiller.distill(null, -5).retainedCount(), 0);
    }
}
