package app.reader404.reader

/** A fixed grid numbered from the first page, left to right and top to bottom. */
internal object ThumbnailGrid {
    const val PRELOAD_LIMIT = 64
    data class Viewport(val page: Int, val count: Int, val columns: Int, val width: Int, val height: Int, val crop: Boolean)
    data class Position(val first: Int, val top: Float)

    /** Position a viewport without leaving whole empty rows at either collection boundary. */
    fun position(page: Int, count: Int, columns: Int, height: Float, rowHeight: (Int, Int) -> Float): Position {
        if (count <= 0) return Position(0, 0f)
        var first = preferredFirst(page, columns)
        var end = first
        var extent = 0f
        var rows = 0
        while (end < count && extent < height && rows++ < 256) {
            val next = minOf(count, end + columns)
            extent += rowHeight(end, next).coerceAtLeast(1f)
            end = next
        }
        if (end == count && extent < height) {
            while (first > 0 && extent < height && rows++ < 256) {
                val previous = maxOf(0, first - columns)
                extent += rowHeight(previous, first).coerceAtLeast(1f)
                first = previous
            }
            return Position(first, minOf(0f, height - extent))
        }
        return Position(first, 0f)
    }

    /** Only the future visible grid and one extra row, independent of collection size. */
    fun window(page: Int, count: Int, columns: Int, height: Float, rowHeight: (Int, Int) -> Float): IntRange {
        if (count <= 0) return IntRange.EMPTY
        val limit = PRELOAD_LIMIT / columns * columns
        val start = preferredFirst(page, columns)
        var end = start
        var extent = 0f
        while (end < count && end - start < limit && extent < height) {
            val next = minOf(count, end + columns)
            extent += rowHeight(end, next).coerceAtLeast(1f)
            end = next
        }
        if (end == count && extent < height && start > 0) {
            var first = (count - 1) / columns * columns
            extent = rowHeight(first, count).coerceAtLeast(1f)
            while (first > 0 && count - first < limit && extent < height) {
                val previous = maxOf(0, first - columns)
                if (count - previous > limit) break
                extent += rowHeight(previous, first).coerceAtLeast(1f)
                first = previous
            }
            if (first > 0 && count - maxOf(0, first - columns) <= limit) first = maxOf(0, first - columns)
            return first until count
        }
        end = minOf(count, end + minOf(columns, limit - (end - start)))
        return start until end
    }

    fun preferredFirst(page: Int, columns: Int): Int =
        (page / columns - if (columns == 3) 1 else 0).coerceAtLeast(0) * columns
}
