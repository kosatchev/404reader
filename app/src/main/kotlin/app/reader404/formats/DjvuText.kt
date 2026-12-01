package app.reader404.formats

import android.graphics.RectF
import java.nio.charset.StandardCharsets
import java.util.Collections
import org.json.JSONException
import org.json.JSONObject

/** Convert authoritative UTF-8 zone offsets to the reader's UTF-16 coordinates. */
internal object DjvuText {
    @JvmRecord data class Page(val text: OcrPage, val links: List<PdfEngine.Link>)

    @JvmStatic
    @Throws(JSONException::class)
    fun parse(json: String): Page {
        val root = JSONObject(json)
        var value = root.getString("text")
        if (value.length > OcrPage.MAX_TEXT) throw JSONException("djvu_limit")
        val byteLength = value.toByteArray(StandardCharsets.UTF_8).size
        val offsets = IntArray(byteLength + 1)
        var at = 0
        var i = 0
        while (i < value.length) {
            val cp = value.codePointAt(i)
            val bytes =
                when {
                    cp < 128 -> 1
                    cp < 2048 -> 2
                    cp < 65536 -> 3
                    else -> 4
                }
            repeat(bytes) { offsets[at++] = i }
            i += Character.charCount(cp)
            offsets[at] = i
        }
        value =
            value
                .replace('\u001f', '\n')
                .replace('\u001e', '\n')
                .replace('\u000b', '\n')
                .replace('\u000c', '\n')
        val zones = root.getJSONArray("zones")
        if (zones.length() > OcrPage.MAX_WORDS) throw JSONException("djvu_limit")
        val words = ArrayList<OcrPage.Word>()
        for (index in 0 until zones.length()) {
            val zone = zones.getJSONArray(index)
            val start = zone.getInt(0)
            val length = zone.getInt(1)
            if (start < 0 || length < 0 || start.toLong() + length > byteLength) continue
            var from = offsets[start]
            var end = offsets[start + length]
            while (
                from < end &&
                    (Character.isWhitespace(value[from]) || Character.isISOControl(value[from]))
            ) from++
            while (
                end > from &&
                    (Character.isWhitespace(value[end - 1]) ||
                        Character.isISOControl(value[end - 1]))
            ) end--
            val box =
                RectF(
                    zone.getDouble(2).toFloat(),
                    zone.getDouble(3).toFloat(),
                    zone.getDouble(4).toFloat(),
                    zone.getDouble(5).toFloat(),
                )
            if (end > from && valid(box)) words.add(OcrPage.Word(from, end, box))
        }
        words.sortWith(compareBy<OcrPage.Word> { it.start }.thenBy { it.end })
        val ordered = ArrayList<OcrPage.Word>()
        var previous = 0
        for (word in words) if (word.start >= previous) {
            ordered.add(word)
            previous = word.end
        }
        val links = ArrayList<PdfEngine.Link>()
        val array = root.getJSONArray("links")
        if (array.length() > 10000) throw JSONException("djvu_limit")
        for (index in 0 until array.length()) {
            val link = array.getJSONArray(index)
            val rect =
                RectF(
                    link.getDouble(0).toFloat(),
                    link.getDouble(1).toFloat(),
                    link.getDouble(2).toFloat(),
                    link.getDouble(3).toFloat(),
                )
            if (!valid(rect)) continue
            val page = link.getInt(4)
            links.add(PdfEngine.Link(rect, if (page < 0) null else page, link.getString(5)))
        }
        return Page(OcrPage(value, ordered), Collections.unmodifiableList(links))
    }

    @JvmStatic
    fun valid(rect: RectF): Boolean =
        rect.left.isFinite() &&
            rect.top.isFinite() &&
            rect.right.isFinite() &&
            rect.bottom.isFinite() &&
            rect.left >= 0 &&
            rect.top >= 0 &&
            rect.right <= 1 &&
            rect.bottom <= 1 &&
            rect.width() > 0 &&
            rect.height() > 0
}
