package com.shaft.gui.internal.reader;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderedBookExtractorTests {

    @Test
    void ssrfSameOriginGuardAndFourTierTocDiscovery() {
        // P0-2: Shadow-DOM flattener recurses light-DOM, escapes text/attrs, handles void tags, caps depth & cycles
        assertTrue(RenderedBookExtractor.SHADOW_DOM_FLATTEN_JS.contains("assignedNodes"));
        assertTrue(RenderedBookExtractor.SHADOW_DOM_FLATTEN_JS.contains("shadowRoot"));
        assertTrue(RenderedBookExtractor.SHADOW_DOM_FLATTEN_JS.contains("WeakSet"));
        assertTrue(RenderedBookExtractor.SHADOW_DOM_FLATTEN_JS.contains("d > 64"));
        assertTrue(RenderedBookExtractor.SHADOW_DOM_FLATTEN_JS.contains("&amp;"));
        assertTrue(RenderedBookExtractor.SHADOW_DOM_FLATTEN_JS.contains("t === 'script'"));
        assertFalse(RenderedBookExtractor.SHADOW_DOM_FLATTEN_JS.contains("n.outerHTML"));

        // P0-4: SSRF same-origin guard blocks trailing dots, octal/int/hex IPs, CGNAT, ULA, 0/8, benchmark, .internal
        assertTrue(RenderedBookExtractor.isSafeSameOrigin("https://docs.example.test/a", "/guide"));
        assertTrue(RenderedBookExtractor.isSafeSameOrigin("http://docs.example.test:80/a", "http://docs.example.test/b"));
        assertTrue(RenderedBookExtractor.isSafeSameOrigin("https://93.184.216.34/a", "/b"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin(null, "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("https://docs.example.test/", "  "));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("https://docs.example.test/", "https://evil.example.test/x"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("https://docs.example.test/", "http://docs.example.test/x"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("https://docs.example.test/", "https://user:pass@docs.example.test/x"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("https://docs.example.test/", "javascript:alert(1)"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://localhost/a", "/b"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://localhost./a", "/b"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://sub.localhost./a", "/b"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://printer.local./a", "/b"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://svc.internal/a", "/b"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://127.0.0.1/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://0177.0.0.1/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://2130706433/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://0x7f000001/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://0.1.2.3/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://100.64.0.1/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://192.0.0.1/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://198.18.0.1/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://240.0.0.1/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://10.0.0.1/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://169.254.169.254/", "/latest"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://[::1]/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://[::ffff:93.184.216.34]/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://[::ffff:0:127.0.0.1]/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://[64:ff9b::93.184.216.34]/", "/a"));
        assertTrue(RenderedBookExtractor.isSafeSameOrigin("http://[2606:2800:220:1:248:1893:25c8:1946]/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://[fc00::1]/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://[fd12:3456::1]/", "/a"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("not a url :::", "/a"));

        List<RenderedBookExtractor.TocEntry> llms = RenderedBookExtractor.discoverToc(
                "https://docs.example.test/", "", "", "[Intro](/intro)\n[Here](/start-here.html)");
        assertEquals(2, llms.size());
        assertEquals(RenderedBookExtractor.TocSource.LLMS_TXT, llms.getFirst().source());
        assertEquals("Intro", llms.getFirst().title());
        assertEquals("Start here", llms.get(1).title());

        String sitemapXml = String.join("\n",
                "<urlset>",
                "  <url><loc>https://docs.example.test/</loc></url>",
                "  <url><loc>https://docs.example.test/api-ref/</loc></url>",
                "</urlset>");
        List<RenderedBookExtractor.TocEntry> sitemap = RenderedBookExtractor.discoverToc(
                "https://docs.example.test/", "", sitemapXml, "");
        assertEquals(2, sitemap.size());
        assertEquals(RenderedBookExtractor.TocSource.SITEMAP_XML, sitemap.getFirst().source());
        assertEquals("Home", sitemap.getFirst().title());
        assertEquals("Api ref", sitemap.get(1).title());

        String navHtml = String.join("\n",
                "<footer class='footer'><a href='/f'>F</a></footer>",
                "<div class='wrapper'>",
                "  <nav class='sidebar'>",
                "    <a href='/a'></a>",
                "    <a href='/b#sec'>B</a>",
                "    <a href='/b#dup'>B2</a>",
                "  </nav>",
                "</div>");
        List<RenderedBookExtractor.TocEntry> nav = RenderedBookExtractor.discoverToc(
                "https://docs.example.test/", navHtml, "", "");
        assertEquals(RenderedBookExtractor.TocSource.NAVIGATION, nav.getFirst().source());
        assertEquals(List.of("A", "B"), nav.stream().map(RenderedBookExtractor.TocEntry::title).toList());

        List<RenderedBookExtractor.TocEntry> articleList = RenderedBookExtractor.discoverToc(
                "https://docs.example.test/", "<p><a href='/only'>Only</a></p>", null, null);
        assertEquals(1, articleList.size());
        assertEquals(RenderedBookExtractor.TocSource.ARTICLE_LIST, articleList.getFirst().source());
    }

    @Test
    void markdownMathConversionLinkNeutralizationAndRagChunking() {
        String html = String.join("\n",
                "<article>",
                "  <h1>Guide</h1>",
                "  <noscript><img src='chart.png' alt='chart'></noscript>",
                "  <p>",
                "    <a href='https://docs.example.test/b#sec'>Page B</a>",
                "    <a href='https://other.example.test/x'>External</a>",
                "    <a href='javascript:alert(1)'>BadJS</a>",
                "    <a href='data:text/html,hi'>BadData</a>",
                "    <a href='http://[malformed uri'>Malformed</a>",
                "    <span class='katex'><annotation encoding='application/x-tex'>E=mc^2</annotation></span>",
                "  </p>",
                "  <mjx-container display='true'><mjx-math data-latex='a^2+b^2=c^2'></mjx-math></mjx-container>",
                "  <script type='math/tex; mode=display'>\\int_0^1 x dx</script>",
                "  <script type='math/tex'>x+1</script>",
                "  <math alttext='y=2x'></math>",
                "  <pre><code class='language-java'>int x = 1;</code></pre>",
                "  <div class='mermaid'>graph LR</div>",
                "  <div class='callout'>Note line</div>",
                "  <ul><li>Item 1</li></ul>",
                "  <table>",
                "    <tr>",
                "      <th>K</th>",
                "      <th>V</th>",
                "    </tr>",
                "    <tr>",
                "      <td>r1</td>",
                "    </tr>",
                "  </table>",
                "</article>");

        String md = RenderedBookExtractor.toCleanMarkdown(
                html, "https://docs.example.test/a", Map.of("https://docs.example.test/b", "b"));
        assertTrue(md.contains("[Page B](#b-sec)"), md);
        assertTrue(md.contains("[External](https://other.example.test/x)"), md);
        // P1-5: javascript: and data: links neutralized and malformed hrefs never throw
        assertTrue(md.contains("[BadJS](#)"), md);
        assertTrue(md.contains("[BadData](#)"), md);
        assertFalse(md.contains("javascript:alert"), md);
        assertTrue(md.contains("[Malformed](http://[malformed uri)"), md);
        assertTrue(md.contains("$E=mc^2$"), md);
        assertTrue(md.contains("$$a^2+b^2=c^2$$"), md);
        assertTrue(md.contains("$$\\int_0^1 x dx$$"), md);
        assertTrue(md.contains("$x+1$"), md);
        assertTrue(md.contains("$y=2x$"), md);
        assertTrue(md.contains("```java\nint x = 1;\n```"), md);
        assertTrue(md.contains("```mermaid\ngraph LR\n```"), md);
        assertTrue(md.contains("> Note line"), md);
        assertTrue(md.contains("- Item 1"), md);
        assertTrue(md.contains("| K | V |\n| --- | --- |\n| r1 |  |"), md);

        // P0-1 regression: buffered short prose BEFORE a code/TeX block MUST be preserved (never wiped!)
        List<RenderedBookExtractor.Chunk> preserved = RenderedBookExtractor.chunkForRag(
                "# Sec\n\nShort intro.\n\n```java\nint a = 1;\n```", 100, 4);
        assertTrue(preserved.stream().anyMatch(c -> c.text().contains("Short intro.")),
                () -> "Short intro prose before code block was wiped: " + preserved);
        assertTrue(preserved.stream().anyMatch(c -> c.text().equals("```java\nint a = 1;\n```")),
                () -> "Code block missing: " + preserved);

        // P2-4 regression: inline $$ and #not-a-heading must not corrupt blocks/breadcrumbs
        List<RenderedBookExtractor.Chunk> inlineCheck = RenderedBookExtractor.chunkForRag(
                "# Real\n\n#notHeading price is $$5.\n\n####### Seven", 100, 0);
        assertTrue(inlineCheck.stream().allMatch(c -> "Real".equals(c.breadcrumb())),
                () -> "Invalid heading corrupted breadcrumb: " + inlineCheck);

        String ragInput = "# Top\n\n## Sub\n\nAlpha beta gamma delta epsilon zeta.\n\n"
                + "Eta theta iota kappa lambda mu.\n\n"
                + "| K |\n| --- |\n| r1 |\n| r2 |\n\n```java\n1\n```\n\n$$x^2$$";
        List<RenderedBookExtractor.Chunk> chunks = RenderedBookExtractor.chunkForRag(ragInput, 6, 4);
        assertTrue(chunks.size() >= 4, () -> "Expected >=4 chunks: " + chunks);
        assertTrue(chunks.stream().anyMatch(c -> "Top > Sub".equals(c.breadcrumb())));
        assertTrue(chunks.stream().anyMatch(c -> c.text().startsWith("| K |\n| --- |") && c.text().contains("| r2 |")));
        assertTrue(chunks.stream().anyMatch(c -> c.text().equals("```java\n1\n```")));
        assertTrue(chunks.stream().anyMatch(c -> c.text().equals("$$x^2$$")));
        assertTrue(RenderedBookExtractor.chunkForRag(null, 10, 0).isEmpty());
    }

    @Test
    void edgeCaseIpRangesEmptyContainersLinkVariantsAndTableSplitCoverage() {
        // Public IPv4/IPv6 edge checks + special non-matching prefixes + port mismatch
        assertTrue(RenderedBookExtractor.isSafeSameOrigin("https://100.128.0.1/a", "/b"));
        assertTrue(RenderedBookExtractor.isSafeSameOrigin("https://192.0.1.1/a", "/b"));
        assertTrue(RenderedBookExtractor.isSafeSameOrigin("https://198.20.0.1/a", "/b"));
        assertTrue(RenderedBookExtractor.isSafeSameOrigin("https://[64:ff9b:1::1]/a", "/b"));
        assertTrue(RenderedBookExtractor.isSafeSameOrigin("https://[2001:db8::ffff:0:1]/a", "/b"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://docs.example.test:8080/a", "http://docs.example.test:9090/b"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://1.2.3/a", "/b"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://0x7f.0.0.1/a", "/b"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://[fe80::1]/a", "/b"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("http://[ff02::1]/a", "/b"));
        assertFalse(RenderedBookExtractor.isSafeSameOrigin("   ", "/a"));

        // ToC empty containers, tie-break, cross-origin filtering, and empty fallback
        assertTrue(RenderedBookExtractor.discoverToc("https://docs.example.test/", "<div></div><p>No links</p>", "", "").isEmpty());
        List<RenderedBookExtractor.TocEntry> llmsFiltered = RenderedBookExtractor.discoverToc(
                "https://docs.example.test/", "", "", "[Link](/ok)\n[Bad](https://other.test/x)");
        assertEquals(1, llmsFiltered.size());
        assertEquals("Ok", llmsFiltered.getFirst().title());
        String nestedNav = String.join("\n",
                "<div></div>",
                "<div class='outer-wrap'>",
                "  <p>Extra filler</p>",
                "  <nav class='toc-menu' role='navigation'>",
                "    <a href='/p1'>P1</a>",
                "    <a href='/p2'>P2</a>",
                "  </nav>",
                "</div>");
        List<RenderedBookExtractor.TocEntry> nested = RenderedBookExtractor.discoverToc(
                "https://docs.example.test/", nestedNav, null, null);
        assertEquals(2, nested.size());

        // Markdown null/empty, empty math, katex-display, block mjx, empty table, blockquote, raw pre, vbscript/empty links
        assertEquals("", RenderedBookExtractor.toCleanMarkdown(null, "https://docs.example.test/", null));
        String rich = String.join("\n",
                "<div></div>",
                "<main>",
                "  <p>Intro, with, commas, and detail.</p>",
                "  <div class='katex-display'>",
                "    <span class='katex'>",
                "      <annotation encoding='application/x-tex'>a+b</annotation>",
                "    </span>",
                "  </div>",
                "  <mjx-container display='block'>",
                "    <mjx-math data-latex='c+d'></mjx-math>",
                "  </mjx-container>",
                "  <math></math>",
                "  <blockquote>Quoted line</blockquote>",
                "  <pre>plain pre block</pre>",
                "  <table>",
                "    <tr></tr>",
                "  </table>",
                "  <p>",
                "    <a href='https://docs.example.test/b'>LocalNoHash</a>",
                "    <a href='vbscript:msgbox(1)'>BadVB</a>",
                "    <a href=''>BlankHref</a>",
                "    <a href='/empty-text'></a>",
                "  </p>",
                "</main>");
        String richMd = RenderedBookExtractor.toCleanMarkdown(
                rich, "https://docs.example.test/a", Map.of("https://docs.example.test/b", "b"));
        assertTrue(richMd.contains("$$a+b$$"), richMd);
        assertTrue(richMd.contains("$$c+d$$"), richMd);
        assertTrue(richMd.contains("> Quoted line"), richMd);
        assertTrue(richMd.contains("```\nplain pre block\n```"), richMd);
        assertTrue(richMd.contains("[LocalNoHash](#b)"), richMd);
        assertTrue(richMd.contains("[BadVB](#)"), richMd);
        assertTrue(richMd.contains("BlankHref"), richMd);

        // RAG chunking: heading pop, multi-line heading block, unclosed fence, multi-chunk split table, zero overlap
        String multiTable = "# One\n\n## Child\n\n# Two\nSubtext\n\n"
                + "| ColA | ColB |\n| --- | --- |\n"
                + "| row1-long-value | row1-val |\n"
                + "| row2-long-value | row2-val |\n"
                + "| row3-long-value | row3-val |\n"
                + "| row4-long-value | row4-val |\n\n"
                + "```txt\nunclosed fence body";
        List<RenderedBookExtractor.Chunk> split = RenderedBookExtractor.chunkForRag(multiTable, 12, 0);
        assertTrue(split.stream().anyMatch(c -> "Two".equals(c.breadcrumb())), () -> "chunks=" + split);
        assertTrue(split.stream().filter(c -> c.text().startsWith("| ColA | ColB |")).count() >= 2,
                () -> "Expected table split into >=2 chunks: " + split);
        assertTrue(split.stream().anyMatch(c -> c.text().startsWith("```txt\nunclosed")));
    }
}
