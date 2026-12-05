package app.reader404.ui

import android.graphics.RectF

/** One page moves between two rectangles; no raster copies or collection-sized state. */
internal class ThumbnailTransition(val page: Int, from: RectF, to: RectF) {
    data class Cell(val page: Int, val frame: RectF, val content: RectF = frame)
    val from = RectF(from)
    val to = RectF(to)
    var progress = 0f
    var grid: List<Cell> = emptyList()
    var reading: List<Cell> = emptyList()
    var returning = false
    val backgroundAlpha: Int get() = ((1f - progress.coerceIn(0f, 1f)) * 255).toInt()

    fun retarget(target: RectF) {
        val before = rect()
        val p = progress.coerceIn(0f, 1f)
        to.set(target)
        if (p < .9999f) from.set((before.left - p * to.left) / (1f - p),
            (before.top - p * to.top) / (1f - p), (before.right - p * to.right) / (1f - p),
            (before.bottom - p * to.bottom) / (1f - p))
    }

    fun rect(): RectF {
        val p = progress.coerceIn(0f, 1f)
        fun mix(a: Float, b: Float) = a + (b - a) * p
        return RectF(mix(from.left, to.left), mix(from.top, to.top),
            mix(from.right, to.right), mix(from.bottom, to.bottom))
    }
}
