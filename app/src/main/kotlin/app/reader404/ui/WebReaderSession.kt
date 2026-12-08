package app.reader404.ui

import app.reader404.reader.ReadingHint

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.library.ReadingBookmark
import app.reader404.reader.FindController
import app.reader404.reader.ReadingStyle
import app.reader404.reader.ReaderPosition
import app.reader404.reader.ReadingTheme
import app.reader404.reader.TextSearch
import app.reader404.storage.DocRef

import android.net.Uri
import android.view.View
import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import java.util.function.IntConsumer

internal class WebReaderSession(private val view: WebView) : ReaderSession {
    @JvmField val textZoom: TextZoomController
    private val app get() = view.context as MainActivity
    private val paged get() = view.settings.javaScriptEnabled && !app.standalone && app.prefs.getBoolean("book_paged", false) && !app.prefs.getBoolean("book_scroll", false)
    val textPages: TextPages
    var footer by mutableStateOf(ReaderFooterState(toolsLabel = R.string.document_menu))
        private set

    init {
        textPages = TextPages(view, { paged }, {}, {
            refreshFooter()
            app.display.updateProgress()
            val document = app.current
            view.evaluateJavascript(ReaderPosition.CAPTURE) { raw ->
                if (app.readerSession === this && document != null && app.current === document) ReaderPosition.apply(raw, document)
            }
        })
        textZoom = TextZoomController(view, (view.context as? MainActivity)?.standalone == true) {}
        textZoom.pages = textPages
    }

    @androidx.compose.runtime.Composable
    override fun Content() {
        ReaderWebView(view, androidx.compose.ui.Modifier.fillMaxSize())
    }

    fun owns(target: View): Boolean = target === view

    fun touch(event: android.view.MotionEvent): Boolean {
        val pages = textPages.touch(event)
        return textZoom.touch(event) || pages
    }

    fun ready() {
        textZoom.ready()
        applyReadingStyle()
        app.current?.let { textPages.ready(it.copy()) }
    }

    fun readingMode() {
        ViewerSettingsUi.readingMode(app, wholeBook = false)
    }

    fun turn(direction: Int) {
        val app = view.context as? MainActivity ?: return
        if (app.bookmarks.step(direction)) return
        if (paged) textPages.turn(direction)
        else if (view.canScrollVertically(direction))
            view.scrollBy(0, direction * (view.height - 24).coerceAtLeast(1))
        refreshFooter()
        app.display.hint()
    }

    fun refreshFooter() {
        val app = view.context as? MainActivity ?: return
        val marks = app.bookmarks.mode()
        footer = footer.copy(
            title = app.bookmarks.label(if (paged) positionLabel() else app.s(R.string.bookmark_navigation)),
            bookmarks = marks,
            previous = app.ready && if (marks) app.bookmarks.canStep(-1) else if (paged) textPages.page > 0 else view.canScrollVertically(-1),
            next = app.ready && if (marks) app.bookmarks.canStep(1) else if (paged) textPages.page < textPages.count - 1 else view.canScrollVertically(1),
            previousLabel = if (marks) R.string.bookmark_previous else R.string.pdf_previous_page,
            nextLabel = if (marks) R.string.bookmark_next else R.string.pdf_next_page,
        )
    }

    override fun bookmarksChanged() = refreshFooter()

    override fun canNavigate(direction: Int): Boolean {
        val history = view.copyBackForwardList()
        val target = history.currentIndex + direction
        val current = view.url ?: return false
        if (target < 0 || target >= history.size) return false
        val url = history.getItemAtIndex(target).url ?: return false
        return MainActivity.sameDocument(Uri.parse(current), Uri.parse(url))
    }

    override fun navigate(direction: Int) {
        if (canNavigate(direction)) {
            view.goBackOrForward(direction)
            (view.context as? MainActivity)?.updateHeader()
        }
    }

    override fun positionLabel(): String =
        if (paged) app.getString(R.string.book_page_count, textPages.page + 1, textPages.count) else view.context.getString(
            R.string.reading_screen,
            1 + view.scrollY.coerceAtLeast(0) / (view.height - 24).coerceAtLeast(1),
        )

    override fun hintData(): ReadingHint = ReadingHint(
        file = app.current?.name.orEmpty(),
        page = if (paged && textPages.count > 0) positionLabel() else "",
        progress = documentProgress().label,
    )

    @Suppress("DEPRECATION")
    override fun documentProgress(): DocumentProgress = DocumentProgress.percent(
        if (paged) textPages.page.toFloat() / (textPages.count - 1).coerceAtLeast(1) else (view.scrollY / (view.contentHeight * view.scale - view.height).coerceAtLeast(1f))
    )

    fun applyReadingStyle() {
        val app = view.context as? MainActivity ?: return
        if (
            !app.standalone &&
                ReadingTheme.override(app.prefs, "html") &&
                view.settings.javaScriptEnabled
        )
            view.evaluateJavascript(
                ReadingStyle(app.prefs, ReadingThemeUi.palette(app), false).script(),
                null,
            )
    }

    @Suppress("DEPRECATION")
    override fun savePosition(ref: DocRef) {
        if (textPages.overview) { textPages.savePosition(ref); ref.pageZoomMode = "grid"; return }
        ref.pageZoomMode = "fit"
        if (paged) { textPages.savePosition(ref); ref.pageZoomMode = if (textPages.overview) "grid" else "fit"; ref.x = 0f; ref.y = 0f; return }
        val scale = view.scale
        if (scale > 0) {
            ref.x = view.scrollX / scale
            ref.y = view.scrollY / scale
        }
    }

    @Suppress("DEPRECATION")
    override fun openBookmark(mark: ReadingBookmark): Boolean {
        val app = view.context as? MainActivity ?: return false
        val current = app.current ?: return false
        current.x = mark.ref.x
        current.y = mark.ref.y
        current.codeY = mark.ref.codeY
        if (paged) {
            current.bookAnchor = mark.ref.bookAnchor
            current.bookOffset = mark.ref.bookOffset
            current.bookProgress = mark.ref.bookProgress
            view.evaluateJavascript("ReaderPages.cancelThumbnails();" + ReaderPosition.restore(mark.ref), null)
            return true
        }
        scrollTo(current.x, current.y)
        return true
    }

    @Suppress("DEPRECATION")
    private fun scrollTo(x: Float, y: Float) {
        if (textPages.available && view.settings.javaScriptEnabled) {
            // Query the live layout, not the last asynchronous overview notification.
            // The overview fixes the source flow in place. Restore it before scrolling, in
            // the same JS task, then notify the native footer of the new mode and position.
            view.evaluateJavascript(
                "ReaderPages.cancelThumbnails();window.scrollTo($x,$y);ReaderPages.onState&&ReaderPages.onState()",
                null,
            )
        } else view.scrollTo(Math.round(x * view.scale), Math.round(y * view.scale))
    }

    override fun sections(): List<BookmarkController.Section> =
        listOf(
            BookmarkController.Section(view.context.getString(R.string.home), "", 0) {
                if (paged) view.evaluateJavascript("ReaderPages.cancelThumbnails();ReaderPages.go(0)", null)
                else scrollTo(0f, 0f)
            }
        )

    override fun find(result: TextSearch.Result): TextSearch = FindController(view, result, (view.context as MainActivity).palette.accent)

    override fun dismissOverview(): Boolean = textPages.leaveThumbnails()

    override fun close() {
        textPages.close()
        textZoom.close()
        view.stopLoading()
        view.destroy()
    }
}
