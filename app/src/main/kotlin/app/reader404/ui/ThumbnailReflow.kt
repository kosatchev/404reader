package app.reader404.ui

import android.graphics.RectF
import app.reader404.reader.ThumbnailGrid
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Bounded grid geometry; owns no bitmaps and never walks the complete document. */
internal class ThumbnailReflow(
    val page: Int,
    val initialColumns: Int,
    options: List<Int>,
    private val scene: (Int) -> Scene,
) {
    val options = (options.filter { it in 2..5 } + initialColumns).distinct().sorted().let { enabled ->
        val start = enabled.indexOf(initialColumns)
        enabled.subList(max(0, start - 1), min(enabled.size, start + 2)).toList()
    }
    private val scenes = HashMap<Int, Scene>()
    var columns = initialColumns.toFloat()
        private set
    private var pair = -1 to -1
    private var cells = emptyList<Pair<ThumbnailTransition.Cell, ThumbnailTransition.Cell>>()
    private var fraction = 0f

    /** Signed progress to one frozen neighbour; positive means a denser grid. */
    fun update(progress: Float) {
        val target = if (progress >= 0f) options.last() else options.first()
        val width = 1f / initialColumns + (1f / target - 1f / initialColumns) * abs(progress).coerceIn(0f, 1f)
        move(1f / width)
    }

    fun move(value: Float) {
        columns = value.coerceIn(options.first().toFloat(), options.last().toFloat())
        val from = options.last { it <= columns }
        val to = options.first { it >= columns }
        fraction = if (from == to) 0f else ((1f / from - 1f / columns) / (1f / from - 1f / to)).coerceIn(0f, 1f)
        if (pair == (from to to)) return
        pair = from to to
        val a = scenes.getOrPut(from) { scene(from) }
        val b = scenes.getOrPut(to) { scene(to) }
        val pages = (a.visible + b.visible).map { it.page }.distinct()
        cells = pages.map { a.cell(it) to b.cell(it) }
    }

    fun nearest(): Int = options.minBy { abs(1f / it - 1f / columns) }
    fun remaining(target: Int): Float = (abs(columns - target) / max(1, pair.second - pair.first)).coerceIn(0f, 1f)
    fun layout(columns: Int): Scene = scenes.getOrPut(columns) { scene(columns) }
    fun frames(): List<ThumbnailTransition.Cell> = cells.map { (a, b) ->
        ThumbnailTransition.Cell(a.page, mix(a.frame, b.frame), mix(a.content, b.content))
    }
    fun pages(): List<Int> = cells.map { it.first.page }

    private fun mix(a: RectF, b: RectF): RectF = RectF(
        a.left + (b.left - a.left) * fraction, a.top + (b.top - a.top) * fraction,
        a.right + (b.right - a.right) * fraction, a.bottom + (b.bottom - a.bottom) * fraction,
    )

    /** Local cells start at y=0; row pitch includes the row's label and following gap. */
    class Scene(
        val columns: Int,
        private val count: Int,
        anchor: Int,
        anchorTop: Float,
        private val height: Float,
        startPadding: Float,
        endPadding: Float,
        private val local: (Int) -> ThumbnailTransition.Cell,
        private val rowPitch: (Int, Int) -> Float,
    ) {
        private val anchorRow = anchor / columns
        private val pitches = HashMap<Int, Float>()
        private val localCells = HashMap<Int, ThumbnailTransition.Cell>()
        private val tops = HashMap<Int, Float>()
        val visible: List<ThumbnailTransition.Cell>
        init {
            val rows = ((count.toLong() + columns - 1) / columns).toInt()
            var after = 0f
            var row = anchorRow
            var walked = 0
            while (row < rows && after < height - anchorTop - endPadding && walked++ < ThumbnailGrid.PRELOAD_LIMIT) {
                after += pitch(row++)
            }
            val minimum = if (row == rows) height - endPadding - after else Float.NEGATIVE_INFINITY
            val desired = max(anchorTop, minimum)
            var before = 0f
            row = anchorRow - 1; walked = 0
            while (row >= 0 && before < max(0f, desired - startPadding) && walked++ < ThumbnailGrid.PRELOAD_LIMIT) {
                before += pitch(row--)
            }
            val maximum = if (row < 0) startPadding + before else Float.POSITIVE_INFINITY
            tops[anchorRow] = min(desired, maximum)
            row = anchorRow
            while (row > 0 && top(row) > 0f && anchorRow - row < ThumbnailGrid.PRELOAD_LIMIT) row--
            val found = ArrayList<ThumbnailTransition.Cell>()
            while (row < rows && top(row) < height && found.size < ThumbnailGrid.PRELOAD_LIMIT) {
                for (page in row * columns until min(count, row * columns + columns)) {
                    if (found.size == ThumbnailGrid.PRELOAD_LIMIT) break
                    val cell = cell(page)
                    if (cell.frame.bottom >= 0f) found.add(cell)
                }
                row++
            }
            visible = found
        }

        private fun pitch(row: Int): Float = pitches.getOrPut(row) {
            rowPitch(row * columns, min(count, row * columns + columns)).coerceAtLeast(1f)
        }

        private fun top(row: Int): Float = tops.getOrPut(row) {
            // Only cells entering/leaving the two bounded viewports need an offscreen endpoint.
            if (abs(row - anchorRow) > ThumbnailGrid.PRELOAD_LIMIT * 2)
                return@getOrPut tops.getValue(anchorRow) + if (row < anchorRow) -height * 4 else height * 4
            var y = tops.getValue(anchorRow)
            if (row < anchorRow) for (r in row until anchorRow) y -= pitch(r)
            else for (r in anchorRow until row) y += pitch(r)
            y
        }

        fun cell(page: Int): ThumbnailTransition.Cell {
            val original = localCells.getOrPut(page) { local(page) }
            val offset = top(page / columns)
            return ThumbnailTransition.Cell(page, RectF(original.frame).also { it.offset(0f, offset) },
                RectF(original.content).also { it.offset(0f, offset) })
        }
    }
}
