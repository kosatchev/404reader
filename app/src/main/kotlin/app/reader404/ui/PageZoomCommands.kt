package app.reader404.ui

import app.reader404.R
import app.reader404.ZoomSettings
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
                            action = { ZoomSettings.pages(context) },
                        ),
                    ),
        )

    @JvmStatic
    fun menu(parent: android.view.Menu, context: Context, raster: Boolean,
             select: java.util.function.Consumer<PageZoom.Mode>, thumbnails: Runnable) {
        val menu = parent.addSubMenu(R.string.zoom_menu)
        for (mode in PageZoom.Mode.entries) {
            if (mode == PageZoom.Mode.PIXELS && !raster) continue
            menu.add(70, 6000 + mode.ordinal, mode.ordinal, mode.label)
                .setOnMenuItemClickListener { select.accept(mode); true }
        }
        menu.add(70, 6050, 30, R.string.zoom_thumbnails)
            .setOnMenuItemClickListener { thumbnails.run(); true }
        menu.add(70, 6051, 31, R.string.zoom_page_settings)
            .setOnMenuItemClickListener { ZoomSettings.pages(context); true }
    }

}
