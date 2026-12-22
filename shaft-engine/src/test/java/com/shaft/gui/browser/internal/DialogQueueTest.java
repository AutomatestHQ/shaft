package com.shaft.gui.browser.internal;

import org.testng.Assert;
import org.testng.annotations.Test;

public class DialogQueueTest {
    @Test
    public void fifoOrderIsPreserved() {
        FifoDialogQueue queue = new FifoDialogQueue();
        queue.enqueue(new FifoDialogQueue.DialogAction("alert", true, ""));
        queue.enqueue(new FifoDialogQueue.DialogAction("confirm", false, ""));
        queue.enqueue(new FifoDialogQueue.DialogAction("prompt", true, "vault:otp"));
        Assert.assertEquals(queue.dequeue().orElseThrow().kind(), "alert");
        Assert.assertEquals(queue.dequeue().orElseThrow().kind(), "confirm");
        Assert.assertEquals(queue.dequeue().orElseThrow().promptText(), "vault:otp");
        Assert.assertTrue(queue.dequeue().isEmpty());
    }

    @Test
    public void clearSessionDropsTheThreadQueue() {
        FifoDialogQueue.session().enqueue(new FifoDialogQueue.DialogAction("alert", true, ""));
        Assert.assertEquals(FifoDialogQueue.session().size(), 1);
        FifoDialogQueue.clearSession();
        Assert.assertEquals(FifoDialogQueue.session().size(), 0);
    }

    @Test
    public void publicQueueFeedsTheSessionAndPeekKeepsOrder() {
        FifoDialogQueue.clearSession();
        com.shaft.gui.browser.DialogQueue.enqueueNext("confirm", false, "");
        com.shaft.gui.browser.DialogQueue.enqueueNext("prompt", true, "vault:otp");
        Assert.assertEquals(com.shaft.gui.browser.DialogQueue.pending(), 2);
        Assert.assertEquals(FifoDialogQueue.session().peek().orElseThrow().kind(), "confirm");
        Assert.assertFalse(FifoDialogQueue.session().peek().orElseThrow().accept());
        Assert.assertEquals(FifoDialogQueue.session().dequeue().orElseThrow().kind(), "confirm");
        Assert.assertEquals(FifoDialogQueue.session().dequeue().orElseThrow().promptText(), "vault:otp");
        FifoDialogQueue.clearSession();
    }

    @Test
    public void seleniumNextDialogPolicyEnqueuesAcceptDismissAndPrompt() {
        FifoDialogQueue.clearSession();
        org.openqa.selenium.WebDriver driver = org.mockito.Mockito.mock(org.openqa.selenium.WebDriver.class);
        var dialog = new com.shaft.gui.browser.BrowserActions(driver, true).dialog().next();
        dialog.accept().dismiss().type("vault:otp").and();
        Assert.assertEquals(FifoDialogQueue.session().peek().orElseThrow().kind(), "alert");
        Assert.assertTrue(FifoDialogQueue.session().dequeue().orElseThrow().accept());
        Assert.assertFalse(FifoDialogQueue.session().dequeue().orElseThrow().accept());
        Assert.assertEquals(FifoDialogQueue.session().dequeue().orElseThrow().promptText(), "vault:otp");
        Assert.assertEquals(com.shaft.gui.browser.DialogQueue.pending(), 0);
        FifoDialogQueue.clearSession();
    }
}
