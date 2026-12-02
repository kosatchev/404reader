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
        if (app.screen == "settings") {
            app.settingsReload = true
            app.showScreen("settings")
        } else
            when (val session = app.readerSession) {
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
