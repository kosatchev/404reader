package app.reader404.ui

import app.reader404.R
import app.reader404.reader.PageZoom
import android.content.Context

internal object PageZoomCommands {
    fun choose(context: Context, raster: Boolean, select: (PageZoom.Mode) -> Unit, thumbnails: () -> Unit) {
        val modes = PageZoom.Mode.entries.filter { raster || it != PageZoom.Mode.PIXELS }
        val labels = modes.map { context.getString(it.label) } + context.getString(R.string.zoom_thumbnails)
        ReaderChoices.show(context, R.string.zoom_menu, labels.toTypedArray(), -1) {
            if (it < modes.size) select(modes[it]) else thumbnails()
        }
    }
}
