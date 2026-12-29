package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.DocumentKind
import app.reader404.reader.DocumentButtons
import app.reader404.reader.ReadingTheme
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/** Document commands have one owner and stay out of the application menu. */
internal object DocumentTools {
    fun entries(app: MainActivity): List<ReaderToolEntry> = when (val session = app.readerSession) {
        is BookReaderSession -> session.tools()
        is PdfReaderSession -> session.tools()
        is ImageReaderSession -> session.tools()
        is ZimReaderSession -> menu(app,
            ReaderToolEntry(2, app.s(R.string.add_reading_bookmark), action = { app.bookmarks.add(null) }),
            listOf(
                ReaderToolEntry(8, app.s(R.string.chm_text_size), action = { ViewerSettingsUi.textSize(app) }),
                ReaderToolEntry(10, app.s(R.string.reading_theme), action = { ReadingThemeUi.choose(app) }),
            ),
            listOf(
                ReaderToolEntry(R.string.zim_find_title, app.s(R.string.zim_find_title), action = { session.showTitles() }),
                ReaderToolEntry(R.string.zim_home, app.s(R.string.zim_home), action = session::home),
                ReaderToolEntry(R.string.zim_articles, app.s(R.string.zim_articles), action = session::articles),
            ))
        else -> web(app)
    }

    fun menu(
        app: MainActivity,
        bookmark: ReaderToolEntry,
        view: List<ReaderToolEntry>,
        instruments: List<ReaderToolEntry>,
    ): List<ReaderToolEntry> = buildList {
        add(bookmark.copy(enabled = bookmark.enabled && app.ready, documentAction = DocumentButtons.Action.BOOKMARK))
        if (view.isNotEmpty()) add(ReaderToolEntry(R.string.document_view,
            app.s(R.string.document_view), app.ready, documentAction = DocumentButtons.Action.VIEW, children = view + ReaderToolEntry(
                R.string.fullscreen_exit_button, app.s(R.string.fullscreen_exit_button),
                checked = app.prefs.getBoolean(ReaderDisplay.EXIT_FAB, true), action = {
                    app.prefs.edit().putBoolean(ReaderDisplay.EXIT_FAB,
                        !app.prefs.getBoolean(ReaderDisplay.EXIT_FAB, true)).apply()
                    app.display.refresh()
                })))
        add(ReaderToolEntry(R.string.document_instruments, app.s(R.string.document_instruments), app.ready,
            documentAction = DocumentButtons.Action.TOOLS,
            children = instruments + ReaderToolEntry(R.string.reset_document_progress,
                app.s(R.string.reset_document_progress), dividerBefore = instruments.isNotEmpty(),
                action = { app.confirmResetProgress(false) })))
        if (app.current != null && !app.standalone && app.readerSession !is ImageReaderSession &&
            app.readerSession !is ZimReaderSession) {
            val label = when (val reader = app.readerSession) {
                is PdfReaderSession -> R.string.pdf_page_text
                is BookReaderSession -> if (app.sourceOpen) R.string.close_source else reader.footer.sourceLabel ?: R.string.show_source
                else -> if (app.sourceOpen) R.string.close_source else R.string.show_source
            }
            add(ReaderToolEntry(R.string.document_auxiliary, app.s(label),
                app.ready && app.readerSession?.sourceAvailable() != false,
                checked = app.sourceOpen, documentAction = DocumentButtons.Action.SOURCE, action = { app.toggleSource() }))
        }
        add(ReaderToolEntry(R.string.screen_controls, app.s(R.string.screen_controls), app.ready,
            documentAction = DocumentButtons.Action.LIGHT,
            dividerBefore = true, action = { ScreenSettingsUi.show(app) }))
        add(ReaderToolEntry(R.string.fullscreen,
            app.s(if (app.display.active()) R.string.exit_fullscreen else R.string.fullscreen), app.ready,
            documentAction = DocumentButtons.Action.FULLSCREEN,
            action = { app.display.set(!app.display.full) }))
    }

    private fun web(app: MainActivity): List<ReaderToolEntry> {
        val view = mutableListOf<ReaderToolEntry>()
        val instruments = mutableListOf<ReaderToolEntry>()
        if (!app.standalone) {
            view.add(ReaderToolEntry(R.string.book_read_mode, app.s(R.string.book_read_mode),
                enabled = app.page?.settings?.javaScriptEnabled == true, action = { (app.readerSession as? WebReaderSession)?.readingMode() }))
            (app.readerSession as? WebReaderSession)?.textPages?.takeIf { it.active }?.let { pages ->
                view.add(ReaderToolEntry(R.string.zoom_thumbnails, app.s(R.string.zoom_thumbnails),
                    action = { PageZoomCommands.thumbnails(app, pages.columns, pages::thumbnails) }))
            }
            view.add(ReaderToolEntry(8, app.s(R.string.chm_text_size), action = {
                val session = app.readerSession as? WebReaderSession
                if (session != null) ViewerSettingsUi.textSize(app, session.textZoom)
            }))
            view.add(ReaderToolEntry(10, app.s(R.string.reading_theme),
                action = { ReadingThemeUi.choose(app) }))
        } else instruments.add(ReaderToolEntry(R.string.copy, app.s(R.string.copy),
            enabled = app.sourceReady, action = { app.copySource() }))
        return menu(app,
            ReaderToolEntry(2, app.s(R.string.add_reading_bookmark), action = { app.bookmarks.add(null) }),
            view, instruments)
    }

    fun share(app: MainActivity, ref: app.reader404.storage.DocRef) {
        try {
            val original = Uri.parse(ref.uri)
            val intent = if (original.scheme in listOf("http", "https"))
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ref.uri)
            else {
                val uri = if (original.scheme == "file") FileProvider.getUriForFile(app,
                    app.packageName + ".files", File(requireNotNull(original.path))) else original
                Intent(Intent.ACTION_SEND).apply {
                    type = ref.mime.ifEmpty { DocumentKind.mime(ref.name) }
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newRawUri(ref.name, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            app.startActivity(Intent.createChooser(intent, app.s(R.string.share_document)))
        } catch (_: android.content.ActivityNotFoundException) { app.toast(R.string.no_handler) }
        catch (_: IllegalArgumentException) { app.toast(R.string.open_error) }
        catch (_: SecurityException) { app.toast(R.string.open_error) }
    }

    fun share(app: MainActivity, documents: List<app.reader404.storage.DocRef>) {
        if (documents.size == 1) { share(app, documents.first()); return }
        try {
            val uris = ArrayList<Uri>(documents.size)
            for (ref in documents) {
                val original = Uri.parse(ref.uri)
                uris.add(if (original.scheme == "file") FileProvider.getUriForFile(app,
                    app.packageName + ".files", File(requireNotNull(original.path))) else original)
            }
            val types = documents.map { it.mime.ifEmpty { DocumentKind.mime(it.name) } }.distinct()
            val mime = if (types.size == 1) types.first() else {
                val families = types.map { it.substringBefore('/') }.distinct()
                if (families.size == 1) families.first() + "/*" else "*/*"
            }
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = mime
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                clipData = ClipData.newRawUri(documents.first().name, uris.first()).apply {
                    uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            app.startActivity(Intent.createChooser(intent, app.s(R.string.share_document)))
        } catch (_: android.content.ActivityNotFoundException) { app.toast(R.string.no_handler) }
        catch (_: IllegalArgumentException) { app.toast(R.string.open_error) }
        catch (_: SecurityException) { app.toast(R.string.open_error) }
    }

    fun openWith(app: MainActivity, ref: app.reader404.storage.DocRef) {
        try {
            val original = Uri.parse(ref.uri)
            val uri = if (original.scheme == "file")
                FileProvider.getUriForFile(app, app.packageName + ".files", File(requireNotNull(original.path)))
                else original
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, ref.mime.ifEmpty { DocumentKind.mime(ref.name) })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri(ref.name, uri)
            }
            app.startActivity(Intent.createChooser(intent, app.s(R.string.open_with)).apply {
                putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(app, MainActivity::class.java)))
            })
        } catch (_: android.content.ActivityNotFoundException) {
            app.toast(R.string.no_handler)
        } catch (_: IllegalArgumentException) {
            app.toast(R.string.open_error)
        } catch (_: SecurityException) {
            app.toast(R.string.open_error)
        }
    }
}
