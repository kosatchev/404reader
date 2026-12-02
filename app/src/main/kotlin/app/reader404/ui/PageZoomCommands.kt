package app.reader404.ui

import app.reader404.R
import app.reader404.reader.PageZoom

import android.content.Context

internal object PageZoomCommands {
    fun tools(
        context: Context,
        raster: Boolean,
        select: (PageZoom.Mode) -> Unit,
        thumbnails: () -> Unit,
    ): ReaderToolEntry =
        ReaderToolEntry(
            6000,
            context.getString(R.string.zoom_menu),
            children =
                PageZoom.Mode.entries
                    .filter { raster || it != PageZoom.Mode.PIXELS }
                    .map { mode ->
                        ReaderToolEntry(
                            6100 + mode.ordinal,
                            context.getString(mode.label),
                            action = { select(mode) },
                        )
                    } +
                    listOf(
                        ReaderToolEntry(
                            6050,
                            context.getString(R.string.zoom_thumbnails),
                            action = thumbnails,
                        ),
                        ReaderToolEntry(
                            6051,
                            context.getString(R.string.zoom_page_settings),
                            action = { ZoomSettingsUi.pages(context) },
                        ),
                    ),
        )

}
