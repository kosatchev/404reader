package app.reader404.formats

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.function.BooleanSupplier
import org.json.JSONException
import org.json.JSONObject

/** Same normalized page geometry and UTF-16 text offsets as PDF. */
internal class DjvuEngine
@Throws(IOException::class)
constructor(
    private val connection: Transport,
    file: File,
) : PdfEngine {
    interface Transport : AutoCloseable {
        @Throws(IOException::class)
        fun request(operation: Int, input: File?, vararg args: Int): ByteArray

        override fun close()
    }

    private val sizes = ArrayList<PdfEngine.PageSize>()
    private val resolutions = ArrayList<Int>()
    private val outline = ArrayList<PdfEngine.Outline>()
    private val pages = LinkedHashMap<Int, DjvuText.Page>(8, .75f, true)
    @Volatile private var closed = false

    @Throws(IOException::class)
    constructor(context: Context, file: File) : this(adapt(DjvuConnection(context)), file)

    init {
        try {
            val info =
                JSONObject(connection.request(1, file, *IntArray(7)).toString(Charsets.UTF_8))
            val array = info.getJSONArray("sizes")
            if (array.length() !in 1..10000) throw IOException("djvu_limit")
            for (i in 0 until array.length()) {
                val entry = array.getJSONArray(i)
                val w = entry.getInt(0)
                val h = entry.getInt(1)
                if (w < 1 || h < 1) throw IOException("djvu_invalid")
                sizes.add(PdfEngine.PageSize(w, h))
                resolutions.add(entry.optInt(2, 160))
            }
            val toc = info.getJSONArray("outline")
            if (toc.length() > 10000) throw IOException("djvu_limit")
            for (i in 0 until toc.length()) {
                val item = toc.getJSONArray(i)
                val page = item.getInt(1)
                if (page in sizes.indices)
                    outline.add(
                        PdfEngine.Outline(item.getString(0), page, item.getInt(2).coerceIn(0, 32))
                    )
            }
        } catch (failure: JSONException) {
            connection.close()
            throw IOException("djvu_invalid", failure)
        } catch (failure: IllegalArgumentException) {
            connection.close()
            throw IOException("djvu_invalid", failure)
        } catch (failure: IOException) {
            connection.close()
            throw failure
        } catch (failure: RuntimeException) {
            connection.close()
            throw failure
        } catch (failure: Error) {
            connection.close()
            throw failure
        }
    }

    private fun checkPage(page: Int) {
        check(!closed) { "closed" }
        require(page in sizes.indices) { "page" }
    }

    @Synchronized
    private fun data(page: Int): DjvuText.Page {
        checkPage(page)
        pages[page]?.let {
            return it
        }
        try {
            val result =
                DjvuText.parse(
                    connection.request(3, null, page, 0, 0, 0, 0, 0, 0).toString(Charsets.UTF_8)
                )
            val bytes = cost(result)
            if (bytes < 8 * 1024 * 1024) {
                var used = bytes + pages.values.sumOf(::cost)
                while (pages.isNotEmpty() && (pages.size >= 8 || used > 8 * 1024 * 1024)) {
                    val oldest = pages.entries.iterator()
                    used -= cost(oldest.next().value)
                    oldest.remove()
                }
                pages[page] = result
            }
            return result
        } catch (failure: IOException) {
            throw IllegalStateException(failure.message, failure)
        } catch (failure: JSONException) {
            throw IllegalStateException(failure.message, failure)
        }
    }

    override fun sizes(): List<PdfEngine.PageSize> = Collections.unmodifiableList(sizes)

    fun dpi(page: Int): Int {
        checkPage(page)
        return resolutions[page]
    }

    override fun title() = ""

    override fun outline(): List<PdfEngine.Outline> = Collections.unmodifiableList(outline)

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
        checkPage(page)
        try {
            val pixels =
                connection.request(2, null, page, width, height, left, top, tileWidth, tileHeight)
            if (tileWidth.toLong() * tileHeight * 4 != pixels.size.toLong())
                throw IOException("djvu_invalid")
            val colors =
                IntArray(pixels.size / 4) { i ->
                    val at = i * 4
                    0xff000000.toInt() or
                        ((pixels[at].toInt() and 255) shl 16) or
                        ((pixels[at + 1].toInt() and 255) shl 8) or
                        (pixels[at + 2].toInt() and 255)
                }
            return Bitmap.createBitmap(colors, tileWidth, tileHeight, Bitmap.Config.ARGB_8888)
        } catch (failure: IOException) {
            throw IllegalStateException(failure.message, failure)
        } catch (failure: RuntimeException) {
            throw IllegalStateException(failure.message, failure)
        }
    }

    @Synchronized override fun links(page: Int) = data(page).links

    @Synchronized
    override fun textRegion(page: Int, area: RectF, start: Int, end: Int, cancelled: BooleanSupplier): String {
        val text = data(page).text
        return PdfTextRegion.extract(text.text, area, start, end, cancelled, text::bounds)
    }

    @Synchronized
    override fun search(
        page: Int,
        query: String,
        cancelled: BooleanSupplier,
    ): List<PdfEngine.Match> {
        if (cancelled.asBoolean) return emptyList()
        return data(page).text.search(page, query, cancelled).map {
            PdfEngine.Match(it.page, it.start, it.count)
        }
    }

    @Synchronized
    override fun bounds(match: PdfEngine.Match): List<RectF> =
        data(match.page).text.bounds(match.start, match.count)

    @Synchronized
    override fun select(page: Int, x: Float, y: Float, anchor: Int?) =
        data(page).text.select(page, x, y, anchor)

    @Synchronized override fun text(page: Int): String = data(page).text.text

    override fun close() {
        if (!closed) {
            closed = true
            connection.close()
        }
    }

    companion object {
        private fun adapt(connection: DjvuConnection): Transport =
            object : Transport {
                override fun request(operation: Int, input: File?, vararg args: Int) =
                    connection.request(operation, input, *args)

                override fun close() = connection.close()
            }

        @JvmStatic
        fun cost(page: DjvuText.Page): Int =
            page.text.text.length * 2 +
                page.text.words.size * 96 +
                page.links.sumOf { 96 + (it.uri?.length ?: 0) * 2 }
    }
}
