package app.reader404.formats

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import app.reader404.formats.PdfEngine.Link
import app.reader404.formats.PdfEngine.Match
import app.reader404.formats.PdfEngine.Outline
import app.reader404.formats.PdfEngine.PageSize
import app.reader404.formats.PdfEngine.Selection
import io.legere.pdfiumandroid.PdfDocument
import io.legere.pdfiumandroid.PdfPage
import io.legere.pdfiumandroid.PdfTextPage
import io.legere.pdfiumandroid.PdfiumCore
import io.legere.pdfiumandroid.api.Bookmark
import io.legere.pdfiumandroid.api.PdfPasswordException
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.function.BooleanSupplier
import kotlin.math.max
import kotlin.math.min

internal class PdfiumEngine @Throws(IOException::class) constructor(file: File, password: String?) :
    PdfEngine {
    private val document: PdfDocument
    private val sizes = ArrayList<PageSize>()
    private val outline = ArrayList<Outline>()
    private val title: String
    private var closed = false

    init {
        val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        var opened: PdfDocument? = null
        try {
            opened = openCore().newDocument(fd, password)
            val count = opened.getPageCount()
            if (count < 1 || count > MAX_PAGES) throw IOException("pdf_pages_limit")
            for (size in opened.getPageSizes(72)) {
                if (size.width <= 0 || size.height <= 0) throw IOException("pdf_invalid")
                sizes.add(PageSize(size.width, size.height))
            }
            title = opened.getDocumentMeta().title?.trim { it <= ' ' } ?: ""
            flatten(opened.getTableOfContents(), 0)
            document = opened
        } catch (e: Throwable) {
            opened?.close()
            fd.close()
            when (e) {
                is PdfPasswordException -> throw IOException("pdf_password")
                is IOException -> throw e
                is Error -> throw e
                else -> throw IOException("pdf_invalid", e)
            }
        }
    }

    private fun flatten(bookmarks: List<Bookmark>, depth: Int) {
        if (depth > 32 || outline.size >= 10000) return
        for (bookmark in bookmarks) {
            if (outline.size >= 10000) return
            val page = bookmark.pageIdx
            if (page >= 0 && page < sizes.size)
                outline.add(Outline(bookmark.title ?: "", page.toInt(), depth))
            flatten(bookmark.children, depth + 1)
        }
    }

    private fun page(index: Int): PdfPage {
        check(!closed) { "closed" }
        return document.openPage(index) ?: error("page")
    }

    override fun sizes(): List<PageSize> = Collections.unmodifiableList(sizes)

    override fun title(): String = title

    override fun outline(): List<Outline> = Collections.unmodifiableList(outline)

    @Synchronized
    override fun render(
        page: Int,
        width: Int,
        height: Int,
        left: Int,
        top: Int,
        tileWidth: Int,
        tileHeight: Int,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(tileWidth, tileHeight, Bitmap.Config.ARGB_8888)
        try {
            page(page).use {
                it.renderPageBitmap(
                    bitmap,
                    -left,
                    -top,
                    width,
                    height,
                    true,
                    false,
                    Color.WHITE,
                    Color.WHITE,
                )
            }
            return bitmap
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }

    private fun normalized(page: PdfPage, rect: RectF): RectF {
        val r = page.mapRectToDevice(0, 0, 100000, 100000, 0, rect)
        return RectF(
            min(r.left, r.right) / 100000f,
            min(r.top, r.bottom) / 100000f,
            max(r.left, r.right) / 100000f,
            max(r.top, r.bottom) / 100000f,
        )
    }

    @Synchronized
    override fun links(page: Int): List<Link> {
        val result = ArrayList<Link>()
        page(page).use { p ->
            for (link in p.getPageLinks()) result.add(
                Link(normalized(p, link.bounds), link.destPageIdx, link.uri)
            )
        }
        return result
    }

    @Synchronized
    override fun search(page: Int, query: String, cancelled: BooleanSupplier): List<Match> {
        val result = ArrayList<Match>()
        page(page).use { p ->
            p.openTextPage().use { text ->
                text.findStart(query, emptySet(), 0).use { find ->
                    if (find != null)
                        while (!cancelled.asBoolean && find.findNext()) {
                            result.add(Match(page, find.getSchResultIndex(), find.getSchCount()))
                            if (result.size >= 100000) break
                        }
                }
            }
        }
        return result
    }

    private fun boxes(p: PdfPage, text: PdfTextPage, start: Int, count: Int): List<RectF> {
        val result = ArrayList<RectF>()
        val n = text.textPageCountRects(start, count)
        for (i in 0 until min(n, 10000)) text.textPageGetRect(i)?.let {
            result.add(normalized(p, it))
        }
        return result
    }

    @Synchronized
    override fun bounds(match: Match): List<RectF> =
        page(match.page).use { p ->
            p.openTextPage().use { boxes(p, it, match.start, match.count) }
        }

    private fun text(page: PdfTextPage): String {
        val count = page.textPageCountChars()
        check(count <= MAX_PAGE_TEXT) { "pdf_text_limit" }
        return page.textPageGetText(0, count) ?: ""
    }

    @Synchronized
    override fun text(page: Int): String = page(page).use { p -> p.openTextPage().use { text(it) } }

    @Synchronized
    override fun textRegion(page: Int, area: RectF, start: Int, end: Int, cancelled: BooleanSupplier): String = page(page).use { p ->
        p.openTextPage().use { value ->
            PdfTextRegion.extract(text(value), area, start, end, cancelled) { at, count -> boxes(p, value, at, count) }
        }
    }

    @Synchronized
    override fun select(page: Int, x: Float, y: Float, anchor: Int?): Selection? =
        page(page).use { p ->
            p.openTextPage().use { text ->
                val point =
                    p.mapDeviceCoordsToPage(
                        0,
                        0,
                        100000,
                        100000,
                        0,
                        Math.round(x * 100000),
                        Math.round(y * 100000),
                    )
                val at =
                    text.textPageGetCharIndexAtPos(
                        point.x.toDouble(),
                        point.y.toDouble(),
                        10.0,
                        10.0,
                    )
                val count = text.textPageCountChars()
                if (at < 0 || at >= count) return null
                var start = at
                var end = at + 1
                if (anchor != null) {
                    start = min(max(0, anchor), at)
                    end = min(count, max(anchor, at) + 1)
                } else {
                    while (
                        start > 0 &&
                            at - start < 1000 &&
                            Character.isLetterOrDigit(text.textPageGetUnicode(start - 1))
                    ) start--
                    while (
                        end < count &&
                            end - at < 1000 &&
                            Character.isLetterOrDigit(text.textPageGetUnicode(end))
                    ) end++
                }
                check(end - start <= MAX_PAGE_TEXT) { "pdf_text_limit" }
                Selection(
                    page,
                    start,
                    end,
                    text.textPageGetText(start, end - start) ?: "",
                    boxes(p, text, start, end - start),
                )
            }
        }

    @Synchronized
    override fun close() {
        if (!closed) {
            closed = true
            document.close()
        }
    }

    companion object {
        const val MAX_PAGES = 10000
        const val MAX_PAGE_TEXT = 500000

        @Throws(IOException::class)
        private fun openCore(): PdfiumCore =
            try {
                PdfiumCore()
            } catch (failure: RuntimeException) {
                throw IOException("pdf_engine", failure)
            } catch (failure: LinkageError) {
                throw IOException("pdf_engine", failure)
            }
    }
}
