package app.reader404.formats

import android.graphics.Bitmap
import android.graphics.RectF
import app.reader404.reader.PageSequence
import java.util.function.BooleanSupplier

/** Rendering/search projection; source offsets and native document ownership stay unchanged. */
internal class SpreadPdfEngine(val source: PdfEngine, val sequence: PageSequence) : PdfEngine {
    private val sourceSizes = source.sizes()
    private val sizes = object : AbstractList<PdfEngine.PageSize>() {
        override val size get() = sequence.size
        override fun get(index: Int): PdfEngine.PageSize {
            val part = sequence.part(index)
            val original = sourceSizes[part.source]
            return if (part.half == 0) original else PdfEngine.PageSize(kotlin.math.ceil(original.width * part.width.toDouble()).toInt().coerceAtLeast(1), original.height)
        }
    }
    private fun region(part: PageSequence.Part) = RectF(part.left, 0f, part.left + part.width, 1f)
    private fun local(part: PageSequence.Part, box: RectF): RectF? {
        val clipped = RectF(box)
        if (!clipped.intersect(region(part))) return null
        clipped.left = (clipped.left - part.left) / part.width
        clipped.right = (clipped.right - part.left) / part.width
        return clipped
    }
    override fun sizes(): List<PdfEngine.PageSize> = sizes
    override fun title() = source.title()
    override fun outline() = source.outline().map { it.copy(page = sequence.index(it.page)) }
    override fun render(page: Int, width: Int, height: Int, left: Int, top: Int,
        tileWidth: Int, tileHeight: Int): Bitmap {
        val part = sequence.part(page)
        val fullWidth = if (part.half == 0) width else kotlin.math.round(width / part.width).toInt().coerceAtLeast(width)
        return source.render(part.source, fullWidth, height,
            left + kotlin.math.round(fullWidth * part.left).toInt(), top, tileWidth, tileHeight)
    }
    override fun links(page: Int): List<PdfEngine.Link> {
        val part = sequence.part(page)
        return source.links(part.source).mapNotNull { link ->
            local(part, link.bounds)?.let { link.copy(bounds = it, page = link.page?.let(sequence::index)) }
        }
    }
    override fun search(page: Int, query: String, cancelled: BooleanSupplier): List<PdfEngine.Match> {
        val part = sequence.part(page)
        return source.search(part.source, query, cancelled).filter { match ->
            if (cancelled.asBoolean) return emptyList()
            val box = source.bounds(match).firstOrNull { !it.isEmpty }
            val target = if (box == null) sequence.index(part.source)
                else sequence.index(part.source, if (box.centerX() < sequence.cut(part.source)) 1 else 2)
            target == page
        }.map { it.copy(page = page) }
    }
    override fun bounds(match: PdfEngine.Match): List<RectF> {
        val part = sequence.part(match.page)
        return source.bounds(match.copy(page = part.source)).mapNotNull { local(part, it) }
    }
    override fun select(page: Int, x: Float, y: Float, anchor: Int?): PdfEngine.Selection? {
        val part = sequence.part(page)
        val selected = source.select(part.source, part.left + x * part.width, y, anchor) ?: return null
        return selected.copy(page = page,
            text = if (part.half == 0) selected.text else source.textRegion(part.source, region(part), selected.start, selected.end),
            bounds = selected.bounds.mapNotNull { local(part, it) })
    }
    override fun text(page: Int): String = text(page, BooleanSupplier { false })
    override fun text(page: Int, cancelled: BooleanSupplier): String {
        val part = sequence.part(page)
        return if (part.half == 0) source.text(part.source, cancelled)
        else source.textRegion(part.source, region(part), cancelled = cancelled)
    }
    // The document lease owns the native engine. This projection owns no native resources.
    override fun close() {}
}
