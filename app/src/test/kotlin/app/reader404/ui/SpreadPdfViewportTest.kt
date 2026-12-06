package app.reader404.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.reader404.formats.PdfEngine
import app.reader404.formats.PdfReadMode
import app.reader404.reader.AppPalette
import app.reader404.reader.PageSequence
import app.reader404.reader.PageZoom
import app.reader404.storage.DocRef
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class SpreadPdfViewportTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val host = object : PdfCanvas.Host {
        override fun tile(tile: PdfCanvas.Tile) {}
        override fun preview(page: Int) {}
        override fun crop(page: Int) {}
        override fun openPage(page: Int) {}
        override fun pageChanged(page: Int) {}
        override fun tap(page: Int, x: Float, y: Float) {}
        override fun select(page: Int, x: Float, y: Float, anchor: Int?) {}
    }
    private fun sizes(sequence: PageSequence): List<PdfEngine.PageSize> = (0 until sequence.size).map {
        PdfEngine.PageSize(kotlin.math.ceil(1200 * sequence.part(it).width.toDouble()).toInt(), 800)
    }
    @Test fun automaticSplitRecomputesFitForTheNewPageShape() {
        val before = PageSequence.build(1, PageSequence.Mode.LEFT_FIRST) { it.allWhole() }
        val ref = DocRef("file:///auto.pdf").apply { pageZoomMode = "fit" }
        val canvas = PdfCanvas(context, sizes(before), ref, AppPalette.forMode(false), host, 3, false, PdfReadMode.PAGED, before)
        try {
            canvas.resize(900, 450)
            val oldZoom = canvas.zoom
            val after = before.withCut(0, .56f)
            canvas.reproject(after, sizes(after))
            assertTrue(canvas.zoom < oldZoom)
            assertEquals(canvas.metrics(canvas.currentPage()).factor(PageZoom.Mode.FIT), canvas.zoom, .0001f)
        } finally { canvas.close() }
    }
    @Test fun thumbnailReprojectionKeepsTheSelectedSourceInEveryColumnCount() {
        for (columns in 2..5) for (selected in listOf(0, 4, 8)) {
            val before = PageSequence.build(9, PageSequence.Mode.LEFT_FIRST) { it.allWhole() }
            val ref = DocRef("file:///auto.pdf").apply { pdfPage = selected; pageZoomMode = "grid" }
            val canvas = PdfCanvas(context, sizes(before), ref, AppPalette.forMode(false), host, columns, false, PdfReadMode.CONTINUOUS, before)
            try {
                canvas.resize(400, 700)
                canvas.go(selected, 0f)
                val after = before.withCut(0, .56f)
                canvas.reproject(after, sizes(after))
                val page = canvas.currentPage()
                assertEquals("columns=$columns, source=$selected", selected, after.part(page).source)
                assertEquals(10, canvas.pages.size)
                assertEquals(canvas.layout.top[page - page % columns], canvas.layout.top[page], .001f)
                assertTrue(canvas.layout.top[page] - canvas.sy < 700)
                assertTrue(canvas.layout.top[page] + canvas.layout.height[page] - canvas.sy > 0)
            } finally { canvas.close() }
        }
    }
}
