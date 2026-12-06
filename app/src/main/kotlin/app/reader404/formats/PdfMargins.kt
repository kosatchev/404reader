package app.reader404.formats

import android.graphics.Bitmap
import android.graphics.Color
import java.lang.Math
import java.util.Arrays
import kotlin.math.*

internal object PdfMargins {
    @JvmStatic
    @JvmOverloads
    fun detect(image: Bitmap, area: Bounds = Bounds.FULL): PdfMargins.Bounds {
        val x0 = (area.left * image.width).toInt().coerceIn(0, image.width - 1)
        val y0 = (area.top * image.height).toInt().coerceIn(0, image.height - 1)
        val w = (area.right * image.width).toInt().coerceIn(x0 + 1, image.width) - x0
        val h = (area.bottom * image.height).toInt().coerceIn(y0 + 1, image.height) - y0
        if (w < 16 || h < 16) return area
        val pixels: IntArray = IntArray(w * h)
        image.getPixels(pixels, 0, w, x0, y0, w, h)
        val red: IntArray = IntArray(36)
        val green: IntArray = IntArray(36)
        val blue: IntArray = IntArray(36)
        var n: Int = 0
        for (cy in intArrayOf(0, h - 3)) for (cx in intArrayOf(0, w - 3)) for (y in
            cy until cy + 3) for (x in cx until cx + 3) {
            val color: Int = pixels[y * w + x]
            red[n] = Color.red(color)
            green[n] = Color.green(color)
            blue[n] = Color.blue(color)
            n++
        }
        Arrays.sort(red)
        Arrays.sort(green)
        Arrays.sort(blue)
        val r: Int = red[n / 2]
        val g: Int = green[n / 2]
        val b: Int = blue[n / 2]
        // Dark, colored or full-bleed corners are not confidently empty paper.
        if (
            min(r, min(g, b)) < 190 ||
                red[n - 1] - red[0] > 32 ||
                green[n - 1] - green[0] > 32 ||
                blue[n - 1] - blue[0] > 32
        )
            return area
        var left: Int = w
        var right: Int = -1
        var top: Int = h
        var bottom: Int = -1
        var ink: Int = 0
        for (y in 0 until h) for (x in 0 until w) {
            val color: Int = pixels[y * w + x]
            if (Color.alpha(color) < 128) continue
            if (
                max(
                    abs(Color.red(color) - r),
                    max(abs(Color.green(color) - g), abs(Color.blue(color) - b)),
                ) <= 12
            )
                continue
            left = min(left, x)
            right = max(right, x)
            top = min(top, y)
            bottom = max(bottom, y)
            ink++
        }
        if (ink < 4 || right < left || bottom < top) return area
        val padX: Int = max(2, Math.round(w * .012f))
        val padY: Int = max(2, Math.round(h * .008f))
        left = max(0, left - padX)
        right = min(w, right + 1 + padX)
        top = max(0, top - padY)
        bottom = min(h, bottom + 1 + padY)
        // An isolated page number must not magnify into a huge, nearly empty page.
        if (right - left < w * .2f) {
            val center: Float = (left + right) / 2f
            left = max(0, min(w - Math.round(w * .2f), Math.round(center - w * .1f)))
            right = min(w, left + Math.round(w * .2f))
        }
        if (bottom - top < h * .1f) {
            val center: Float = (top + bottom) / 2f
            top = max(0, min(h - Math.round(h * .1f), Math.round(center - h * .05f)))
            bottom = min(h, top + Math.round(h * .1f))
        }
        return PdfMargins.Bounds(
            max(area.left, (x0 + left) / image.width.toFloat()),
            max(area.top, (y0 + top) / image.height.toFloat()),
            min(area.right, (x0 + right) / image.width.toFloat()),
            min(area.bottom, (y0 + bottom) / image.height.toFloat()),
        )
    }

    @JvmRecord
    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        init {
            require(
                left.isFinite() &&
                    top.isFinite() &&
                    right.isFinite() &&
                    bottom.isFinite() &&
                    left >= 0 &&
                    top >= 0 &&
                    right <= 1 &&
                    bottom <= 1 &&
                    right > left &&
                    bottom > top
            ) {
                "pdf_crop"
            }
        }

        fun width(): Float = right - left

        fun height(): Float = bottom - top

        companion object {
            @JvmField val FULL = Bounds(0f, 0f, 1f, 1f)
        }
    }
}
