package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.reader.AppPalette
import app.reader404.reader.ReadingTheme


internal object ReadingThemeUi {
    @JvmStatic
    fun palette(app: MainActivity): AppPalette = ReadingTheme.selected(app.prefs).palette(app.palette)

    @JvmStatic
    fun refresh(app: MainActivity) {
        app.savePosition()
        val session = app.readerSession
        when (session) {
            is PdfReaderSession -> session.refreshPageTheme()
            is ImageReaderSession -> session.refreshPageTheme()
        }
        if (app.screen == "settings") {
            if (session !is PdfReaderSession && session !is ImageReaderSession) app.settingsReload = true
            app.showScreen("settings")
        } else
            when (session) {
                is BookReaderSession -> session.withPosition(session::reloadReading)
                is WebReaderSession ->
                    app.current?.let { app.open(it.copy(), false, false, true) }
            }
    }

    @JvmStatic
    fun choose(app: MainActivity) {
        val selected = ReadingTheme.selected(app.prefs)
        ReaderDialogHost.show(app) { dismiss ->
            ReadingThemeDialog(
                selected,
                app.palette,
                onSelect = { theme ->
                    dismiss()
                    if (theme != selected) {
                        app.prefs.edit().putString(ReadingTheme.KEY, theme.id).apply()
                        refresh(app)
                    }
                },
                onDismiss = dismiss,
            )
        }
    }

}
