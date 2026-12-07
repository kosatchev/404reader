package app.reader404.library

import app.reader404.reader.PageZoom
import app.reader404.storage.DocRef
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class PortablePositionTest {
    @Test fun unknownChapterOrderRemainsDistinctFromTheFirstChapter() {
        val ref = DocRef("file:///book.epub").apply { name = "book.epub" }
        val mark = ReadingBookmark("place", ref, "Supplement", "", "text", false, 0, -1, 1)
        val data = PortablePosition.bookmark(mark)
        assertEquals(-1, PortablePosition.bookmark(data, ref).sequence)
        data.remove("sequence")
        assertEquals(-1, PortablePosition.bookmark(data, ref).sequence)
        for (sequence in listOf(0, 7, Int.MAX_VALUE)) {
            data.put("sequence", sequence)
            assertEquals(sequence, PortablePosition.bookmark(data, ref).sequence)
        }
    }

    @Test fun galleryAndComicPositionsUseViewportWidthsWhilePdfAndDjvuUsePageFractions() {
        for (name in listOf("image.png", "animation.gif", "clip.mp4", "comic.cbz", "comic.cbr", "book.pdf", "book.djvu")) {
            val ref = DocRef("file:///$name").apply {
                this.name = name; pdfZoom = 4f; pdfX = 2.5f; pdfOffset = .4f
                pageHalf = 2; pageHalfOrder = 1; pageZoomMode = "free"
            }
            val restored = PortablePosition.read(PortablePosition.write(ref), ref)
            assertEquals(name, if (name.endsWith(".pdf") || name.endsWith(".djvu")) 1f else 2.5f, restored.pdfX, .0001f)
            assertEquals(.4f, restored.pdfOffset, .0001f)
            assertEquals(2, restored.pageHalf); assertEquals(1, restored.pageHalfOrder)
        }
    }

    @Test fun panIsLimitedByZoomAndNeverAllowedInThumbnailsOrAnUnzoomedGallery() {
        val ref = DocRef("file:///image.png").apply { name = "image.png" }
        for ((zoom, limit) in listOf(.33f to 0f, 1f to 0f, 1.5f to .5f, 4f to 3f)) {
            val data = JSONObject().put("zoom", zoom).put("horizontalOffset", 100)
            assertEquals(limit, PortablePosition.read(data, ref).pdfX, .0001f)
            data.put("horizontalOffset", -100)
            assertEquals(0f, PortablePosition.read(data, ref).pdfX, .0001f)
        }
    }

    @Test fun scaleUsesTheCanvasLimitsAndNonFiniteValuesCannotProduceInvalidGeometry() {
        val ref = DocRef("file:///book.pdf").apply { name = "book.pdf" }
        assertEquals(PageZoom.MIN, PortablePosition.read(JSONObject().put("zoom", 0), ref).pdfZoom, 0f)
        assertEquals(PageZoom.MAX, PortablePosition.read(JSONObject().put("zoom", 1000), ref).pdfZoom, 0f)
        val invalid = JSONObject().put("zoom", "Infinity").put("horizontalOffset", "NaN").put("offset", "NaN")
        val restored = PortablePosition.read(invalid, ref)
        assertEquals(1f, restored.pdfZoom, 0f)
        assertEquals(0f, restored.pdfX, 0f); assertEquals(0f, restored.pdfOffset, 0f)
    }
}
