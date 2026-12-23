package com.shaft.gui.internal.dom;

import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.Arrays;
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
        Assert.assertEquals(CasePreservingDomExtractor.searchCasePreserving(null, "q", 5).matchCount(), 0);
        Assert.assertEquals(CasePreservingDomExtractor.searchCasePreserving(nodes, "", 5).matchCount(), 3);
        Assert.assertEquals(CasePreservingDomExtractor.searchCasePreserving(nodes, "SaveChanges", 0).matches().size(), 1);
        Assert.assertFalse(CasePreservingDomExtractor.searchCasePreserving(nodes, "savechanges", 5).hasMore());
        Assert.assertEquals(CasePreservingDomExtractor.searchCasePreserving(nodes, "ApiKey", 5).matchCount(), 1);
        Assert.assertEquals(CasePreservingDomExtractor.searchCasePreserving(Arrays.asList(null, nodes.getFirst()), "SubmitBtn", 5).matchCount(), 1);
        Assert.assertTrue(new CasePreservingDomExtractor.SearchResponse(200, "", 0, false, null).matches().isEmpty());
        Assert.assertEquals(CasePreservingDomExtractor.searchCasePreserving(
                List.of(new CasePreservingDomExtractor.InteractiveNode("BUTTON", null, null, "button")), null, 1).matchCount(), 1);
    }
}
