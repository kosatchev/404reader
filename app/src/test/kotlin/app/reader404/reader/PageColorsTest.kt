package app.reader404.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import app.reader404.storage.DocRef
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class PageColorsTest {
    private fun near(expected: Int, actual: Int, tolerance: Int = 2) {
        for (shift in intArrayOf(24, 16, 8, 0))
            assertEquals("channel $shift", (expected ushr shift and 255).toDouble(),
                (actual ushr shift and 255).toDouble(), tolerance.toDouble())
    }

    @Test
    fun everyThemeMapsPaperInkAndMidtonesWithoutChangingSourcePixels() {
        val input = Bitmap.createBitmap(5, 1, Bitmap.Config.ARGB_8888)
        val source = intArrayOf(Color.BLACK, Color.rgb(64, 64, 64), Color.GRAY,
            Color.rgb(192, 192, 192), Color.WHITE)
        input.setPixels(source, 0, 5, 0, 0, 5, 1)
        for (theme in ReadingTheme.entries) for (dark in listOf(false, true)) {
            val palette = theme.palette(AppPalette.forMode(dark))
            val colors = PageColors(palette)
            val output = Bitmap.createBitmap(5, 1, Bitmap.Config.ARGB_8888)
            Canvas(output).drawBitmap(input, 0f, 0f, Paint().apply { colorFilter = colors.filter })
            for (i in source.indices) {
                val level = Color.red(source[i]) / 255f
                fun blend(ink: Int, paper: Int) = (ink + (paper - ink) * level).toInt()
                near(Color.rgb(blend(Color.red(palette.foreground), Color.red(palette.background)),
                    blend(Color.green(palette.foreground), Color.green(palette.background)),
                    blend(Color.blue(palette.foreground), Color.blue(palette.background))), output.getPixel(i, 0))
                assertEquals(source[i], input.getPixel(i, 0))
            }
            output.recycle()
        }
        input.recycle()
    }

    @Test
    fun transparencyIsPreservedAndColoredPicturesUseLuminance() {
        val input = Bitmap.createBitmap(3, 1, Bitmap.Config.ARGB_8888)
        input.setPixel(0, 0, Color.TRANSPARENT)
        input.setPixel(1, 0, Color.argb(128, 0, 0, 0))
        input.setPixel(2, 0, Color.RED)
        val output = Bitmap.createBitmap(3, 1, Bitmap.Config.ARGB_8888)
        val colors = PageColors(ReadingTheme.PAPER_BLUE.palette(AppPalette.forMode(false)))
        Canvas(output).drawBitmap(input, 0f, 0f, Paint().apply { colorFilter = colors.filter })
        assertEquals(0, Color.alpha(output.getPixel(0, 0)))
        near((colors.foreground and 0x00ffffff) or (128 shl 24), output.getPixel(1, 0))
        val red = output.getPixel(2, 0)
        assertEquals(255, Color.alpha(red))
        assertNotEquals(Color.RED, red)
        assertTrue(Color.red(red) in Color.red(colors.foreground)..Color.red(colors.background))
        input.recycle()
        output.recycle()
    }

    @Test
    fun monochromeDetectionIncludesWarmPaperAndRejectsColour() {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        for (color in listOf(Color.WHITE, Color.BLACK, Color.GRAY, Color.rgb(245, 235, 215))) {
            bitmap.eraseColor(color)
            assertTrue(PageColors.monochrome(bitmap))
        }
        bitmap.eraseColor(Color.RED)
        assertFalse(PageColors.monochrome(bitmap))
        bitmap.recycle()
    }

    @Test
    fun scopesAreOffByDefaultIndependentAndConservativeBeforeClassification() {
        val prefs = org.robolectric.RuntimeEnvironment.getApplication().getSharedPreferences("theme-scopes", 0)
        prefs.edit().clear().commit()
        assertEquals(PageThemeScope.OFF, PageThemeScope.selected(prefs, PageThemeScope.DOCUMENTS))
        assertEquals(PageThemeScope.OFF, PageThemeScope.selected(prefs, PageThemeScope.IMAGES))
        prefs.edit().putInt(PageThemeScope.IMAGES, PageThemeScope.MONOCHROME.ordinal).commit()
        assertEquals(PageThemeScope.OFF, PageThemeScope.selected(prefs, PageThemeScope.DOCUMENTS))
        assertTrue(PageThemeScope.MONOCHROME.accepts(true))
        assertFalse(PageThemeScope.MONOCHROME.accepts(false))
        assertFalse(PageThemeScope.MONOCHROME.accepts(null))
        assertTrue(PageThemeScope.ALL.accepts(false))
    }
}
