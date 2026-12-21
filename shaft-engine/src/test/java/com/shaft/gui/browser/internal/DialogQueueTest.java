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
}
