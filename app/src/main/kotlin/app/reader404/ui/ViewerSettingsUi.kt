package app.reader404.ui
import app.reader404.reader.ContentRotation

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.ZoomSettings
import app.reader404.formats.PdfReadMode
import app.reader404.formats.ChmTextCodec
import app.reader404.media.ImageSettings

/** Global preferences shared by settings and the currently attached reader. */
internal object ViewerSettingsUi {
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

    fun textSize(app: MainActivity, controller: TextZoomController? = when (val reader = app.readerSession) {
        is BookReaderSession -> reader.textZoom
        is WebReaderSession -> reader.textZoom
        else -> null
    }) {
        val values = ZoomSettings.textOptions
        ReaderChoices.show(app, R.string.chm_text_size, values.map { "$it%" }.toTypedArray(),
            values.indexOf(controller?.view?.settings?.textZoom ?: ZoomSettings.textValue(app.prefs))) {
            if (app.screen == "settings" || controller == null) {
                app.savePosition()
                app.prefs.edit().putInt(ZoomSettings.TEXT_VALUE, values[it]).apply()
                controller?.refresh()
                (app.readerSession as? ZimReaderSession)?.refreshZoom()
            } else controller.animateTo(values[it])
        }
    }

    fun readingMode(app: MainActivity, wholeBook: Boolean = true) {
        val labels = listOf(R.string.book_continuous, R.string.book_paged) +
            if (wholeBook) listOf(R.string.book_scroll) else emptyList()
        val selected = if (app.prefs.getBoolean("book_scroll", false)) {
            if (wholeBook) 2 else 0
        } else if (app.prefs.getBoolean("book_paged", false)) 1 else 0
        ReaderChoices.show(app, R.string.book_read_mode, labels.map(app::s).toTypedArray(), selected) { which ->
            changeReading(app) {
                app.prefs.edit().putBoolean("book_paged", which == 1).putBoolean("book_scroll", which == 2).apply()
            }
        }
    }

    fun pageMode(app: MainActivity, images: Boolean) {
        val key = if (images) "image_read_mode" else "pdf_read_mode"
        val modes = listOf(PdfReadMode.PAGED, PdfReadMode.CONTINUOUS)
        ReaderChoices.show(app, R.string.book_read_mode, modes.map { app.s(it.label) }.toTypedArray(),
            modes.indexOf(PdfReadMode.from(app.prefs.getString(key, "continuous")))) { which ->
            setPageMode(app, images, modes[which])
        }
    }

    fun setPageMode(app: MainActivity, images: Boolean, mode: PdfReadMode) {
        app.savePosition()
        app.prefs.edit().putString(if (images) "image_read_mode" else "pdf_read_mode", mode.id).apply()
        val reader = app.readerSession
        if (images && reader is ImageReaderSession) reader.canvas.setMode(mode)
        else if (!images && reader is PdfReaderSession) reader.canvas.mode(mode)
        app.settingsRevision++
    }

    fun rotationEntry(app: MainActivity, key: String): ReaderToolEntry {
        val checked = app.prefs.getBoolean(key, false)
        return ReaderToolEntry(R.string.content_auto_rotate, app.s(R.string.content_auto_rotate),
            checked = checked, action = {
                app.prefs.edit().putBoolean(key, !checked).apply()
                preferenceChanged(app, key)
            })
    }

    fun preferenceChanged(app: MainActivity, key: String) {
        when (val reader = app.readerSession) {
            is PdfReaderSession -> when (key) {
                "pdf_crop_margins" -> reader.canvas.crop(app.prefs.getBoolean(key, false))
                ContentRotation.DOCUMENTS -> reader.rotationChanged()
            }
            is ImageReaderSession -> when (key) {
                "image_crop_margins" -> {
                    reader.canvas.crop = app.prefs.getBoolean(key, false)
                    reader.canvas.dataChanged()
                }
                ImageSettings.AUTO_VIDEO, ImageSettings.AUTO_ANIMATION,
                ImageSettings.LOOP, ImageSettings.CONTINUE -> reader.settingsChanged()
                ContentRotation.IMAGES, ContentRotation.MEDIA -> reader.canvas.dataChanged()
            }
        }
    }

    fun encodingKey(reader: BookReaderSession): String =
        (if (reader.book.format == "chm") "chm_encoding_" else "book_encoding_") + reader.book.fingerprint

    fun canChangeEncoding(reader: BookReaderSession): Boolean = reader.book.format != "epub" && !reader.isFormattedDocument()

    fun encodingLabels(app: MainActivity): List<String> =
        listOf(app.s(R.string.chm_encoding_auto), "Windows-1251", "UTF-8", "Windows-1252", "KOI8-R", "IBM866")

    fun encoding(app: MainActivity) {
        val reader = (app.readerSession as? BookReaderSession)?.takeIf(::canChangeEncoding) ?: return
        val values = ChmTextCodec.OPTIONS
        ReaderChoices.show(app, R.string.chm_encoding, encodingLabels(app).toTypedArray(),
            values.indexOf(app.prefs.getString(encodingKey(reader), reader.book.forcedEncoding)).coerceAtLeast(0)) { which ->
            changeReading(app, reparse = true) {
                app.prefs.edit().putString(encodingKey(reader), values[which]).apply()
            }
        }
    }

    fun changeReading(app: MainActivity, reparse: Boolean = false, change: () -> Unit) {
        val reader = app.readerSession
        if (app.screen == "settings") {
            app.savePosition()
            change()
            if (reader is BookReaderSession || reader is WebReaderSession) app.settingsReload = true
        } else if (reader is BookReaderSession) reader.withPosition {
            change()
            if (reparse) app.current?.let { app.open(it.copy(), false, false, true) } else reader.reloadReading()
        } else {
            app.savePosition()
            change()
            if (reader is WebReaderSession) app.current?.let { app.open(it.copy(), false, false, true) }
        }
    }
}
