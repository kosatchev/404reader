package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.library.ReadingBookmark
import app.reader404.reader.FindController
import app.reader404.reader.ReadingStyle
import app.reader404.reader.ReadingSwipe
import app.reader404.reader.ReadingTheme
import app.reader404.reader.TextSearch
import app.reader404.storage.DocRef

import android.net.Uri
import android.view.View
import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxSize
import java.util.function.IntConsumer

internal class WebReaderSession(private val view: WebView) : ReaderSession {
    @JvmField val textZoom: TextZoomController
    @JvmField val swipes: ReadingSwipe

    init {
        swipes =
            ReadingSwipe(
                view,
                IntConsumer { direction ->
                    val app = view.context as? MainActivity
                    if (app != null && app.bookmarks.step(direction)) return@IntConsumer
                    if (view.canScrollVertically(direction)) {
                        view.scrollBy(0, direction * (view.height - 24).coerceAtLeast(1))
                        app?.display?.hint(positionLabel())
                    }
                },
            )
        textZoom = TextZoomController(view, (view.context as? MainActivity)?.standalone == true) {}
    }

    @androidx.compose.runtime.Composable
    override fun Content() {
        ReaderWebView(view, androidx.compose.ui.Modifier.fillMaxSize())
    }

    fun owns(target: View): Boolean = target === view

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
        view.context.getString(
            R.string.reading_screen,
            1 + view.scrollY.coerceAtLeast(0) / (view.height - 24).coerceAtLeast(1),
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
        view.scrollTo(
            Math.round(current.x * view.scale),
            Math.round(current.y * view.scale),
        )
        return true
    }

    override fun sections(): List<BookmarkController.Section> =
        listOf(
            BookmarkController.Section(view.context.getString(R.string.home), "", 0) {
                view.scrollTo(0, 0)
            }
        )

    override fun find(result: TextSearch.Result): TextSearch = FindController(view, result)

    override fun close() {
        textZoom.close()
        view.stopLoading()
        view.destroy()
    }
}
