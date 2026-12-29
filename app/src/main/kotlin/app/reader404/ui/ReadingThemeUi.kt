package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.reader.AppPalette
import app.reader404.reader.ReadingTheme
import app.reader404.reader.PageThemeScope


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
        } else
            when (session) {
                is BookReaderSession -> session.withPosition(session::reloadReading)
                is ZimReaderSession -> session.refreshTheme()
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
                web = app.prefs.getBoolean(ReadingTheme.WEB, false),
                documents = PageThemeScope.selected(app.prefs, PageThemeScope.DOCUMENTS),
                images = PageThemeScope.selected(app.prefs, PageThemeScope.IMAGES),
                onSelect = { theme, web, documents, images ->
                    dismiss()
                    app.prefs.edit().putString(ReadingTheme.KEY, theme.id).putBoolean(ReadingTheme.WEB, web)
                        .putInt(PageThemeScope.DOCUMENTS, documents.ordinal).putInt(PageThemeScope.IMAGES, images.ordinal).apply()
                    refresh(app)
                },
                onDismiss = dismiss,
            )
        }
    }

}
