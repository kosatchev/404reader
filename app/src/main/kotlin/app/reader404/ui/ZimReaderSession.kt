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
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.ZimCatalog
import app.reader404.formats.ZimDocument
import app.reader404.formats.ZimSite
import app.reader404.formats.zim.ZimException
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
import kotlinx.coroutines.delay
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
    private var titleJob: Job? = null
    private var snippetJob: Job? = null
    var titleSearch by mutableStateOf<ZimTitleSearch?>(null, referentialEqualityPolicy())
        private set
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
        titleSearch?.let { ZimTitleDialog(it, ::showTitles, ::chooseTitle, ::visibleTitles, ::dismissTitles) }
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

    private fun load(target: DocRef, restore: Boolean, commitRoute: (() -> Unit)? = null) {
        dismissTitles()
        lookup?.cancel()
        lookup = null
        val token = ++generation
        app.detachFinder()
        app.ready = false
        app.loading = true
        // A saved offset, including zero, takes precedence over the link's original anchor.
        val uri = site.url(target.chmPath, if (restore) "" else target.fragment).buildUpon()
            .appendQueryParameter("load", token.toString()).build()
        view.stopLoading()
        view.webViewClient = Client(token, uri, target, restore, commitRoute)
        view.loadUrl(uri.toString())
        app.updateHeader()
    }

    private inner class Client(
        private val token: Int,
        private val uri: Uri,
        private val target: DocRef,
        private val restore: Boolean,
        private val commitRoute: (() -> Unit)?,
    ) : WebViewClient() {
        private var done = false
        private fun current() = active() && token == generation
        private fun matches(url: String) = url.substringBefore('#') == uri.toString().substringBefore('#')

        override fun shouldInterceptRequest(web: WebView, request: WebResourceRequest): WebResourceResponse {
            val response = site.intercept(request.url, request.isForMainFrame, request.method)
            if (request.isForMainFrame && response.statusCode >= 400 && matches(request.url.toString())) {
                val reason = if (response.statusCode == 413) R.string.zim_limit else R.string.zim_missing
                app.main.post { failed(reason) }
            }
            return response
        }

        override fun shouldOverrideUrlLoading(web: WebView, request: WebResourceRequest): Boolean {
            if (current() && request.isForMainFrame && request.method == "GET") follow(request.url)
            return true
        }

        override fun onReceivedError(web: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame && matches(request.url.toString())) failed(R.string.zim_missing)
        }

        private fun failed(reason: Int) {
            if (!current() || done) return
            done = true
            if (commitRoute == null) {
                app.loadPageError(reason)
                return
            }
            // The failed request replaced WebView's contents. Reload the last successful
            // article once, leaving the route and any forward entries intact.
            load(ref.copy(), restore = true)
            app.loadPageError(reason, recovering = true)
        }

        override fun onPageFinished(web: WebView, url: String) {
            if (!current() || done || !matches(url)) return
            done = true
            view.clearHistory()
            ref.chmPath = target.chmPath
            ref.fragment = target.fragment
            ref.x = target.x
            ref.y = target.y
            ref.bookProgress = target.bookProgress
            ref.overallProgress = target.bookProgress
            commitRoute?.invoke()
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
            if (restore) {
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
        load(target, restore = false) { route.accept(ref, true) }
    }

    fun showTitles(query: String = "", fullText: Boolean = false) {
        if (!active() || !app.ready) return
        lookup?.cancel()
        lookup = null
        snippetJob?.cancel()
        snippetJob = null
        titleJob?.cancel()
        val text = query.take(128)
        val pending = ZimTitleSearch(text, fullText)
        titleSearch = pending
        titleJob = app.lifecycleScope.launch {
            if (text.isNotBlank()) delay(180)
            val result = try {
                val found = zim.searchArticles(text, fullText)
                if (found == null) pending.copy(message = if (fullText) R.string.zim_no_text else R.string.zim_no_index)
                else pending.copy(items = found.items, language = found.language, message = when {
                    found.limited && fullText -> R.string.zim_text_refine
                    found.limited -> R.string.zim_refine
                    text.isBlank() -> null
                    found.items.isEmpty() -> R.string.no_matches
                    else -> null
                })
            } catch (failure: ZimException) {
                pending.copy(message = if (fullText && failure.reason() == ZimException.Reason.LIMIT)
                    R.string.zim_text_limit else R.string.zim_search_failed)
            } catch (_: IOException) {
                pending.copy(message = R.string.zim_search_failed)
            } catch (_: SecurityException) {
                pending.copy(message = R.string.access_error)
            }
            if (active() && titleSearch === pending) titleSearch = result
        }
    }

    private fun visibleTitles(search: ZimTitleSearch, visible: List<ZimDocument.Hit>) {
        if (!active() || titleSearch !== search) return
        snippetJob?.cancel()
        snippetJob = null
        val missing = visible.filter { it.key !in search.snippets }
        if (missing.isEmpty()) return
        snippetJob = app.lifecycleScope.launch {
            // Let the list settle before asking the archive to decompress a cluster.
            delay(150)
            for (hit in missing) {
                val snippet = try {
                    zim.snippet(hit, search.query.trim(), search.language)
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    return@launch
                }
                if (!active() || titleSearch !== search) return@launch
                search.snippets[hit.key] = snippet
            }
        }
    }

    fun chooseTitle(hit: ZimDocument.Hit) {
        if (titleSearch?.items?.contains(hit) != true) return
        if (app.finding) app.closeSearch()
        jump(hit.key)
    }

    fun dismissTitles() {
        snippetJob?.cancel()
        snippetJob = null
        titleJob?.cancel()
        titleJob = null
        titleSearch = null
    }

    override fun dismissTransientUI(): Boolean {
        if (titleSearch == null) return false
        dismissTitles()
        return true
    }

    fun home() = jump(zim.catalog.home)
    fun articles() = jump(ZimCatalog.INDEX)

    override fun sourceAvailable() = false
    override fun canNavigate(direction: Int) = route.canMove(direction)

    override fun navigate(direction: Int) {
        if (!active() || !app.ready || !canNavigate(direction)) return
        app.savePosition()
        val destination = route.index + direction
        load(route.entries[destination].copy(), restore = true) { route.index = destination }
    }

    override fun openBookmark(mark: ReadingBookmark): Boolean {
        if (!active() || mark.ref.chmPath.isEmpty()) return false
        val target = mark.ref.copy()
        lookup?.cancel()
        lookup = app.lifecycleScope.launch {
            val key = try {
                withContext(Dispatchers.IO) { zim.catalog.page(target.chmPath) }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
            if (!active()) return@launch
            lookup = null
            if (key == null) {
                app.toast(R.string.zim_missing)
                return@launch
            }
            app.savePosition()
            target.chmPath = key
            load(target, restore = true) { route.accept(ref, true) }
        }
        return true
    }

    override fun sections() = listOf(
        BookmarkController.Section(app.s(R.string.zim_find_title), "", 0) { showTitles() },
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
        ref.overallProgress = ref.bookProgress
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
        dismissTitles()
        lookup?.cancel()
        view.destroyReaderView()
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
