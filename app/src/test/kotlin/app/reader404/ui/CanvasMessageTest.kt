package app.reader404.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CanvasMessageTest {
    private fun render(text: String, cell: RectF, viewport: RectF = RectF(0f, 0f, 240f, 220f)): List<Pair<Int, Int>> {
        val bitmap = Bitmap.createBitmap(240, 220, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 18f }
            CanvasMessage.draw(Canvas(bitmap), text, cell, viewport, paint, 8f)
            return buildList {
                for (y in 0 until bitmap.height) for (x in 0 until bitmap.width)
                    if (bitmap.getPixel(x, y) != Color.WHITE) add(x to y)
            }
        } finally { bitmap.recycle() }
    }

    @Test fun longPageErrorsWrapAndRemainInsideTheirOwnThumbnail() {
        for (text in listOf(
            "Could not read this comic archive or one of its pages.",
            "Не удалось прочитать архив комикса или одну из его страниц.",
        )) {
            val ink = render(text, RectF(30f, 20f, 190f, 190f))
            assertTrue(ink.isNotEmpty())
            assertTrue(ink.all { (x, y) -> x in 38 until 182 && y in 28 until 182 })
            assertTrue("The full error must use several lines", ink.maxOf { it.second } - ink.minOf { it.second } > 36)
        }
    }

    @Test fun anOversizedOrPannedPageKeepsTheErrorInsideTheVisibleViewport() {
        val ink = render("This comic exceeds the archive, page or memory limits.", RectF(-300f, -50f, 500f, 400f))
        assertTrue(ink.isNotEmpty())
        assertTrue(ink.all { (x, y) -> x in 8 until 232 && y in 8 until 212 })
    }

    @Test fun theReaderViewportCanBeSmallerThanTheBackingCanvas() {
        val ink = render("Could not read this comic archive or one of its pages.",
            RectF(-300f, -50f, 500f, 400f), RectF(20f, 30f, 180f, 180f))
        assertTrue(ink.isNotEmpty())
        assertTrue(ink.all { (x, y) -> x in 28 until 172 && y in 38 until 172 })
    }
}
