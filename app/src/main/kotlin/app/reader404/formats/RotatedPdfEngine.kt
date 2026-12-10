package app.reader404.formats

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import app.reader404.reader.ContentRotation
import java.util.function.BooleanSupplier

/** Immutable view projection, including tiles and text geometry. The document owns [source]. */
internal class RotatedPdfEngine(val source: PdfEngine, private val landscape: Boolean?) : PdfEngine by source {
    private val sourceSizes = source.sizes()
    fun rotated(page: Int): Boolean {
        val size = sourceSizes[page]
        return landscape != null && ContentRotation.needed(size.width.toFloat(), size.height.toFloat(),
            if (landscape) 2f else 1f, if (landscape) 1f else 2f)
    }
    fun matches(value: Boolean?) = landscape == value
    private val sizes = object : AbstractList<PdfEngine.PageSize>() {
        override val size get() = sourceSizes.size
        override fun get(index: Int): PdfEngine.PageSize = sourceSizes[index].let {
            if (rotated(index)) PdfEngine.PageSize(it.height, it.width) else it
        }
    }
    override fun sizes() = sizes
    override fun render(page: Int, width: Int, height: Int, left: Int, top: Int, tileWidth: Int, tileHeight: Int): Bitmap {
        if (!rotated(page)) return source.render(page, width, height, left, top, tileWidth, tileHeight)
        val original = source.render(page, height, width, top, width - left - tileWidth, tileHeight, tileWidth)
        try {
            val target = Bitmap.createBitmap(tileWidth, tileHeight, Bitmap.Config.ARGB_8888)
            try {
                Canvas(target).apply { translate(tileWidth.toFloat(), 0f); rotate(90f); drawBitmap(original, 0f, 0f, null) }
                return target
            } catch (error: Throwable) { target.recycle(); throw error }
        } finally { original.recycle() }
    }
    override fun links(page: Int) = source.links(page).map {
        if (rotated(page)) it.copy(bounds = ContentRotation.forward(it.bounds)) else it
    }
    override fun bounds(match: PdfEngine.Match) = source.bounds(match).let { boxes ->
        if (rotated(match.page)) boxes.map(ContentRotation::forward) else boxes
    }
    override fun select(page: Int, x: Float, y: Float, anchor: Int?): PdfEngine.Selection? {
        if (!rotated(page)) return source.select(page, x, y, anchor)
        val point = ContentRotation.inverse(x, y)
        return source.select(page, point.x, point.y, anchor)?.let {
            it.copy(bounds = it.bounds.map(ContentRotation::forward))
        }
    }
    override fun textRegion(page: Int, area: RectF, start: Int, end: Int, cancelled: BooleanSupplier) =
        source.textRegion(page, if (rotated(page)) ContentRotation.inverse(area) else area, start, end, cancelled)
    override fun close() {}
}
