package app.reader404.formats

import android.graphics.RectF
import java.util.Collections
import java.util.function.BooleanSupplier
import kotlin.math.max
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** OCR offsets use UTF-16; boxes use the rendered page's normalized coordinates. */
internal class OcrPage(text: String, words: List<Word>) {
    @JvmRecord data class Word(val start: Int, val end: Int, val bounds: RectF)

    @JvmField val text: String
    @JvmField val words: List<Word>

    init {
        require(text.length <= MAX_TEXT && words.size <= MAX_WORDS) { "ocr_limit" }
        var previous = 0
        for (word in words) {
            val r = word.bounds
            require(
                word.start >= previous &&
                    word.end > word.start &&
                    word.end <= text.length &&
                    r.left.isFinite() &&
                    r.top.isFinite() &&
                    r.right.isFinite() &&
                    r.bottom.isFinite() &&
                    r.left >= 0 &&
                    r.top >= 0 &&
                    r.right <= 1 &&
                    r.bottom <= 1 &&
                    r.width() > 0 &&
                    r.height() > 0
            ) {
                "ocr_invalid"
            }
            previous = word.end
        }
        this.text = text
        this.words = Collections.unmodifiableList(ArrayList(words))
    }

    fun search(page: Int, query: String, cancelled: BooleanSupplier): List<PdfEngine.Match> {
        val result = ArrayList<PdfEngine.Match>()
        if (query.isEmpty()) return result
        var i = 0
        while (i + query.length <= text.length && result.size < 100000) {
            if ((i and 1023) == 0 && cancelled.asBoolean) break
            if (text.regionMatches(i, query, 0, query.length, ignoreCase = true)) {
                result.add(PdfEngine.Match(page, i, query.length, true))
                i += query.length
            } else i++
        }
        return result
    }

    fun bounds(start: Int, count: Int): List<RectF> {
        val result = ArrayList<RectF>()
        var lo = 0
        var hi = words.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (words[mid].end <= start) lo = mid + 1 else hi = mid
        }
        for (i in lo until words.size) {
            val word = words[i]
            if (word.start >= start + count) break
            if (word.end > start) result.add(RectF(word.bounds))
        }
        return result
    }

    fun select(page: Int, x: Float, y: Float, anchor: Int?): PdfEngine.Selection? {
        var hit: Word? = null
        var closest = Float.MAX_VALUE
        for (word in words) {
            val box = word.bounds
            val dx = max(max(box.left - x, 0f), x - box.right)
            val dy = max(max(box.top - y, 0f), y - box.bottom)
            val distance = dx * dx + dy * dy
            if (distance < closest) {
                closest = distance
                hit = word
            }
            if (box.contains(x, y)) {
                hit = word
                closest = 0f
                break
            }
        }
        val target = hit ?: return null
        if (closest > .0009f) return null
        var start = if (anchor == null) target.start else min(target.start, max(0, anchor))
        var end = if (anchor == null) target.end else max(target.end, min(text.length, anchor + 1))
        // A crossed selection handle can anchor at the low half of an emoji.
        if (
            start > 0 &&
                start < text.length &&
                text[start].isLowSurrogate() &&
                text[start - 1].isHighSurrogate()
        )
            start--
        if (
            end > 0 &&
                end < text.length &&
                text[end - 1].isHighSurrogate() &&
                text[end].isLowSurrogate()
        )
            end++
        return PdfEngine.Selection(
            page,
            start,
            end,
            text.substring(start, end),
            bounds(start, end - start),
        )
    }

    fun json(): String {
        try {
            val array = JSONArray()
            for (word in words) {
                val b = word.bounds
                array.put(
                    JSONArray()
                        .put(word.start)
                        .put(word.end)
                        .put(b.left.toDouble())
                        .put(b.top.toDouble())
                        .put(b.right.toDouble())
                        .put(b.bottom.toDouble())
                )
            }
            return JSONObject().put("text", text).put("words", array).toString()
        } catch (e: JSONException) {
            throw IllegalArgumentException(e)
        }
    }

    class Builder {
        @JvmField val text = StringBuilder()
        @JvmField val words = ArrayList<Word>()

        fun word(value: String?, box: RectF, newLine: Boolean) {
            val content = value?.trim { it <= ' ' } ?: return
            if (content.isEmpty()) return
            if (words.isNotEmpty()) text.append(if (newLine) '\n' else ' ')
            val start = text.length
            text.append(content)
            require(text.length <= MAX_TEXT && words.size < MAX_WORDS) { "ocr_limit" }
            words.add(Word(start, text.length, box))
        }

        fun build(): OcrPage = OcrPage(text.toString(), words)
    }

    companion object {
        const val MAX_TEXT = 500000
        const val MAX_WORDS = 50000

        @JvmStatic
        @Throws(JSONException::class)
        fun parse(json: String): OcrPage {
            val data = JSONObject(json)
            val text = data.getString("text")
            val array = data.getJSONArray("words")
            if (array.length() > MAX_WORDS || text.length > MAX_TEXT)
                throw JSONException("ocr_limit")
            val words = ArrayList<Word>()
            for (i in 0 until array.length()) {
                val a = array.getJSONArray(i)
                words.add(
                    Word(
                        a.getInt(0),
                        a.getInt(1),
                        RectF(
                            a.getDouble(2).toFloat(),
                            a.getDouble(3).toFloat(),
                            a.getDouble(4).toFloat(),
                            a.getDouble(5).toFloat(),
                        ),
                    )
                )
            }
            return OcrPage(text, words)
        }
    }
}
