package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.BookContent
import app.reader404.formats.BookScroll
import app.reader404.formats.ChmSearchIndex
import app.reader404.formats.ChmTextCodec
import app.reader404.formats.EbookBook
import app.reader404.formats.MarkdownAssets
import app.reader404.formats.OfficeDocument
import app.reader404.formats.SiteServer
import app.reader404.library.DocumentSnapshot
import app.reader404.library.ReadingBookmark
import app.reader404.reader.BookSearch
import app.reader404.reader.BookSearchState
import app.reader404.reader.BookStyle
import app.reader404.reader.DocumentKind
import app.reader404.reader.DocumentRoute
import app.reader404.reader.FindController
import app.reader404.reader.ReaderPosition
import app.reader404.reader.ReadingStyle
import app.reader404.reader.ReadingSwipe
import app.reader404.reader.ReadingTheme
import app.reader404.reader.TextSearch
import app.reader404.reader.ZoomSettings
import app.reader404.storage.DocRef

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlin.math.*
import kotlinx.coroutines.*

internal class BookReaderSession(
    app: MainActivity,
    book: BookContent,
    visit: Boolean,
    private val route: DocumentRoute,
    val searchModel: BookSearch,
) : ReaderSession {
    @JvmField val app: MainActivity
    @JvmField val book: BookContent
    private val document: DocRef
        get() = requireNotNull(app.current)

    @JvmField val view: android.webkit.WebView
    var footer by mutableStateOf(ReaderFooterState())
        private set

    private var menuExpanded by mutableStateOf(false)
    private var localDialog by mutableStateOf<BookDialog?>(null)
    val dialog: BookDialog?
        get() = if (searchModel.changes.value.visible && !searchModel.changes.value.inline) BookDialog.Search else localDialog

    @JvmField var inspector: MarkdownInspectorDialog? = null
    private val positionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var chapterLookup: Job? = null
    private var chapterGeneration = 0
    private val pageScroll = ZoomTransition()
    @JvmField var chapterPending = false
    private val contentWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val navigation
        get() = route.entries

    @JvmField val visit: Boolean
    private val releaseSignal = kotlinx.coroutines.CompletableDeferred<Unit>()
    override val released: kotlinx.coroutines.Deferred<Unit>
        get() = releaseSignal

    @Volatile @JvmField var closed: Boolean = false
    var navIndex: Int
        get() = route.index
        private set(value) {
            route.index = value
        }

    @JvmField var loadToken: Int = 0
    @JvmField var first: Boolean = true
    @JvmField var restorePosition: Boolean = false
    @JvmField var pageFailed: Boolean = false
    @JvmField var pendingFind: String = ""
    private var scrollProgress by mutableStateOf(0f)
    private val chapterWeights = book.chapters.map { (book.entry(it)?.length ?: 1L).coerceAtLeast(1L) }
    private val chapterOffsets = LongArray(chapterWeights.size + 1).also { offsets ->
        for (i in chapterWeights.indices) offsets[i + 1] = offsets[i] + chapterWeights[i]
    }
    private val totalWeight = chapterOffsets.last().coerceAtLeast(1L)
    @Volatile private var scrollHtml = ""
    private var captureRetries = 0
    val scrollMode: Boolean
        get() = app.prefs.getBoolean("book_scroll", false) && document.chmPath in book.chapters
    private val paged: Boolean
        get() = !scrollMode && app.prefs.getBoolean("book_paged", false)
    private val captureScript: String
        get() = if (scrollMode) "window.ReaderScroll?ReaderScroll.capture():null" else ReaderPosition.CAPTURE
    val indexing
        get() = searchModel.changes.value.indexing

    val indexState
        get() = searchModel.changes.value.index

    val results
        get() = searchModel.changes.value.results

    val queryText
        get() = searchModel.changes.value.query

    val searchVisible
        get() = searchModel.changes.value.visible

    val searchStatus: String
        get() = searchStatus(searchModel.changes.value)

    fun searchStatus(work: BookSearchState): String {
        var status =
            app.getString(R.string.chm_index_progress, work.index.indexed, work.index.total)
        if (work.index.limited) status += " · " + s(R.string.chm_index_limit)
        else if (work.index.failed > 0)
            status += " · " + app.getString(R.string.chm_index_failed, work.index.failed)
        else if (!work.indexing && !work.index.complete)
            status += " · " + s(R.string.chm_index_stopped)
        if (!work.indexing && work.query.isNotEmpty())
            status += "\n" + app.getString(R.string.chm_results, work.results.size)
        if (work.error) status += "\n" + s(R.string.chm_search_error)
        return status
    }

    @JvmField var gestureX: Float = 0f
    @JvmField var gestureY: Float = 0f
    @JvmField var gestureTime: Long = 0
    @JvmField var gestureMultiple: Boolean = false
    @JvmField var gesturePaging: Boolean = false
    @JvmField val captureRun: java.lang.Runnable = object : Runnable {
        override fun run() {
            capturePosition()
        }
    }

    @JvmField val textZoom: TextZoomController
    @JvmField val swipes: ReadingSwipe

    init {
        this.app = app
        this.book = book
        this.visit = visit
        view = if (book.format == "chm") android.webkit.WebView(app) else EnergyWebView(app, app.webPower)
        app.configure(view, false)
        view.setBackgroundColor(app.palette.background)
        // Source scripts remain governed by CSP; trusted positioning/layout scripts need
        // JavaScript.
        view.getSettings().setJavaScriptEnabled(true)
        configureReadingStyle()
        textZoom =
            TextZoomController(
                view,
                !book.format.equals("chm"),
                {
                    if (book.format.equals("chm")) ChmLayoutUi.apply(view, ChmLayoutUi.mode(app, book))
                },
            )
        textZoom.codeAware = book.format.equals("md")
        view.setWebViewClient(Client())
        footer =
            footer.copy(
                sourceLabel =
                    if (isFormattedDocument()) R.string.word_markup else R.string.show_source,
                toolsLabel = if (book.format == "chm") R.string.chm_tools else R.string.book_tools,
            )

        view.setOnScrollChangeListener(
            android.view.View.OnScrollChangeListener {
                v: android.view.View,
                x: Int,
                y: Int,
                oldX: Int,
                oldY: Int ->
                app.main.removeCallbacks(app.persist)
                app.main.postDelayed(app.persist, 700)
                app.main.removeCallbacks(captureRun)
                app.main.postDelayed(captureRun, 160)
                updateBar()
            }
        )
        swipes =
            ReadingSwipe(
                view,
                java.util.function.IntConsumer { direction: Int -> this.turn(direction) },
            )
        view.setOnTouchListener(
            android.view.View.OnTouchListener {
                v: android.view.View,
                event: android.view.MotionEvent ->
                if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                    pageScroll.cancel()
                    WrapTransition.cancel(view)
                }
                if (textZoom.touch(event) || swipes.touch(event)) return@OnTouchListener true
                val action = event.getActionMasked()
                if (action == android.view.MotionEvent.ACTION_DOWN) {
                    gestureX = event.getX()
                    gestureY = event.getY()
                    gestureTime = event.getEventTime()
                    gestureMultiple = false
                    gesturePaging = false
                }
                if (
                    event.getPointerCount() > 1 ||
                        action == android.view.MotionEvent.ACTION_POINTER_DOWN
                )
                    gestureMultiple = true
                val dx = event.getX() - gestureX
                val dy = event.getY() - gestureY
                val paged =
                    paged &&
                        !gestureMultiple &&
                        view.getScale() <= app.getResources().getDisplayMetrics().density * 1.1f
                if (
                    action == android.view.MotionEvent.ACTION_MOVE &&
                        paged &&
                        event.getEventTime() - gestureTime < 350 &&
                        abs(dy) > dp(24f) &&
                        abs(dy) > abs(dx) * 1.4f
                ) {
                    if (!gesturePaging) {
                        val cancel = android.view.MotionEvent.obtain(event)
                        cancel.setAction(android.view.MotionEvent.ACTION_CANCEL)
                        view.onTouchEvent(cancel)
                        cancel.recycle()
                    }
                    gesturePaging = true
                }
                if (action == android.view.MotionEvent.ACTION_UP) {
                    if (gesturePaging) {
                        val delta = if (abs(dx) > abs(dy)) dx else dy
                        if (abs(delta) > dp(50f)) turn(if (delta < 0) 1 else -1)
                        gesturePaging = false
                        return@OnTouchListener true
                    }
                    if (
                        !gestureMultiple &&
                            !app.display.active() &&
                            app.prefs.getBoolean("autohide", false) &&
                            !app.sourceOpen &&
                            !app.finding
                    ) {
                        if (dy < -dp(70f)) app.hidePanels(true)
                        else if (dy > dp(70f)) app.hidePanels(false)
                    }
                }
                gesturePaging
            }
        )
        route.update(document)
        updateBar()
    }

    fun active(): Boolean {
        return !closed && app.readerSession === this
    }

    fun dp(value: Float): Int {
        return java.lang.Math.round(value * app.getResources().getDisplayMetrics().density)
    }

    fun s(id: Int): String {
        return app.getString(id)
    }

    fun start() {
        load(document.copy(), false, true, "")
    }

    fun updateBar() {
        val at = book.chapters.indexOf(document.chmPath)
        val paged = paged
        val bookmarkMode = app.bookmarks.mode()
        footer =
            footer.copy(
                bookmarks = bookmarkMode,
                title =
                    app.bookmarks.label(
                        (if (at >= 0) "${at + 1} / ${book.chapters.size}  ·  " else "") +
                            book.label(document.chmPath) +
                            (if (book.format == "chm") "" else "  ·  ${progress()}%")
                    ),
                previousLabel =
                    if (bookmarkMode) R.string.bookmark_previous
                    else if (paged) R.string.pdf_previous_page else R.string.chm_previous,
                nextLabel =
                    if (bookmarkMode) R.string.bookmark_next
                    else if (paged) R.string.pdf_next_page else R.string.chm_next,
                previous =
                    if (bookmarkMode) app.bookmarks.canStep(-1)
                    else if (scrollMode) false else at > 0 || paged && view.canScrollVertically(-1),
                next =
                    if (bookmarkMode) app.bookmarks.canStep(1)
                    else if (scrollMode) false else
                        at >= 0 && at < book.chapters.size - 1 ||
                            paged && view.canScrollVertically(1),
            )
        app.display.hint(positionLabel())
    }

    @androidx.compose.runtime.Composable
    override fun Content() {

        Column(Modifier.fillMaxSize()) {
            ReaderWebView(view, Modifier.fillMaxWidth().weight(1f))
            if (!app.workspace.value.sourceVisible) ReaderFooter(
                footer,
                ReaderFooterActions(
                    { turn(-1) },
                    { turn(1) },
                    { app.bookmarks.show(app.bookmarks.mode()) },
                    { app.toggleSource() },
                    { menuExpanded = true },
                ),
            ) {
                ReaderDocumentMenu(tools(), menuExpanded, { menuExpanded = false })
            }
        }
        BookDialogs(this@BookReaderSession)
    }

    override fun fullscreen(on: Boolean) {
        footer = footer.copy(visible = !on)
        if (on) menuExpanded = false
    }

    override fun positionLabel(): String {
        if (app.bookmarks.mode()) return footer.title
        val label = book.label(document.chmPath)
        if (paged)
            return (app.getString(
                R.string.reading_screen,
                1 + max(0, view.getScrollY()) / max(1, view.getHeight() - dp(24f)),
            ) + " · " + label)
        val at = book.chapters.indexOf(document.chmPath)
        return (if (at >= 0) (at + 1).toString() + " / " + book.chapters.size + " · " else "") +
            label
    }

    fun progress(): Int {
        if (scrollMode) return (scrollProgress * 100).roundToInt()
        val at = max(0, book.chapters.indexOf(document.chmPath))
        val max = max(0f, view.getContentHeight() * view.getScale() - view.getHeight())
        val ratio = if (max > 0) ReaderPosition.clamp((view.getScrollY() / max).toDouble())
            else if (at == book.chapters.lastIndex) 1f else 0f
        return (((chapterOffsets.getOrNull(at) ?: 0L) + ratio * (chapterWeights.getOrNull(at) ?: 1L)) /
            totalWeight * 100).roundToInt().coerceIn(0, 100)
    }

    override fun documentProgress(): DocumentProgress =
        DocumentProgress.percent(if (scrollMode) scrollProgress else progress() / 100f)

    fun turn(direction: Int) {
        if (chapterPending) return
        if (app.bookmarks.step(direction)) return
        if (android.net.Uri.parse(view.url ?: "").path == BookScroll.PATH) return
        if (paged && view.canScrollVertically(direction)) {
            val target = (view.scrollY + direction * max(1, view.height - dp(24f)))
                .coerceIn(0, max(0, (view.contentHeight * view.scale).toInt() - view.height))
            pageScroll.start(view.context, view.scrollY.toFloat(), target.toFloat(),
                { view.scrollTo(view.scrollX, it.roundToInt()) }, {})
        } else if (
            paged &&
                direction < 0 &&
                book.chapters.indexOf(document.chmPath) > 0
        ) {
            val path = book.chapters.get(book.chapters.indexOf(document.chmPath) - 1)
            readChapter(path) { saved ->
                if (saved != null) withPosition({ load(saved, true, true, "") })
                else {
                    val previous = document.copy()
                    previous.chmPath = path
                    previous.fragment = ""
                    previous.bookAnchor = ""
                    previous.bookProgress = 1f
                    previous.codeY = 0f
                    previous.y = 0f
                    previous.x = 0f
                    previous.bookOffset = 0f
                    load(previous, true, true, "")
                }
            }
        } else step(direction)
    }

    fun capturePosition() {
        if (!active() || !app.ready) return
        val token = loadToken
        val path = document.chmPath
        view.evaluateJavascript(
            captureScript,
            android.webkit.ValueCallback { result: String ->
                if (
                    active() &&
                        token == loadToken &&
                        path.equals(document.chmPath) &&
                        applyCapturedPosition(result)
                ) {
                    navigation.set(navIndex, document.copy())
                    app.libraryState.persist(document)
                    captureRetries = 0
                } else if (active() && scrollMode && token == loadToken && ++captureRetries <= 30) {
                    app.main.removeCallbacks(captureRun)
                    app.main.postDelayed(captureRun, 350)
                }
            },
        )
    }

    fun withPosition(change: java.lang.Runnable) {
        app.savePosition()
        val done = java.util.concurrent.atomic.AtomicBoolean()
        val token = loadToken
        view.evaluateJavascript(
            captureScript,
            android.webkit.ValueCallback { result: String ->
                if (active() && token == loadToken && done.compareAndSet(false, true)) {
                    applyCapturedPosition(result)
                    change.run()
                }
            },
        )
        app.main.postDelayed(
            {
                if (active() && token == loadToken && done.compareAndSet(false, true)) change.run()
            },
            250,
        )
    }

    fun applyCapturedPosition(raw: String): Boolean {
        if (!scrollMode) return ReaderPosition.apply(raw, document)
        return try {
            val value = org.json.JSONTokener(raw).nextValue()
            val data = if (value is org.json.JSONObject) value else org.json.JSONObject(value.toString())
            val path = data.getString("path")
            if (path !in book.chapters) return false
            if (path != document.chmPath) {
                app.libraryState.persist(document.copy())
                document.chmPath = path
                if (app.sourceOpen) app.loadSource(false, false, false)
            }
            document.fragment = ""
            if (!ReaderPosition.apply(data.toString(), document)) return false
            document.x = 0f
            document.y = 0f
            scrollProgress = ReaderPosition.clamp(data.optDouble("overall"))
            updateBar()
            finishPendingFind()
            true
        } catch (_: Exception) { false }
    }

    fun configureReadingStyle() {
        val pagePalette = ReadingThemeUi.palette(app)
        val group = ReadingTheme.group(book)
        val override = ReadingTheme.override(app.prefs, group)
        book.readerCss =
            if (book.format.equals("chm")) ChmLayoutUi.readerCss(app, book)
            else if (override) BookStyle.css(app.prefs, app.palette, true) else ""
        book.readerStyle =
            if (override && !group.isEmpty())
                ReadingStyle(
                    app.prefs,
                    pagePalette,
                    !book.format.equals("chm"),
                    !book.format.equals("chm") || ChmLayoutUi.mode(app, book).equals("adapt"),
                )
            else null
        if (book.format.equals("md")) {
            book.readerCss += MarkdownAssets.css(pagePalette)
            book.readerLanguage =
                app.getResources().getConfiguration().getLocales().get(0).getLanguage()
        }
        view.setBackgroundColor(
            if (override) pagePalette.background else android.graphics.Color.WHITE
        )
    }

    fun reloadReading() {
        configureReadingStyle()
        load(document.copy(), false, true, "")
    }

    fun step(direction: Int) {
        if (scrollMode) return
        if (chapterPending) return
        val at = book.chapters.indexOf(document.chmPath) + direction
        if (at >= 0 && at < book.chapters.size)
            withPosition({ open(BookContent.Target(book.chapters.get(at), ""), "") })
    }

    fun open(target: BookContent.Target, find: String) {
        if (book is EbookBook)
            try {
                val linked = book.linkedDocument(target)
                if (linked != null) {
                    linked.fragment = target.fragment
                    app.open(linked, true, true, false)
                    return
                }
            } catch (failure: java.io.IOException) {
                app.toast(R.string.chm_missing)
                return
            }
        if (book.isNote(target)) {
            contentWorker.execute({
                try {
                    val text = book.note(target)
                    app.main.post({
                        if (active() && text != null) {
                            showDialog(BookDialog.Text(s(R.string.book_note), text))
                        }
                    })
                } catch (ignored: java.io.IOException) {}
            })
            return
        }

        if (!active() || book.entry(target.path) == null) {
            if (active()) app.toast(R.string.chm_missing)
            return
        }
        val ref = document.copy()
        ref.chmPath = target.path
        ref.fragment = target.fragment
        ref.codeY = 0f
        ref.y = ref.codeY
        ref.x = ref.y
        ref.bookAnchor = ""
        ref.bookProgress = 0f
        ref.bookOffset = ref.bookProgress
        if (scrollMode && target.path in book.chapters) load(ref, true, false, find, true)
        else if (target.fragment.isEmpty() && find.isEmpty()) {
            readChapter(target.path) { saved ->
                if (saved != null) ref.copyProgress(saved)
                load(ref, true, saved != null, find)
            }
        } else load(ref, true, false, find)
    }

    private fun readChapter(path: String, result: (DocRef?) -> Unit) {
        val generation = ++chapterGeneration
        chapterLookup?.cancel()
        val token = loadToken
        app.savePosition()
        val snapshot = DocumentSnapshot.capture(document)
        chapterPending = true
        app.ready = false
        app.loading = true
        app.updateHeader()
        app.sourceLayout()
        chapterLookup = positionScope.launch {
            try {
                val saved = app.libraryState.library.chapter(snapshot, path)?.restore()
                if (active() && token == loadToken && generation == chapterGeneration) result(saved)
            } finally {
                if (generation == chapterGeneration) {
                    chapterPending = false
                    if (active()) app.updateHeader()
                }
            }
        }
    }

    @JvmOverloads
    fun load(destination: DocRef, append: Boolean, restore: Boolean, find: String, jump: Boolean = false) {
        if (!active()) return
        if (!first && !scrollMode && destination.chmPath != document.chmPath) WrapTransition.hold(view)
        pageScroll.cancel()
        ++chapterGeneration
        chapterLookup?.cancel()
        chapterPending = false
        if (!first) app.savePosition()
        if (append) {
            navigation.set(navIndex, document.copy())
            while (navigation.size > navIndex + 1) navigation.removeAt(navigation.size - 1)
            navigation.add(destination.copy())
            navIndex = navigation.size - 1
        }
        document.chmPath = destination.chmPath
        document.fragment = destination.fragment
        document.x = destination.x
        document.y = destination.y
        document.codeY = destination.codeY
        document.bookAnchor = destination.bookAnchor
        document.bookOffset = destination.bookOffset
        document.bookProgress = destination.bookProgress
        restorePosition = restore
        pageFailed = false
        pendingFind = find
        loadToken++
        captureRetries = 0
        app.ready = false
        app.sourceReady = false
        app.sourceEpoch++
        app.loading = true
        if (app.finding && app.finder !is BookTextSearch) app.detachFinder()
        val inScroll = scrollMode && android.net.Uri.parse(view.url ?: "").path == BookScroll.PATH
        if (!jump || !inScroll) view.stopLoading()
        if (scrollMode && destination.chmPath in book.chapters) {
            val position = org.json.JSONObject().apply {
                put("path", destination.chmPath)
                put("fragment", if (restore && (destination.bookAnchor.isNotEmpty() || destination.bookProgress > 0)) "" else destination.fragment)
                put("anchor", if (restore) destination.bookAnchor else "")
                put("offset", if (restore) destination.bookOffset else 0f)
                put("ratio", if (restore) destination.bookProgress else 0f)
            }
            scrollHtml = BookScroll.html(book, destination.chmPath, position,
                app.assets.open("reader/scroll.js").bufferedReader().use { it.readText() },
                String.format("#%06x", ReadingThemeUi.palette(app).background and 0xffffff),
                if (book.format == "chm") "" else TextZoomController.REFLOW)
            if (jump && inScroll) {
                view.evaluateJavascript("ReaderScroll.go($position)", null)
                app.ready = true
                app.loading = false
                app.commit(false)
                app.main.removeCallbacks(captureRun)
                app.main.postDelayed(captureRun, 200)
            } else view.loadUrl(book.url(BookContent.Target(BookScroll.PATH, "")) + "?load=$loadToken")
        } else view.loadUrl(book.url(BookContent.Target(destination.chmPath, destination.fragment)))
        if (app.sourceOpen) app.loadSource(false, false, false)
        updateBar()
        app.updateHeader()
        app.sourceLayout()
        if (jump && inScroll) (app.finder as? BookTextSearch)?.pageReady()
    }

    override fun savePosition(ref: DocRef) {
        if (android.net.Uri.parse(view.url ?: "").path == BookScroll.PATH) return
        val scale = view.getScale()
        if (scale > 0) {
            ref.x = view.getScrollX() / scale
            ref.y = view.getScrollY() / scale
        }
        val max = max(0f, view.getContentHeight() * scale - view.getHeight())
        if (max > 0) ref.bookProgress = ReaderPosition.clamp((view.getScrollY() / max).toDouble())
        if (ref == document && navIndex < navigation.size) navigation.set(navIndex, ref.copy())
    }

    override fun find(result: TextSearch.Result): TextSearch =
        BookTextSearch(this, result, app.searchWholeDocument)


    override fun canNavigate(direction: Int): Boolean {
        return !chapterPending &&
            navIndex + direction >= 0 &&
            navIndex + direction < navigation.size
    }

    override fun navigate(direction: Int) {
        if (!active() || !canNavigate(direction)) return
        val target = navIndex + direction
        val destination = navigation.get(target).copy()
        load(destination, false, true, "")
        navIndex = target
        app.updateHeader()
    }

    inner class Client : android.webkit.WebViewClient() {
        override fun shouldInterceptRequest(
            web: android.webkit.WebView,
            request: android.webkit.WebResourceRequest,
        ): android.webkit.WebResourceResponse? {
            return intercept(request.getUrl())
        }

        override fun shouldOverrideUrlLoading(
            web: android.webkit.WebView,
            request: android.webkit.WebResourceRequest,
        ): Boolean {
            if (closed) return true
            val uri = request.getUrl()
            try {
                val target = book.target(uri.toString(), document.chmPath)
                if (target != null) {
                    if (!request.isForMainFrame()) return false
                    open(target, "")
                    return true
                }
            } catch (ignored: java.io.IOException) {
                app.toast(R.string.chm_missing)
                return true
            }
            if (!request.isForMainFrame()) return !app.prefs.getBoolean("network", false)
            if (request.hasGesture()) app.pdfLink(uri.toString())
            return true
        }

        override fun onPageFinished(web: android.webkit.WebView, url: String) {
            if (!active() || pageFailed) return
            try {
                val loaded = book.target(url, document.chmPath)
                if (loaded == null || !(loaded.path == document.chmPath || scrollMode && loaded.path == BookScroll.PATH)) return
            } catch (ignored: java.io.IOException) {
                return
            }
            textZoom.ready()
            val revealToken = loadToken
            if (WrapTransition.pending(view))
                app.main.postDelayed({ if (active() && revealToken == loadToken) WrapTransition.reveal(view) }, 240)
            app.ready = true
            document.title = book.title
            val title = if (scrollMode) null else web.getTitle()
            if (title != null && !title.isEmpty() && !title.startsWith("https:"))
                book.labels.put(BookContent.key(document.chmPath), title)
            if (first) {
                app.commit(visit)
                first = false
            } else app.commit(false)
            if (!scrollMode && restorePosition && (document.x != 0f || document.y != 0f)) {
                val x = document.x
                val y = document.y
                val token = loadToken
                app.main.postDelayed(
                    {
                        if (active() && token == loadToken)
                            view.scrollTo(
                                java.lang.Math.round(x * view.getScale()),
                                java.lang.Math.round(y * view.getScale()),
                            )
                    },
                    160,
                )
            }
            if (!scrollMode && restorePosition && (!document.bookAnchor.isEmpty() || document.bookProgress > 0)) {
                val token = loadToken
                val position = document.copy()
                app.main.postDelayed(
                    {
                        if (active() && token == loadToken) {
                            if (position.bookAnchor.isEmpty()) {
                                val max =
                                    max(
                                        0f,
                                        view.getContentHeight() * view.getScale() -
                                            view.getHeight(),
                                    )
                                view.scrollTo(0, java.lang.Math.round(max * position.bookProgress))
                            }
                            view.evaluateJavascript(ReaderPosition.restore(position), null)
                        }
                    },
                    200,
                )
            }
            restorePosition = false
            app.loading = false
            app.main.removeCallbacks(captureRun)
            app.main.postDelayed(captureRun, 200)
            updateBar()
            app.updateHeader()
            app.sourceLayout()
            if (!scrollMode) finishPendingFind()
            else if (pendingFind.isEmpty() && app.finding && !app.searchCode) app.attachFinder()
        }

        override fun onReceivedError(
            web: android.webkit.WebView,
            request: android.webkit.WebResourceRequest,
            error: android.webkit.WebResourceError,
        ) {
            if (active() && request.isForMainFrame()) {
                pageFailed = true
                WrapTransition.cancel(view)
                app.loadPageError(R.string.chm_missing)
            }
        }

        override fun onReceivedHttpError(
            web: android.webkit.WebView,
            request: android.webkit.WebResourceRequest,
            response: android.webkit.WebResourceResponse,
        ) {
            if (active() && request.isForMainFrame()) {
                pageFailed = true
                WrapTransition.cancel(view)
                app.loadPageError(R.string.chm_missing)
            }
        }
    }

    private fun finishPendingFind() {
        if (pendingFind.isNotEmpty()) {
            val query = pendingFind
            pendingFind = ""
            app.startSearch(false)
            app.changeSearch(query)
            app.dismissKeyboard()
            view.requestFocus()
        } else if (!scrollMode && app.finding && !app.searchCode) app.attachFinder()
    }

    fun intercept(uri: android.net.Uri): android.webkit.WebResourceResponse? {
        try {
            if (closed) return SiteServer.denied()
            if (book.format.equals("md") && MarkdownAssets.owns(uri))
                return MarkdownAssets.intercept(app, uri)
            if (!book.host.equals(uri.getHost()) || !"https".equals(uri.getScheme())) {
                if (mutableListOf<String>("data", "blob").contains(uri.getScheme())) return null
                if (
                    mutableListOf<String>("http", "https").contains(uri.getScheme()) &&
                        app.prefs.getBoolean("network", false)
                )
                    return null
                return SiteServer.denied()
            }
            val target = book.target(uri.toString(), "/")
            if (target?.path == BookScroll.PATH && scrollMode) {
                return android.webkit.WebResourceResponse("text/html", "UTF-8", 200, "OK",
                    mapOf("Cache-Control" to "no-store", "Content-Security-Policy" to
                        "default-src 'none'; frame-src 'self'; style-src 'unsafe-inline'; script-src 'nonce-${book.readerNonce}'"),
                    java.io.ByteArrayInputStream(scrollHtml.toByteArray(Charsets.UTF_8)))
            }
            if (target == null || book.entry(target.path) == null)
                return android.webkit.WebResourceResponse(
                    "text/plain",
                    "UTF-8",
                    404,
                    "Not found",
                    java.util.Collections.singletonMap<String, String>("Cache-Control", "no-store"),
                    java.io.ByteArrayInputStream(ByteArray(0)),
                )
            var mime = book.mime(target.path)
            var encoding: String? = null
            var data: java.io.InputStream
            if (book.isPage(target.path) && !DocumentKind.extension(target.path).equals("txt")) {
                mime = "text/html"
                encoding = "UTF-8"
                data =
                    java.io.ByteArrayInputStream(
                        book
                            .renderedHtml(target.path)
                            .toByteArray(java.nio.charset.StandardCharsets.UTF_8)
                    )
            } else if (
                mime.startsWith("text/") ||
                    mime.contains("xml") ||
                    mime.contains("javascript") ||
                    mime.contains("json")
            ) {
                encoding = "UTF-8"
                data =
                    java.io.ByteArrayInputStream(
                        book
                            .decode(book.read(target.path, BookContent.HTML_LIMIT))
                            .toByteArray(java.nio.charset.StandardCharsets.UTF_8)
                    )
            } else data = book.stream(target.path)
            if (view is EnergyWebView && mime.startsWith("image/")) {
                val image = book.inspectImage(target.path, data)
                data = image.stream
                view.imageMotion(uri.toString().substringBefore('#'), image.kind.code)
            }
            val headers = java.util.HashMap<String, String>()
            headers.put("Cache-Control", "no-store")
            headers.put("X-Content-Type-Options", "nosniff")
            val remote = if (app.prefs.getBoolean("network", false)) " http: https:" else ""
            headers.put(
                "Content-Security-Policy",
                ("default-src 'self' data: blob: 'unsafe-inline' 'unsafe-eval'" +
                    remote +
                    (if (book.format.equals("md"))
                        (";script-src 'nonce-" +
                            book.readerNonce +
                            "';style-src 'self' 'unsafe-inline' " +
                            MarkdownAssets.ORIGIN +
                            remote +
                            ";font-src 'self' " +
                            MarkdownAssets.ORIGIN +
                            ";connect-src 'none'")
                    else if (
                        !book.format.equals("chm") || !app.prefs.getBoolean("javascript", true)
                    )
                        "; script-src 'none'"
                    else "") +
                    "; object-src 'none'; base-uri 'self'; form-action 'none'; worker-src 'none'"),
            )
            return android.webkit.WebResourceResponse(mime, encoding, 200, "OK", headers, data)
        } catch (failure: java.lang.Exception) {
            return SiteServer.denied()
        } catch (failure: java.lang.OutOfMemoryError) {
            return SiteServer.denied()
        }
    }

    fun chapterTopics(): MutableList<BookContent.Topic> {
        val topics = java.util.ArrayList<BookContent.Topic>()
        for (path in book.chapters) topics.add(
            BookContent.Topic(book.label(path), BookContent.Target(path, ""), 0)
        )
        return topics
    }

    fun isFormattedDocument(): Boolean {
        return isWord() || OfficeDocument.format(book.format)
    }

    fun isWord(): Boolean {
        return book.format.equals("doc") || book.format.equals("docx")
    }

    fun tools(): List<ReaderToolEntry> {
        val view = mutableListOf(
            ReaderToolEntry(12, s(R.string.book_read_mode), action = ::readingMode),
            ReaderToolEntry(R.string.book_reading_settings, s(R.string.book_reading_settings), action = ::readingSettings),
            ReaderToolEntry(R.string.zoom_text_settings, s(R.string.zoom_text_settings), action = { ZoomSettingsUi.text(app) }),
            ReaderToolEntry(8, s(R.string.chm_text_size), action = ::textSize),
            ReaderToolEntry(13, s(R.string.reading_theme), action = { ReadingThemeUi.choose(app) }),
        )
        if (book.format == "chm") view.add(ReaderToolEntry(R.string.chm_layout,
            s(R.string.chm_layout), action = { ChmLayoutUi.choose(this) }))
        val group = ReadingTheme.group(book)
        if (group.isNotEmpty()) view.add(ReaderToolEntry(14, s(R.string.reading_override),
            checked = ReadingTheme.override(app.prefs, group), action = {
                app.prefs.edit().putBoolean(ReadingTheme.key(group),
                    !ReadingTheme.override(app.prefs, group)).apply()
                withPosition(::reloadReading)
            }))
        val instruments = mutableListOf(
            ReaderToolEntry(9, s(R.string.chm_copy_text), action = ::copyText),
        )
        if (book.format != "epub" && !isFormattedDocument())
            view.add(ReaderToolEntry(11, s(R.string.chm_encoding), action = ::encoding))
        if (book.format == "chm") instruments.add(ReaderToolEntry(2, s(R.string.chm_index), action = {
            if (book.index.isEmpty()) app.toast(R.string.chm_no_index)
            else topics(R.string.chm_index, book.index)
        }))
        return DocumentTools.menu(app,
            ReaderToolEntry(6, s(R.string.add_reading_bookmark), action = { app.bookmarks.add(null) }),
            view, instruments)
    }

    fun showDialog(value: BookDialog) {
        dismissDialog()
        inspector?.dismiss()
        if (value is BookDialog.Search) searchModel.show() else localDialog = value
    }

    fun dismissDialog() {
        if (searchVisible) searchModel.dismiss()
        localDialog = null
    }

    fun selectOption(which: Int) {
        val choice = dialog as? BookDialog.Choices ?: return
        if (which !in choice.labels.indices) return
        dismissDialog()
        choice.select(which)
    }

    fun topics(title: Int, topics: List<BookContent.Topic>) {
        showDialog(BookDialog.Topics(s(title), topics.toList()))
    }

    fun bookmarks() {
        app.bookmarks.show(true)
    }

    override fun sections(): MutableList<BookmarkController.Section> {
        val result = java.util.ArrayList<BookmarkController.Section>()
        for (topic in book.contents) if (topic.target != null)
            result.add(
                BookmarkController.Section(
                    topic.title,
                    "",
                    topic.depth,
                    { withPosition({ open(topic.target, "") }) },
                )
            )
        return result
    }

    override fun bookmarksChanged() {
        updateBar()
    }

    override fun openBookmark(mark: ReadingBookmark): Boolean {
        if (!active() || book.entry(mark.ref.chmPath) == null) return false
        load(mark.ref, true, true, "", scrollMode)
        return true
    }

    fun encoding() {
        val values = ChmTextCodec.OPTIONS
        val labels =
            listOf(
                s(R.string.chm_encoding_auto),
                "Windows-1251",
                "UTF-8",
                "Windows-1252",
                "KOI8-R",
                "IBM866",
            )
        showDialog(
            BookDialog.Choices(
                s(R.string.chm_encoding),
                labels,
                values.indexOf(book.forcedEncoding).coerceAtLeast(0),
            ) { which ->
                app.savePosition()
                app.prefs
                    .edit()
                    .putString(
                        (if (book.format == "chm") "chm_encoding_" else "book_encoding_") +
                            book.fingerprint,
                        values[which],
                    )
                    .apply()
                app.open(document.copy(), false, false, true)
            }
        )
    }

    fun textSize() {
        val values =
            listOf(75, 90, 100, 110, 125, 150, 175, 200, 250, 300, 400).filter {
                it in ZoomSettings.min(app.prefs)..ZoomSettings.max(app.prefs)
            }
        showDialog(
            BookDialog.Choices(
                s(R.string.chm_text_size),
                values.map { "$it%" },
                values.indexOf(view.settings.textZoom),
            ) {
                textZoom.animateTo(values[it])
            }
        )
    }

    fun readingSettings() {
        val labels = listOf(R.string.chm_text_size, R.string.book_font, R.string.book_line_height,
            R.string.book_margins, R.string.book_alignment, R.string.book_indent,
            R.string.book_read_mode, R.string.reading_theme).map(::s)
        showDialog(BookDialog.Choices(s(R.string.book_reading_settings), labels, null) { option ->
            when (option) {
                0 -> textSize()
                in 1..5 -> ViewerSettingsUi.typographyOption(app, option - 1)
                6 -> readingMode()
                7 -> ReadingThemeUi.choose(app)
            }
        })
    }

    fun readingMode() {
        choose(R.string.book_read_mode,
            arrayOf(s(R.string.book_continuous), s(R.string.book_paged), s(R.string.book_scroll)),
            if (scrollMode) 2 else if (paged) 1 else 0,
        ) {
            app.prefs.edit().putBoolean("book_paged", it == 1)
                .putBoolean("book_scroll", it == 2).apply()
        }
    }

    fun choose(
        title: Int,
        labels: Array<String>,
        selected: Int,
        action: java.util.function.IntConsumer,
    ) {
        showDialog(
            BookDialog.Choices(s(title), labels.toList(), selected.coerceIn(0, labels.size - 1)) {
                which ->
                withPosition {
                    action.accept(which)
                    reloadReading()
                }
            }
        )
    }

    fun copyText() {
        val path = document.chmPath
        contentWorker.execute({
            try {
                val text = book.plainText(path)
                app.main.post({
                    if (active()) {
                        (app.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager)
                            .setPrimaryClip(
                                android.content.ClipData.newPlainText(book.label(path), text)
                            )
                        app.toast(R.string.copied)
                    }
                })
            } catch (failure: java.lang.Exception) {
                app.main.post({
                    if (active()) app.toast(R.string.copy_failed)
                })
            }
        })
    }

    fun searchDialog() {
        showDialog(BookDialog.Search)
    }

    fun searchQuery(value: String) = searchModel.query(value)

    fun openSearchResult(result: ChmSearchIndex.Result) {
        if (!searchVisible) return
        val query = queryText.trim().replace(Regex("\\s+"), " ")
        dismissDialog()
        open(BookContent.Target(result.path, ""), query)
    }

    fun stopIndex() = searchModel.stop()

    fun rebuildIndex() = searchModel.rebuild()

    override fun dismissTransientUI(): Boolean {
        if (inspector?.isShowing == true) {
            inspector?.dismiss()
            return true
        }
        if (dialog != null) {
            dismissDialog()
            return true
        }
        if (menuExpanded) {
            menuExpanded = false
            return true
        }
        return false
    }

    override fun close() {
        pageScroll.close()
        WrapTransition.cancel(view)
        positionScope.cancel()
        if (closed) return
        closed = true
        textZoom.close()
        app.main.removeCallbacks(captureRun)
        localDialog = null
        inspector?.dismiss()
        inspector = null
        menuExpanded = false
        view.stopLoading()
        view.destroy()
        val signal = releaseSignal
        contentWorker.execute { signal.complete(Unit) }
        contentWorker.shutdown()
    }
}
