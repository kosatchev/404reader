package app.reader404.media

import app.reader404.formats.BookContent
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Base64
import java.util.function.Function
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class BookImageMotionTest {
    @Test fun resourceCacheAvoidsRepeatedReadsAndHasABound() {
        val file = File.createTempFile("motion-book", ".tmp")
        val book = object : BookContent(file, "Motion", "epub", Function { null }, "a".repeat(64)) {
            override fun read(path: String, limit: Int) = error("No second resource open")
            override fun close() { closed = true }
        }
        val png = File("../testdata/images/1.png").readBytes()
        fun input() = object : ByteArrayInputStream(png) {
            var reads = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int { reads++; return super.read(b,off,len) }
        }
        try {
            val first = input()
            book.inspectImage("first", first).also { assertEquals(ImageMotion.Kind.STATIC, it.kind) }
            assertTrue(first.reads > 0)
            val cached = input()
            val result = book.inspectImage("first", cached)
            assertEquals(ImageMotion.Kind.STATIC, result.kind)
            assertEquals(0, cached.reads)
            assertSame(cached, result.stream)
            repeat(256) { book.inspectImage("other-$it", input()) }
            val evicted = input()
            book.inspectImage("first", evicted)
            assertTrue(evicted.reads > 0)
        } finally { book.close(); file.delete() }
    }
    @Test fun inlineDataIsClassifiedAndAuthoredFlagsAreRemoved() {
        fun data(name: String) = Base64.getEncoder().encodeToString(File("../testdata/images/$name").readBytes())
        val doc = Jsoup.parse("<img id='static' src='data:image/png;base64,${data("1.png")}'/>" +
            "<img id='animation' data-reader-motion='1' src='data:image/gif;base64,${data("15.gif")}'/>" +
            "<img id='external' data-reader-motion='1' src='picture.png'/>")
        BookContent.prepareImageMotion(doc)
        assertEquals("1", doc.getElementById("static")!!.attr("data-reader-motion"))
        assertEquals("2", doc.getElementById("animation")!!.attr("data-reader-motion"))
        assertFalse(doc.getElementById("external")!!.hasAttr("data-reader-motion"))
    }
}
