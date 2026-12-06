package app.reader404.formats

import android.graphics.RectF

/** Retains source offsets while extracting only words belonging to a page region. */
internal object PdfTextRegion {
    private val words = Regex("\\S+")
    fun extract(text: String, area: RectF, start: Int = 0, end: Int = text.length,
        cancelled: java.util.function.BooleanSupplier = java.util.function.BooleanSupplier { false },
        bounds: (Int, Int) -> List<RectF>): String {
        val first = start.coerceIn(0, text.length)
        val last = end.coerceIn(first, text.length)
        val output = StringBuilder()
        var previous = -1
        for (word in words.findAll(text, first)) {
            if (word.range.first >= last) break
            val tokenEnd = minOf(word.range.last + 1, last)
            if (cancelled.asBoolean || Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
            val box = bounds(word.range.first, tokenEnd - word.range.first).firstOrNull { !it.isEmpty } ?: continue
            if (!area.contains(box.centerX(), box.centerY())) continue
            if (previous >= 0) {
                val newline = text.indexOf('\n', previous)
                output.append(if (newline in previous until word.range.first) '\n' else ' ')
            }
            output.append(text, word.range.first, tokenEnd)
            previous = tokenEnd
        }
        return output.toString()
    }
}
