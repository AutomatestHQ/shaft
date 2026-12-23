package com.shaft.gui.internal.dom;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;

public class CasePreservingDomExtractorTest {
    @Test
    public void preservesExactCaseAndReturnsStructured200Envelope() {
        List<CasePreservingDomExtractor.InteractiveNode> nodes = List.of(
                new CasePreservingDomExtractor.InteractiveNode("BUTTON", "SubmitBtn", "SaveChanges", "button"),
                new CasePreservingDomExtractor.InteractiveNode("BUTTON", "submitbtn", "savechanges", "button"),
                new CasePreservingDomExtractor.InteractiveNode("INPUT", "ApiKey", "SaveChanges Now", "textbox"));

        CasePreservingDomExtractor.SearchResponse resp =
                CasePreservingDomExtractor.searchCasePreserving(nodes, "SaveChanges", 1);
        Assert.assertEquals(resp.statusCode(), 200);
        Assert.assertEquals(resp.query(), "SaveChanges");
        Assert.assertEquals(resp.matchCount(), 2);
        Assert.assertTrue(resp.hasMore());
        Assert.assertEquals(resp.matches().getFirst().id(), "SubmitBtn");
        Assert.assertEquals(resp.matches().getFirst().text(), "SaveChanges");
        Assert.assertFalse(CasePreservingDomExtractor.extractorScript().contains("toLowerCase"));
    }
}
