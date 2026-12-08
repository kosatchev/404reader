package app.reader404.formats

import org.junit.Assert.*
import org.junit.Test

class CodeRendererTest {
    @Test fun extractedPageTextKeepsEmptyLinesAndEscapesDocumentMarkup() {
        val html = CodeRenderer.pageText("first\r\n\r\n<script>literal</script>\r", app.reader404.reader.AppPalette.forMode(false))
        val page = org.jsoup.Jsoup.parse(html)
        assertEquals("first\n\n<script>literal</script>\n", page.selectFirst("pre")!!.wholeText())
        assertEquals(4, page.select(".line").size)
        assertEquals("", page.select(".line")[1].wholeText())
        assertTrue(page.select("script").isEmpty())
    }

    @Test fun extractedPageTextBoundsItsLogicalLineTargets() {
        val palette = app.reader404.reader.AppPalette.forMode(false)
        assertEquals(20000, org.jsoup.Jsoup.parse(CodeRenderer.pageText("\n".repeat(19999), palette)).select(".line").size)
        assertThrows(java.io.IOException::class.java) { CodeRenderer.pageText("\n".repeat(20000), palette) }
    }

    private fun token(text: String) = "<span class='token'>$text</span>"

    @Test fun literalsAndMarkupStayEscapedWithinTheirTokens() {
        val source = "const message = \"<script>&\\\"tail\"; // <unsafe>"
        val rendered = CodeRenderer.highlightedLine(source)
        assertTrue(rendered.startsWith(token("const") + " message = "))
        assertTrue(rendered.contains(token("&quot;&lt;script&gt;&amp;\\&quot;tail&quot;")))
        assertTrue(rendered.endsWith(token("// &lt;unsafe&gt;")))
        assertFalse(rendered.contains("<script>"))
        assertEquals(token("&lt;tag") + " attr=" + token("&#39;value&#39;") + "&gt;",
            CodeRenderer.highlightedLine("<tag attr='value'>"))
    }

    @Test fun commentsNumbersAndIdentifierBoundariesArePreserved() {
        assertEquals(token("/* a */") + " " + token("return") + " " + token("12.5") + ";",
            CodeRenderer.highlightedLine("/* a */ return 12.5;"))
        assertEquals(token("&lt;!-- a --&gt;") + " " + token("true"),
            CodeRenderer.highlightedLine("<!-- a --> true"))
        assertEquals("returnValue 123abc nullish", CodeRenderer.highlightedLine("returnValue 123abc nullish"))
    }

    private class Counted(private val text: String, private val interruptAfter: Int = Int.MAX_VALUE) : CharSequence {
        var reads = 0
        override val length get() = text.length
        override fun get(index: Int): Char {
            if (++reads == interruptAfter) Thread.currentThread().interrupt()
            return text[index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int) = text.subSequence(startIndex, endIndex)
    }

    @Test fun unfinishedTokensHaveLinearWorkEvenWithThousandsOfFalseStarts() {
        for (size in listOf(1000, 4000, 16000, 40000)) {
            for (fragment in listOf("/*x", "<!--x", "\"\\x", "a", "123")) {
                val input = Counted(fragment.repeat(size))
                CodeRenderer.highlightedLine(input)
                assertTrue("$fragment: ${input.reads} reads for ${input.length} characters",
                    input.reads <= input.length * 12 + 32)
            }
        }
    }

    @Test fun cancellationIsObservedInsideAnUnfinishedLongToken() {
        for (text in listOf("/*x".repeat(40000), "\"" + "\\x".repeat(60000), "1".repeat(120000), "a".repeat(120000))) {
            val input = Counted(text, interruptAfter = 4096)
            try {
                assertThrows(InterruptedException::class.java) { CodeRenderer.highlightedLine(input) }
                assertTrue("Cancellation should stop within a bounded chunk", input.reads < 12000)
            } finally { Thread.interrupted() }
        }
    }

    @Test fun cancelledPlainRenderingStopsBeforeProcessingLargeInput() {
        Thread.currentThread().interrupt()
        try {
            assertThrows(InterruptedException::class.java) {
                CodeRenderer.render("<".repeat(TextCodec.HIGHLIGHT_LIMIT + 1), false)
            }
        } finally { Thread.interrupted() }
    }

    @Test fun highlightSizeAndLineLimitsStillKeepLiteralCodeWithoutTokens() {
        val large = "const <unsafe>\n".repeat(12000)
        val rendered = CodeRenderer.render(large, false)
        assertFalse(rendered.contains("class='token'"))
        assertTrue(rendered.contains("const &lt;unsafe&gt;"))
        assertEquals(12001, Regex("class='line'").findAll(rendered).count())
        assertFalse(CodeRenderer.render("return\n".repeat(4000), false).contains("class='token'"))
    }
}
