package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.BookContent
import app.reader404.formats.ChmLayout
import app.reader404.reader.BookStyle
import app.reader404.reader.ReadingTheme

import android.webkit.WebView

internal object ChmLayoutUi {
    @JvmStatic
    fun mode(app: MainActivity, book: BookContent): String {
        val value = app.prefs.getString(ChmLayout.key(book), "adapt")
        return if (value == "fit" || value == "original") value else "adapt"
    }

    @JvmStatic
    fun readerCss(app: MainActivity, book: BookContent): String {
        val mode = mode(app, book)
        return (if (mode == "adapt" && ReadingTheme.override(app.prefs, "chm"))
            BookStyle.css(app.prefs, app.palette, false)
        else "") + ChmLayout.css(mode)
    }

    @JvmStatic
    fun apply(view: WebView, mode: String) {
        if (mode == "fit") view.evaluateJavascript(ChmLayout.FIT, null)
    }

    @JvmStatic
    fun choose(reader: BookReaderSession) {
        val values = arrayOf("adapt", "fit", "original")
        val labels =
            arrayOf(
                reader.s(R.string.chm_layout_adapt),
                reader.s(R.string.chm_layout_fit),
                reader.s(R.string.chm_layout_original),
            )
        ReaderChoices.show(
            reader.app,
            R.string.chm_layout,
            labels,
            values.indexOf(mode(reader.app, reader.book)),
        ) { which ->
            reader.withPosition {
                reader.app.prefs.edit().putString(ChmLayout.key(reader.book), values[which]).apply()
                reader.reloadReading()
            }
        }
    }

}
