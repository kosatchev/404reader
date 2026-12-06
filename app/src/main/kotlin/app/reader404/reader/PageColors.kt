package app.reader404.reader

import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Bitmap

/** Display-only luminance mapping. Original pixels remain available to crop, OCR and caches. */
internal class PageColors @JvmOverloads constructor(palette: AppPalette, val scope: PageThemeScope = PageThemeScope.ALL) {
    val background = palette.background
    val foreground = palette.foreground
    val filter = ColorMatrixColorFilter(matrix(background, foreground))
    fun accepts(monochrome: Boolean?) = scope.accepts(monochrome)

    companion object {
        @JvmStatic
        @JvmOverloads
        fun monochrome(bitmap: Bitmap, area: android.graphics.RectF = android.graphics.RectF(0f, 0f, 1f, 1f)): Boolean {
            var samples = 0
            var colored = 0
            val columns = minOf(32, bitmap.width)
            val rows = minOf(32, bitmap.height)
            for (row in 0 until rows) for (column in 0 until columns) {
                val pixel = bitmap.getPixel(((area.left + (column + .5f) * area.width() / columns) * bitmap.width).toInt().coerceIn(0, bitmap.width - 1),
                    ((area.top + (row + .5f) * area.height() / rows) * bitmap.height).toInt().coerceIn(0, bitmap.height - 1))
                if (Color.alpha(pixel) < 128) continue
                val red = Color.red(pixel); val green = Color.green(pixel); val blue = Color.blue(pixel)
                if (maxOf(red, green, blue) - minOf(red, green, blue) > 36) colored++
                samples++
            }
            return samples == 0 || colored <= samples * .025f
        }

        internal fun matrix(background: Int, foreground: Int): FloatArray {
            val matrix = FloatArray(20)
            val weights = floatArrayOf(.2126f, .7152f, .0722f)
            val paper = intArrayOf(Color.red(background), Color.green(background), Color.blue(background))
            val ink = intArrayOf(Color.red(foreground), Color.green(foreground), Color.blue(foreground))
            for (channel in 0..2) {
                val span = (paper[channel] - ink[channel]) / 255f
                for (component in 0..2) matrix[channel * 5 + component] = span * weights[component]
                matrix[channel * 5 + 4] = ink[channel].toFloat()
            }
            matrix[18] = 1f
            return matrix
        }
    }
}
