package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.ZoomSettings

/** Global preferences shared by settings and the currently attached reader. */
internal object ViewerSettingsUi {
    fun columns(app: MainActivity, pdf: Boolean) {
        val key = if (pdf) "pdf_thumbnail_columns" else "image_thumbnail_columns"
        val title = if (pdf) R.string.pdf_thumbnail_settings else R.string.image_thumbnail_settings
        val values = (2..6).toList()
        ReaderChoices.show(app, title, values.map { it.toString() }.toTypedArray(),
            values.indexOf(app.prefs.getInt(key, 3))) { selected ->
            val count = values[selected]
            app.prefs.edit().putInt(key, count).apply()
            when (val session = app.readerSession) {
                is PdfReaderSession -> if (pdf) session.canvas.columns(count)
                is ImageReaderSession -> if (!pdf) {
                    session.canvas.columns = count
                    session.canvas.dataChanged()
                }
            }
        }
    }

    fun typography(app: MainActivity) {
        val titles = intArrayOf(R.string.book_font, R.string.book_line_height, R.string.book_margins,
            R.string.book_alignment, R.string.book_indent)
        ReaderChoices.show(app, R.string.book_typography, titles.map(app::s).toTypedArray(), -1) {
            typographyOption(app, it)
        }
    }

    fun typographyOption(app: MainActivity, option: Int) {
        val chm = (app.readerSession as? BookReaderSession)?.book?.format == "chm"
        val key: String
        val title: Int
        val values: List<Int>
        val labels: List<String>
        val current: Int
        when (option) {
            0 -> {
                key = "book_font"; title = R.string.book_font
                values = (0..3).toList()
                labels = listOf(R.string.book_author_font, R.string.book_sans, R.string.book_serif,
                    R.string.book_mono).map(app::s)
                current = app.prefs.getInt(key, if (chm) 0 else 2)
            }
            1 -> {
                key = "book_line_height"; title = R.string.book_line_height
                values = listOf(120, 140, 150, 165, 180, 200, 220)
                labels = values.map { (it / 100f).toString() }
                current = app.prefs.getInt(key, if (chm) 150 else 165)
            }
            2 -> {
                key = "book_margin"; title = R.string.book_margins
                values = listOf(0, 8, 16, 24, 32, 48); labels = values.map(Int::toString)
                current = app.prefs.getInt(key, if (chm) 8 else 16)
            }
            3 -> {
                key = "book_justify"; title = R.string.book_alignment; values = listOf(0, 1)
                labels = listOf(R.string.book_align_start, R.string.book_align_justify).map(app::s)
                current = if (app.prefs.getBoolean(key, false)) 1 else 0
            }
            4 -> {
                key = "book_indent"; title = R.string.book_indent; values = listOf(0, 1)
                labels = listOf(R.string.book_indent_off, R.string.book_indent_on).map(app::s)
                current = if (app.prefs.getBoolean(key, false)) 1 else 0
            }
            else -> return
        }
        ReaderChoices.show(app, title, labels.toTypedArray(), values.indexOf(current)) { selected ->
            app.savePosition()
            app.prefs.edit().apply {
                if (option >= 3) putBoolean(key, values[selected] == 1) else putInt(key, values[selected])
            }.apply()
            ReadingThemeUi.refresh(app)
        }
    }

    fun textSize(app: MainActivity, controller: TextZoomController) {
        val values = listOf(75, 90, 100, 110, 125, 150, 175, 200, 250, 300, 400)
            .filter { it in ZoomSettings.min(app.prefs)..ZoomSettings.max(app.prefs) }
        ReaderChoices.show(app, R.string.chm_text_size, values.map { "$it%" }.toTypedArray(),
            values.indexOf(controller.view.settings.textZoom)) { controller.animateTo(values[it]) }
    }
}
