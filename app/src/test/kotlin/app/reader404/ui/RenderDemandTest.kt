package app.reader404.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import app.reader404.formats.PdfEngine
import app.reader404.formats.PdfReadMode
import app.reader404.reader.AppPalette
import app.reader404.storage.DocRef
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class RenderDemandTest {
    private class Host : PdfCanvas.Host {
        val requested = ArrayList<PdfCanvas.Tile>()
        override fun tile(tile: PdfCanvas.Tile) { requested.add(tile) }
        override fun preview(page: Int) {}
        override fun crop(page: Int) {}
        override fun openPage(page: Int) {}
        override fun pageChanged(page: Int) {}
        override fun tap(page: Int, x: Float, y: Float) {}
        override fun select(page: Int, x: Float, y: Float, anchor: Int?) {}
    }
    @Test fun rapidZoomAndNavigationDropStaleRastersWithoutGrowingTheCache() {
        val host = Host()
        val canvas = PdfCanvas(ApplicationProvider.getApplicationContext(),
            List(10000) { PdfEngine.PageSize(600, 800) }, DocRef("file:///large.pdf"),
            AppPalette.forMode(false), host, 3, false, PdfReadMode.CONTINUOUS)
        val target = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        canvas.resize(360,640)
        var discarded = 0
        try {
            repeat(50) { step ->
                canvas.go((step * 197) % 10000, 0f)
                canvas.setZoom(if (step % 2 == 0) 2f else 1f, 180f, 320f)
                canvas.draw(Canvas(target))
                assertTrue(canvas.pending.size <= 48)
                val old = host.requested.toList(); host.requested.clear()
                canvas.go((step * 197 + 97) % 10000, 0f)
                canvas.draw(Canvas(target))
                for (tile in old) {
                    val image = Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888)
                    val wanted = canvas.wanted(tile)
                    canvas.tileReady(tile, image)
                    if (!wanted) { assertTrue(image.isRecycled); assertNull(canvas.tiles.get(tile)); discarded++ }
                }
                assertTrue(canvas.tileKeys.size() <= 512)
                assertTrue(canvas.tiles.size() <= canvas.tiles.maxSize())
            }
            assertTrue(discarded > 0)
            canvas.wantedPages = emptySet()
            val preview = Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888)
            canvas.previewPending.add(0); canvas.previewReady(0,preview,false)
            assertTrue(preview.isRecycled); assertFalse(canvas.previewPending.contains(0))
            assertNull(canvas.previews.get(0))
        } finally { target.recycle(); canvas.close() }
    }
}
