package app.reader404.formats

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import app.reader404.reader.PageSequence
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.function.BooleanSupplier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class SpreadPdfEngineTest {
    class Source : PdfEngine {
        val value = "LeftTitle RightTitle\nLeftBody RightBody"
        var request = emptyList<Int>()
        var selectedX = 0f
        var closed = false
        override fun sizes() = listOf(PdfEngine.PageSize(1200, 800), PdfEngine.PageSize(600, 800))
        override fun title() = "Two-page document"
        override fun outline() = listOf(PdfEngine.Outline("Second source", 1, 0))
        override fun render(page: Int, width: Int, height: Int, left: Int, top: Int, tileWidth: Int, tileHeight: Int): Bitmap {
            request = listOf(page, width, height, left, top, tileWidth, tileHeight)
            return Bitmap.createBitmap(tileWidth, tileHeight, Bitmap.Config.ARGB_8888).apply {
                eraseColor(if (left < width / 2) Color.RED else Color.BLUE)
            }
        }
        override fun links(page: Int) = listOf(
            PdfEngine.Link(RectF(.05f, .1f, .2f, .2f), 1, null),
            PdfEngine.Link(RectF(.7f, .1f, .9f, .2f), null, "https://example.org"))
        override fun search(page: Int, query: String, cancelled: BooleanSupplier): List<PdfEngine.Match> =
            Regex("\\S+").findAll(value).filter { it.value.contains(query) }
                .map { PdfEngine.Match(page, it.range.first, it.value.length, true) }.toList()
        override fun bounds(match: PdfEngine.Match): List<RectF> {
            val right = value.substring(match.start, (match.start + match.count).coerceAtMost(value.length)).startsWith("Right")
            return listOf(RectF(if (right) .6f else .1f, if (match.start > 20) .5f else .1f,
                if (right) .9f else .4f, if (match.start > 20) .6f else .2f))
        }
        override fun select(page: Int, x: Float, y: Float, anchor: Int?): PdfEngine.Selection {
            selectedX = x
            return PdfEngine.Selection(page, 0, value.length, value, listOf(RectF(.1f, .1f, .9f, .6f)))
        }
        override fun text(page: Int) = value
        override fun close() { closed = true }
    }
    private fun projection(mode: PageSequence.Mode = PageSequence.Mode.LEFT_FIRST): SpreadPdfEngine =
        SpreadPdfEngine(Source(), PageSequence.create(2, mode) { it == 1 })

    @Test fun renderingRequestsOnlyTheSelectedHalfAndKeepsAnExcludedCoverWhole() {
        val engine = projection()
        assertEquals(3, engine.sizes().size)
        assertEquals(PdfEngine.PageSize(600, 800), engine.sizes()[0])
        val bitmap = engine.render(1, 300, 400, 20, 10, 100, 120)
        assertEquals(listOf(0, 600, 400, 320, 10, 100, 120), (engine.source as Source).request)
        assertEquals(Color.BLUE, bitmap.getPixel(0, 0))
        bitmap.recycle()
        engine.render(2, 300, 400, 0, 0, 30, 40).recycle()
        assertEquals(listOf(1, 300, 400, 0, 0, 30, 40), engine.source.request)
    }
    @Test fun textAndOcrSearchAreSeparatedWithoutDuplicatingResultsOrChangingSourceOffsets() {
        val engine = projection()
        assertEquals("LeftTitle\nLeftBody", engine.text(0))
        assertEquals("RightTitle\nRightBody", engine.text(1))
        val left = engine.search(0, "Title", BooleanSupplier { false })
        val right = engine.search(1, "Title", BooleanSupplier { false })
        assertEquals(1, left.size); assertEquals(1, right.size)
        assertEquals(0, left.single().page); assertEquals(1, right.single().page)
        assertEquals(10, right.single().start)
        assertTrue(right.single().ocr)
        assertEquals(.2f, engine.bounds(right.single()).single().left, .0001f)
    }
    @Test fun rightToLeftChangesPageOrderAndDestinationsButNotTheSourceGeometry() {
        val engine = projection(PageSequence.Mode.RIGHT_FIRST)
        assertEquals("RightTitle\nRightBody", engine.text(0))
        assertEquals("LeftTitle\nLeftBody", engine.text(1))
        assertEquals("https://example.org", engine.links(0).single().uri)
        assertEquals(2, engine.links(1).single().page)
        assertEquals(2, engine.outline().single().page)
    }
    @Test fun selectionConvertsCoordinatesAndCopiesOnlyWordsFromTheVisibleHalf() {
        val engine = projection()
        val selection = engine.select(1, .2f, .3f, null)!!
        assertEquals(.6f, (engine.source as Source).selectedX, .0001f)
        assertEquals("RightTitle\nRightBody", selection.text)
        assertEquals(1, selection.page)
        assertTrue(selection.bounds.all { it.left >= 0f && it.right <= 1f })
        assertEquals("Right", engine.source.textRegion(0, RectF(.5f, 0f, 1f, 1f), 10, 15))
    }
    @Test fun marginDetectionTreatsTheTwoHalvesIndependently() {
        val bitmap = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        for (y in 30..100) for (x in 20..170) bitmap.setPixel(x, y, Color.BLACK)
        for (y in 170..270) for (x in 230..370) bitmap.setPixel(x, y, Color.BLACK)
        val left = PdfMargins.detect(bitmap, PdfMargins.Bounds(0f, 0f, .5f, 1f))
        val right = PdfMargins.detect(bitmap, PdfMargins.Bounds(.5f, 0f, 1f, 1f))
        assertTrue(left.bottom < .4f)
        assertTrue(right.top > .5f)
        assertTrue(left.right <= .5f && right.left >= .5f)
        bitmap.recycle()
    }
    @Test fun asymmetricBoundaryIsUsedByRenderingSelectionAndText() {
        val sequence = PageSequence.create(2, PageSequence.Mode.LEFT_FIRST).withCut(0, .55f)
        val engine = SpreadPdfEngine(Source(), sequence)
        assertEquals(660, engine.sizes()[0].width)
        engine.render(1, 270, 400, 0, 0, 40, 40).recycle()
        assertEquals(listOf(0, 600, 400, 330, 0, 40, 40), (engine.source as Source).request)
        engine.select(1, .2f, .3f, null)
        assertEquals(.64f, engine.source.selectedX, .0001f)
        assertEquals("RightTitle\nRightBody", engine.text(1))
    }
    @Test fun closingTheProjectionDoesNotCloseTheSharedNativeDocument() {
        val engine = projection()
        engine.close()
        assertFalse((engine.source as Source).closed)
        engine.source.close()
        assertTrue(engine.source.closed)
    }
    @Test fun oddWidthPreviewNeverMovesTheFixedCentreBoundary() {
        val bitmap = Bitmap.createBitmap(257, 300, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        for (y in 50..250) for (x in 128..200) bitmap.setPixel(x, y, Color.BLACK)
        val right = PdfMargins.detect(bitmap, PdfMargins.Bounds(.5f, 0f, 1f, 1f))
        assertTrue(right.left >= .5f)
        bitmap.recycle()
    }
    @Test(expected = java.util.concurrent.CancellationException::class)
    fun obsoletePageTextCanStopBeforeExtractingAllWords() {
        projection().text(1, BooleanSupplier { true })
    }
}
