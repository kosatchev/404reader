package app.reader404.formats

import kotlin.math.*

internal class PdfPageLayout
@JvmOverloads
constructor(
    pages: List<PdfEngine.PageSize>,
    width: Float,
    gap: Float,
    columns: Int = 1,
    crops: Array<PdfMargins.Bounds?>? = null,
    paged: Boolean = false,
    activePage: Int = 0,
    labelHeight: Float = 0f,
    maxPageHeight: Float = Float.MAX_VALUE,
) {
    @JvmField val top: FloatArray
    @JvmField val left: FloatArray
    @JvmField val height: FloatArray
    @JvmField val fullWidth: FloatArray
    @JvmField val fullHeight: FloatArray
    @JvmField val pageWidth: FloatArray
    @JvmField val rowTop: FloatArray
    @JvmField val crops: Array<PdfMargins.Bounds>
    @JvmField val width: Float
    @JvmField val span: Float
    @JvmField val total: Float
    @JvmField val gap: Float
    @JvmField val labelHeight: Float
    @JvmField val columns: Int
    @JvmField val activePage: Int
    @JvmField val paged: Boolean

    init {
        this.width = max(1f, width)
        this.gap = gap
        this.columns = max(1, columns)
        this.paged = paged
        this.activePage = max(0, min(pages.size - 1, activePage))
        this.labelHeight = labelHeight
        span = this.width * this.columns + gap * (this.columns - 1)
        val count: Int = pages.size
        top = FloatArray(count)
        left = FloatArray(count)
        height = FloatArray(count)
        fullWidth = FloatArray(count)
        fullHeight = FloatArray(count)
        pageWidth = FloatArray(count)
        this.crops = Array(count) { crops?.get(it) ?: PdfMargins.Bounds.FULL }
        for (p in 0 until count) {
            fullWidth[p] = this.width / this.crops[p].width()
            fullHeight[p] = fullWidth[p] * pages.get(p).height / pages.get(p).width
            height[p] = fullHeight[p] * this.crops[p].height()
            val scale = min(1f, max(1f, maxPageHeight) / height[p].coerceAtLeast(1f))
            fullWidth[p] *= scale
            fullHeight[p] *= scale
            height[p] *= scale
            pageWidth[p] = this.width * scale
            left[p] = (p % this.columns) * (this.width + gap) + (this.width - pageWidth[p]) / 2f
        }
        if (paged) {
            rowTop = floatArrayOf(gap)
            top[this.activePage] = gap
            total = height[this.activePage] + gap * 2
        } else {
            rowTop = FloatArray((count + this.columns - 1) / this.columns)
            var y: Float = gap
            for (row in rowTop.indices) {
                rowTop[row] = y
                var tallest: Float = 0f
                for (p in row * this.columns until min(count, (row + 1) * this.columns)) {
                    top[p] = y
                    tallest = max(tallest, height[p])
                }
                y += tallest + labelHeight + gap
            }
            total = y
        }
    }

    fun rowAt(y: Float): Int {
        var lo: Int = 0
        var hi: Int = rowTop.size - 1
        while (lo < hi) {
            val mid: Int = (lo + hi + 1) / 2
            if (rowTop[mid] <= y) lo = mid else hi = mid - 1
        }
        return lo
    }

    fun pageAt(y: Float): Int {
        return if (paged) activePage else rowAt(y) * columns
    }

    fun lastAt(y: Float): Int {
        return if (paged) activePage else min(top.size - 1, (rowAt(y) + 1) * columns - 1)
    }

    fun closest(x: Float, y: Float): Int {
        if (paged) return activePage
        val column: Int =
            PdfPageLayout.clamp(floor(x / (width + gap)), 0f, (columns - 1).toFloat()).toInt()
        return min(lastAt(y), pageAt(y) + column)
    }

    fun hit(x: Float, y: Float): Int {
        val p: Int = closest(x, y)
        val cellLeft = (p % columns) * (width + gap)
        return if (x >= cellLeft && x <= cellLeft + width && y >= top[p] && y <= top[p] + height[p]) p
        else -1
    }

    companion object {
        @JvmStatic
        fun clamp(value: Float, min: Float, max: Float): Float {
            return if (value.isFinite()) max(min, min(max(min, max), value)) else min
        }
    }
}
