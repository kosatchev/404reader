package app.reader404.formats

import android.graphics.Bitmap
import android.graphics.RectF
import java.util.function.BooleanSupplier

/** Coordinates are normalized to the rendered page (0..1). */
internal interface PdfEngine : AutoCloseable {
    @JvmRecord data class PageSize(val width: Int, val height: Int)

    @JvmRecord data class Outline(val title: String, val page: Int, val depth: Int)

    @JvmRecord data class Link(val bounds: RectF, val page: Int?, val uri: String?)

    @JvmRecord
    data class Match(val page: Int, val start: Int, val count: Int, val ocr: Boolean) {
        constructor(page: Int, start: Int, count: Int) : this(page, start, count, false)
    }

    @JvmRecord
    data class Selection(
        val page: Int,
        val start: Int,
        val end: Int,
        val text: String,
        val bounds: List<RectF>,
    )

    fun sizes(): List<PageSize>

    fun title(): String

    fun outline(): List<Outline>

    fun render(
        page: Int,
        width: Int,
        height: Int,
        left: Int,
        top: Int,
        tileWidth: Int,
        tileHeight: Int,
    ): Bitmap

    fun links(page: Int): List<Link>

    fun search(page: Int, query: String, cancelled: BooleanSupplier): List<Match>

    /** Changes whenever the text/geometry layer is replaced; native documents are immutable. */
    fun textVersion(): Any = 0L

    fun bounds(match: Match): List<RectF>

    fun select(page: Int, x: Float, y: Float, anchor: Int?): Selection?

    fun text(page: Int): String

    fun text(page: Int, cancelled: BooleanSupplier): String {
        if (cancelled.asBoolean) throw java.util.concurrent.CancellationException()
        return text(page)
    }

    fun textRegion(page: Int, area: RectF, start: Int = 0, end: Int = Int.MAX_VALUE,
        cancelled: BooleanSupplier = BooleanSupplier { false }): String =
        PdfTextRegion.extract(text(page, cancelled), area, start, end, cancelled) { at, count -> bounds(Match(page, at, count)) }

    override fun close()
}
