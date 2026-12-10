package app.reader404.formats

import android.graphics.RectF
import android.graphics.Bitmap
import android.graphics.Color
import app.reader404.reader.ContentRotation
import app.reader404.reader.PageSequence
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.function.BooleanSupplier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class RotatedPdfEngineTest {
    @Test fun rotationIsChosenOnlyWhenItImprovesFit() {
        assertTrue(ContentRotation.needed(1600f, 900f, 600f, 1000f))
        assertTrue(ContentRotation.needed(900f, 1600f, 1000f, 600f))
        assertFalse(ContentRotation.needed(900f, 1600f, 600f, 1000f))
        assertFalse(ContentRotation.needed(1000f, 1000f, 600f, 1000f))
        assertFalse(ContentRotation.needed(1600f, 900f, 1000f, 1000f))
    }

    @Test fun partialTilesAreRequestedInSourceCoordinatesAndOnlyTheirDimensionsAreSwapped() {
        val source = SpreadPdfEngineTest.Source()
        val view = RotatedPdfEngine(source, false)
        assertEquals(PdfEngine.PageSize(800, 1200), view.sizes()[0])
        assertEquals(PdfEngine.PageSize(600, 800), view.sizes()[1])
        val tile = view.render(0, 400, 600, 30, 70, 80, 110)
        try {
            assertEquals(listOf(0, 600, 400, 70, 290, 110, 80), source.request)
            assertEquals(80, tile.width); assertEquals(110, tile.height)
        } finally { tile.recycle() }
        view.close()
        assertFalse(source.closed)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun aPartialTileIsTurnedClockwiseWithoutMirroringItsPixels() {
        val source = object : PdfEngine by SpreadPdfEngineTest.Source() {
            override fun render(page: Int, width: Int, height: Int, left: Int, top: Int, tileWidth: Int, tileHeight: Int) =
                Bitmap.createBitmap(tileWidth, tileHeight, Bitmap.Config.ARGB_8888).apply {
                    for (y in 0 until tileHeight) for (x in 0 until tileWidth)
                        setPixel(x, y, Color.rgb((left + x) % 256, (top + y) % 256, 42))
                }
        }
        val tile = RotatedPdfEngine(source, false).render(0, 400, 600, 30, 70, 80, 110)
        try {
            assertEquals(Color.rgb(70, 113, 42), tile.getPixel(0, 0))
            assertEquals(Color.rgb(179, 34, 42), tile.getPixel(79, 109))
        } finally { tile.recycle() }
    }

    @Test fun linksSearchAndSelectionsShareTheSameRotationAndKeepTextOffsets() {
        val source = SpreadPdfEngineTest.Source()
        val view = RotatedPdfEngine(source, false)
        val match = view.search(0, "LeftTitle", BooleanSupplier { false }).single()
        assertEquals(0, match.start)
        assertEquals(RectF(.8f, .1f, .9f, .4f), view.bounds(match).single())
        val link = view.links(0).first()
        assertEquals(1, link.page)
        assertEquals(RectF(.8f, .05f, .9f, .2f), link.bounds)
        val selection = requireNotNull(view.select(0, .7f, .25f, null))
        assertEquals(.25f, source.selectedX, .00001f)
        assertEquals(source.value, selection.text)
        val bounds = selection.bounds.single()
        assertEquals(.4f, bounds.left, .00001f)
        assertEquals(.1f, bounds.top, .00001f)
        assertEquals(.9f, bounds.right, .00001f)
        assertEquals(.9f, bounds.bottom, .00001f)
        assertEquals(source.text(0), view.text(0))
    }

    @Test fun spreadHalvesAreRotatedAfterTheirSourceProjection() {
        val source = SpreadPdfEngineTest.Source()
        val spread = SpreadPdfEngine(source, PageSequence.create(2, PageSequence.Mode.LEFT_FIRST))
        val view = RotatedPdfEngine(spread, true)
        assertEquals(PdfEngine.PageSize(800, 600), view.sizes()[0])
        val right = view.search(1, "RightTitle", BooleanSupplier { false }).single()
        assertEquals(10, right.start)
        assertEquals(.8f, view.bounds(right).single().left, .0001f)
        assertTrue(view.text(1).contains("RightTitle"))
        assertFalse(view.text(1).contains("LeftTitle"))
    }
}
