package app.reader404.ui

import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.ZimCatalog
import app.reader404.formats.ZimDocument
import app.reader404.formats.ZimSite
import app.reader404.library.ReadingBookmark
import app.reader404.reader.DocumentRoute
import app.reader404.reader.ReadingStyle
import app.reader404.reader.ReadingTheme
import app.reader404.reader.TextSearch
import app.reader404.reader.ZoomSettings
import app.reader404.storage.DocRef
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** UI owns only this renderer and its requests. ReadingDocument owns the underlying archive. */
internal class ZimReaderSession(
    private val app: MainActivity,
    private val zim: ZimDocument,
    private val route: DocumentRoute,
    private var visit: Boolean,
) : ReaderSession {
    val view = WebView(app)
    private val ref get() = requireNotNull(app.current)
    private val site = ZimSite(zim, app.s(R.string.zim_articles),
        app.s(R.string.back), app.s(R.string.forward), style())
    private var lookup: Job? = null
    private var generation = 0
    private var closed = false
    override val released = CompletableDeferred<Unit>()
    var footer by mutableStateOf(ReaderFooterState(toolsLabel = R.string.document_menu))
        private set

    private fun style(): ReadingStyle? =
        if (ReadingTheme.override(app.prefs, "html"))
            ReadingStyle(app.prefs, ReadingThemeUi.palette(app), false)
        else null

    private fun active() = !closed && app.readerSession === this

    @Composable
    override fun Content() {
        ReaderWebView(view, Modifier.fillMaxSize())
    }

    fun start() {
        app.configure(view, false)
        ReaderWebSettings.apply(view, network = false, inspector = true)
        view.settings.setSupportZoom(true)
        view.settings.builtInZoomControls = true
        view.settings.displayZoomControls = false
        refreshZoom()
        route.update(ref)
        load(ref.copy(), restore = true)
        app.sourceLayout()
    }

    fun refreshZoom() {
        view.settings.textZoom = ZoomSettings.textValue(app.prefs)
    }

    fun refreshTheme() {
        site.style = style()
        load(ref.copy(), restore = true)
    }

    private fun load(target: DocRef, restore: Boolean) {
        lookup?.cancel()
        lookup = null
        val token = ++generation
        app.detachFinder()
        app.ready = false
        app.loading = true
        ref.chmPath = target.chmPath
        ref.fragment = target.fragment
        ref.x = target.x
        ref.y = target.y
        ref.bookProgress = target.bookProgress
        val uri = site.url(target.chmPath, target.fragment).buildUpon()
            .appendQueryParameter("load", token.toString()).build()
        view.stopLoading()
        view.webViewClient = Client(token, uri, restore)
        view.loadUrl(uri.toString())
        app.updateHeader()
    }

    private inner class Client(
        private val token: Int,
        private val uri: Uri,
        private val restore: Boolean,
    ) : WebViewClient() {
        private var done = false
        private fun current() = active() && token == generation

        override fun shouldInterceptRequest(web: WebView, request: WebResourceRequest): WebResourceResponse {
            val response = site.intercept(request.url, request.isForMainFrame, request.method)
            if (request.isForMainFrame && response.statusCode >= 400) app.main.post { failed() }
            return response
        }

        override fun shouldOverrideUrlLoading(web: WebView, request: WebResourceRequest): Boolean {
            if (current() && request.isForMainFrame && request.method == "GET") follow(request.url)
            return true
        }

        override fun onReceivedError(web: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame && request.url == uri) failed()
        }

        private fun failed() {
            if (current() && !done) {
                done = true
                app.loadPageError(R.string.zim_missing)
            }
        }

        override fun onPageFinished(web: WebView, url: String) {
            if (!current() || done || url.substringBefore('#') != uri.toString().substringBefore('#')) return
            done = true
            view.clearHistory()
            val x = ref.x
            val y = ref.y
            app.ready = true
            app.loading = false
            app.commit(visit)
            visit = false
            app.sourceLayout()
            app.updateHeader()
            if (app.finding) app.attachFinder()
            refreshFooter()
            if (restore && (x > 0 || y > 0 || ref.fragment.isEmpty())) {
                view.postVisualStateCallback(token.toLong(), object : WebView.VisualStateCallback() {
                    @Suppress("DEPRECATION")
                    override fun onComplete(requestId: Long) {
                        if (current()) view.scrollTo(Math.round(x * view.scale), Math.round(y * view.scale))
                    }
                })
            }
        }
    }

    fun follow(uri: Uri) {
        if (!active() || !app.ready) return
        if (!site.owns(uri)) {
            app.toast(R.string.zim_external)
            return
        }
        lookup?.cancel()
        lookup = app.lifecycleScope.launch {
            val key = try {
                withContext(Dispatchers.IO) { site.page(uri) }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
            if (!active()) return@launch
            lookup = null
            if (key == null) app.toast(R.string.zim_missing)
            else jump(key, uri.fragment.orEmpty())
        }
    }

    private fun jump(key: String, fragment: String = "") {
        if (!active() || !app.ready) return
        app.savePosition()
        val target = ref.copy().apply {
            chmPath = key
            this.fragment = fragment
            x = 0f
            y = 0f
            bookProgress = 0f
        }
        route.accept(target, true)
        load(target, restore = false)
    }

    fun home() = jump(zim.catalog.home)
    fun articles() = jump(ZimCatalog.INDEX)

    override fun sourceAvailable() = false
    override fun canNavigate(direction: Int) = route.canMove(direction)

    override fun navigate(direction: Int) {
        if (!active() || !app.ready || !canNavigate(direction)) return
        app.savePosition()
        route.index += direction
        load(route.entries[route.index].copy(), restore = true)
    }

    override fun openBookmark(mark: ReadingBookmark): Boolean {
        if (!active() || mark.ref.chmPath.isEmpty()) return false
        app.savePosition()
        route.accept(mark.ref, true)
        load(mark.ref, restore = true)
        return true
    }

    override fun sections() = listOf(
        BookmarkController.Section(app.s(R.string.zim_home), "", 0, ::home),
        BookmarkController.Section(app.s(R.string.zim_articles), "", 0, ::articles),
    )

    override fun sectionTitle() = R.string.zim_articles

    override fun cancelNavigation(): Boolean {
        val task = lookup ?: return false
        lookup = null
        task.cancel()
        return true
    }

    @Suppress("DEPRECATION")
    override fun savePosition(ref: DocRef) {
        if (!active() || !app.ready || view.scale <= 0f) return
        ref.x = view.scrollX / view.scale
        ref.y = view.scrollY / view.scale
        ref.bookProgress = documentProgress().fraction
        route.update(ref)
    }

    @Suppress("DEPRECATION")
    override fun documentProgress() = DocumentProgress.percent(
        view.scrollY / (view.contentHeight * view.scale - view.height).coerceAtLeast(1f)
    )

    fun refreshFooter() {
        if (!active()) return
        val marks = app.bookmarks.mode()
        footer = ReaderFooterState(
            title = app.bookmarks.label(view.title.orEmpty().ifBlank { ref.label() }),
            bookmarks = marks,
            previous = app.ready && if (marks) app.bookmarks.canStep(-1) else view.canScrollVertically(-1),
            next = app.ready && if (marks) app.bookmarks.canStep(1) else view.canScrollVertically(1),
            previousLabel = if (marks) R.string.bookmark_previous else R.string.pdf_previous_page,
            nextLabel = if (marks) R.string.bookmark_next else R.string.pdf_next_page,
            toolsLabel = R.string.document_menu,
        )
    }

    fun turn(direction: Int) {
        if (!app.bookmarks.step(direction)) view.scrollBy(0, direction * (view.height - 24).coerceAtLeast(1))
    }

    override fun bookmarksChanged() = refreshFooter()

    override fun find(result: TextSearch.Result): TextSearch = object : TextSearch {
        private var closed = false

        init {
            view.setFindListener { index, count, done ->
                if (!closed) result.update(if (count == 0) 0 else index + 1, count, !done)
            }
        }

        override fun query(text: String) {
            view.clearMatches()
            result.update(0, 0, text.isNotEmpty())
            if (text.isNotEmpty()) view.findAllAsync(text)
        }

        override fun next(forward: Boolean) = view.findNext(forward)

        override fun close() {
            closed = true
            view.setFindListener(null)
            view.clearMatches()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        lookup?.cancel()
        view.stopLoading()
        view.destroy()
        app.lifecycleScope.launch(NonCancellable + Dispatchers.IO) {
            try {
                lookup?.join()
                site.close()
            } finally {
                released.complete(Unit)
            }
        }
    }
}
