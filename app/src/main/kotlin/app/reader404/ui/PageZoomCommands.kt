package app.reader404.ui

import app.reader404.R
import app.reader404.reader.PageZoom
import android.content.Context

internal object PageZoomCommands {
    fun thumbnails(context: Context, current: Int, select: (Int) -> Unit) {
        val counts = (2..5).toList()
        ReaderChoices.show(context, R.string.zoom_thumbnails,
            counts.map { context.getString(R.string.zoom_thumbnail_columns, it) }.toTypedArray(), counts.indexOf(current)) {
            select(counts[it])
        }
    }

    fun choose(context: Context, raster: Boolean, continuous: Boolean, select: (PageZoom.Mode) -> Unit, thumbnails: (Int) -> Unit) {
        val modes = PageZoom.scaleModes.filter { raster || it != PageZoom.Mode.PIXELS } +
            if (continuous) PageZoom.stripModes else emptyList()
        val columns = (2..5).toList()
        val labels = modes.map { context.getString(it.label) } + columns.map {
            context.getString(R.string.zoom_thumbnail_columns, it)
        }
        ReaderChoices.show(context, R.string.zoom_menu, labels.toTypedArray(), -1) {
            if (it < modes.size) select(modes[it]) else thumbnails(columns[it - modes.size])
        }
    }
}
