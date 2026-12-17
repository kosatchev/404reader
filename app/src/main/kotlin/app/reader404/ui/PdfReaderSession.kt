package app.reader404.ui

import app.reader404.reader.ReadingHint

import app.reader404.formats.SpreadPdfEngine
import app.reader404.formats.RotatedPdfEngine
import app.reader404.reader.ContentRotation

import app.reader404.reader.SpreadSettings

import app.reader404.reader.PageSequence

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.DjvuEngine
import app.reader404.formats.OcrPdfEngine
import app.reader404.formats.OcrProfile
import app.reader404.formats.PdfEngine
import app.reader404.formats.PdfMargins
import app.reader404.formats.PdfReadMode
import app.reader404.library.LibraryBookmark
import app.reader404.library.LibraryRepository
import app.reader404.library.ReadingBookmark
import app.reader404.reader.AppPalette
import app.reader404.reader.PageColors
import app.reader404.reader.PageThemeScope
import app.reader404.reader.ReadingTheme
import app.reader404.reader.DocumentKind
import app.reader404.reader.DocumentLocations
import app.reader404.reader.DocumentOcr
import app.reader404.reader.DocumentRoute
import app.reader404.reader.TextSearch
import app.reader404.storage.DocRef

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.coroutines.*

internal class PdfReaderSession(
    host: PdfReaderSession.Host,
    engine: PdfEngine,
) : ReaderSession, PdfCanvas.Host {
    @JvmRecord
    data class Host(
        val activity: Activity,
        val palette: AppPalette,
        val library: LibraryRepository,
        val ref: DocRef,
        val changed: Runnable,
        val openLink: java.util.function.Consumer<String>,
        val ocr: DocumentOcr?,
        val route: DocumentRoute,
        val location: DocumentLocations.Lease,
    )

    @JvmField val host: PdfReaderSession.Host
    @JvmField val engine: PdfEngine
    @JvmField val canvas: PdfCanvas
    @Volatile @JvmField var sequence: PageSequence
    @Volatile @JvmField var pageEngine: PdfEngine
    var footer by mutableStateOf(ReaderFooterState())
        private set

    var ocr by mutableStateOf(OcrUiState())
        private set

    private var menuExpanded by mutableStateOf(false)
    private var modal by mutableStateOf<ReaderModal?>(null)
    @JvmField
    val worker: java.util.concurrent.ExecutorService =
        java.util.concurrent.Executors.newSingleThreadExecutor()
    @JvmField val main: android.os.Handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val linkRequests = java.util.concurrent.ConcurrentHashMap<Int, Any>()
    @JvmField
    val links: MutableMap<Int, List<PdfEngine.Link>> =
        object : LinkedHashMap<Int, List<PdfEngine.Link>>(32, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<PdfEngine.Link>>): Boolean {
                if (size <= 32) return false
                linkRequests.remove(eldest.key)
                return true
            }
        }
    @JvmField val failedTiles: MutableSet<PdfCanvas.Tile> = java.util.HashSet<PdfCanvas.Tile>()
    private val navigation
        get() = host.route.entries

    @JvmField
    val selectionEpoch: java.util.concurrent.atomic.AtomicInteger =
        java.util.concurrent.atomic.AtomicInteger()
    private val releaseSignal = kotlinx.coroutines.CompletableDeferred<Unit>()
    override val released: kotlinx.coroutines.Deferred<Unit>
        get() = releaseSignal

    @Volatile @JvmField var closed: Boolean = false
    @Volatile private var foreground = (host.activity as? MainActivity)?.let { it.resumed && it.screen == "home" } ?: true
    private data class ReaderWork(val current: () -> Boolean, val run: Runnable)
    // Accessed only by worker. Native calls already in progress finish before the next gate.
    private val deferredWork = ArrayList<ReaderWork>()
    var navIndex: Int
        get() = host.route.index
        private set(value) {
            host.route.index = value
        }

    @JvmField var renderErrorShown: Boolean = false
    @JvmField var cropErrorShown: Boolean = false
    @JvmField var selectionMode: android.view.ActionMode? = null
    private var fullscreen = false
    @JvmField var search: PdfReaderSession.PdfSearch? = null
    private val spreadConfig = SpreadSettings.configuration(host.activity.getSharedPreferences("preferences", 0), SpreadSettings.DOCUMENTS, host.ref.id())
    private val analyzer = app.reader404.reader.SpreadAnalyzer(host.activity)
    private val analyzed = java.util.BitSet()
    private val pendingAnalysis = LinkedHashMap<Int, Float?>()
    private val publishAnalysis = Runnable { publishSpreads() }
    private val ocrScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        this.host = host
        this.engine = engine
        val identity = host.ref.id()
        val mode = spreadConfig.mode
        val whole = SpreadSettings.exceptions(preferences(), identity)
        val forced = SpreadSettings.forced(preferences(), identity)
        sequence = PageSequence.create(engine.sizes().size, mode) {
            it.toString() in whole || spreadConfig.method == SpreadSettings.Method.AUTO && it.toString() !in forced
        }
        pageEngine = RotatedPdfEngine(if (mode == PageSequence.Mode.OFF) engine
            else SpreadPdfEngine(engine, sequence), null)
        canvas =
            PdfCanvas(
                host.activity,
                pageEngine.sizes(),
                host.ref,
                host.palette,
                this,
                app.reader404.reader.PageLayouts.initialColumns(preferences()),
                preferences().getBoolean("pdf_crop_margins", false),
                PdfReadMode.from(preferences().getString("pdf_read_mode", "continuous")),
                sequence,
                pageEngine as RotatedPdfEngine,
            )
        canvas.rasterUnits = DocumentKind.djvu(host.ref.name, host.ref.mime)
        canvas.active(foreground)
        if (engine is DjvuEngine)
            canvas.sourceDpi =
                java.util.function.IntToDoubleFunction { page: Int -> engine.dpi(sequence.part(page).source).toDouble() }
        refreshPageTheme()

        host.route.update(host.ref)
        pageChanged(canvas.focusedPage)
        if (engine is OcrPdfEngine && engine.profile() != OcrProfile.selected(preferences()))
            ocrProfileChanged(OcrProfile.selected(preferences()))
        observeOcr()
    }

    private fun analyzeSpread(view: PdfEngine, page: Int) {
        if (spreadConfig.method != SpreadSettings.Method.AUTO) return
        val projection = ((view as? RotatedPdfEngine)?.source as? SpreadPdfEngine)?.sequence ?: return
        val source = projection.part(page).source
        if (analyzed[source] || SpreadSettings.rule(preferences(), host.ref.id(), source.toString()) != SpreadSettings.Rule.DEFAULT) return
        val dimensions = rasterSize(engine.sizes()[source], 640, 260000)
        val image = engine.render(source, dimensions[0], dimensions[1], 0, 0, dimensions[0], dimensions[1])
        try {
            val result = analyzer.analyze(image)
            analyzed.set(source)
            main.post {
                if (!closed) { pendingAnalysis[source] = result.cut; publishSpreads() }
            }
        } finally { image.recycle() }
    }

    private fun publishSpreads() {
        if (closed || pendingAnalysis.isEmpty()) return
        main.removeCallbacks(publishAnalysis)
        if (!foreground) return
        if (search?.active == true) return
        if (!canvas.projectionIdle()) {
            // A single pending callback only while there is an unfinished projection update.
            main.postDelayed(publishAnalysis, 100)
            return
        }
        var next = sequence
        pendingAnalysis.forEach { (page, cut) -> next = next.withCut(page, cut) }
        pendingAnalysis.clear()
        if (next === sequence) return
        sequence = next
        pageEngine = RotatedPdfEngine(SpreadPdfEngine(engine, next), rotationViewport())
        links.clear(); linkRequests.clear(); failedTiles.clear(); textPage = -1
        canvas.reproject(next, pageEngine.sizes(), pageEngine as RotatedPdfEngine)
        pageChanged(canvas.currentPage())
    }

    @androidx.compose.runtime.Composable
    override fun Content() {
        Column(Modifier.fillMaxSize()) {
            OcrProgressBar(ocr, ::cancelOcr, { host.ocr?.dismiss() })
            Box(Modifier.weight(1f)) { ReaderCanvas(canvas) }
            if ((host.activity as? MainActivity)?.workspace?.value?.sourceVisible != true) ReaderDocumentFooter(host.activity as? MainActivity,
                footer.copy(sourceLabel = R.string.pdf_page_text, sourceIcon = "text"),
                ReaderFooterActions(
                    { turn(-1) },
                    { turn(1) },
                    { navigationDialog(false) },
                    { (host.activity as? MainActivity)?.toggleSource() },
                    { menuExpanded = true },
                ),
                entries = ::tools, expanded = menuExpanded, dismiss = { menuExpanded = false })
        }
        ReaderModalContent(modal, { modal = null })
    }

    override fun fullscreen(on: Boolean) {
        if (on && !fullscreen) {
            canvas.clearSelection()
        }
        fullscreen = on
        footer = footer.copy(visible = !on)
        if (on) menuExpanded = false
    }

    override fun positionLabel(): String {
        return footer.title
    }

    private var hintedSourcePage = -1
    private var hintedChapter = ""
    override fun hintData(): ReadingHint {
        val page = canvas.currentPage()
        val count = pageEngine.sizes().size
        if (count > 0) {
            val sourcePage = sequence.part(page).source
            if (hintedSourcePage != sourcePage) {
                hintedSourcePage = sourcePage
                hintedChapter = ""
                var chapterPage = -1
                for (entry in engine.outline()) if (entry.page in 0..sourcePage && entry.page >= chapterPage) {
                    chapterPage = entry.page
                    hintedChapter = entry.title
                }
            }
        }
        return ReadingHint(file = host.ref.name, chapter = if (count > 0) hintedChapter else "",
            page = if (count > 0) pageLabel(page, true)
                ?: host.activity.getString(R.string.pdf_page_of, page + 1, count) else "",
            progress = documentProgress()?.let { DocumentProgress.percent(it.fraction).label }.orEmpty())
    }

    override fun documentProgress(): DocumentProgress? =
        if (spreadConfig.method == SpreadSettings.Method.AUTO) SpreadUi.progress(host.activity, sequence, canvas.currentPage())
        else DocumentProgress.pages(canvas.currentPage(), pageEngine.sizes().size)

    fun preferences(): android.content.SharedPreferences {
        return host.activity.getSharedPreferences(
            "preferences",
            android.content.Context.MODE_PRIVATE,
        )
    }

    private fun rotationViewport(width: Int = canvas.getWidth(), height: Int = canvas.getHeight()): Boolean? =
        if (preferences().getBoolean(ContentRotation.DOCUMENTS, false) && width > 0 && height > 0 && width != height)
            width > height else null

    override fun viewport(width: Int, height: Int): RotatedPdfEngine? {
        val current = pageEngine as RotatedPdfEngine
        val next = rotationViewport(width, height)
        if (current.matches(next)) return null
        val view = RotatedPdfEngine(current.source, next)
        pageEngine = view
        links.clear(); linkRequests.clear(); failedTiles.clear(); textPage = -1
        return view
    }

    fun rotationChanged() { canvas.rotationChanged() }

    fun dp(n: Float): Int {
        return java.lang.Math.round(n * host.activity.getResources().getDisplayMetrics().density)
    }

    fun s(id: Int): String {
        if (DocumentKind.djvu(host.ref.name, host.ref.mime)) {
            if (id == R.string.pdf_no_text) return host.activity.getString(R.string.djvu_no_text)
            return host.activity.getString(id).replace("PDF", "DjVu")
        }
        return host.activity.getString(id)
    }

    fun task(work: java.lang.Runnable) {
        task({ true }, work)
    }

    private fun task(current: () -> Boolean, work: Runnable) {
        if (!closed)
            try {
                worker.execute { runWork(ReaderWork(current, work)) }
            } catch (ignored: java.util.concurrent.RejectedExecutionException) {}
    }

    private fun runWork(work: ReaderWork) {
        if (closed || !work.current()) return
        if (foreground) work.run.run()
        else {
            // Superseded queries/selections must not accumulate while hidden.
            deferredWork.removeAll { !it.current() }
            deferredWork.add(work)
        }
    }

    fun active(value: Boolean) {
        val next = value && !closed
        if (foreground == next) return
        foreground = next
        canvas.active(next)
        main.removeCallbacks(publishAnalysis)
        if (!next) {
            canvas.clearSelection()
            return
        }
        try {
            worker.execute {
                val waiting = deferredWork.toList()
                deferredWork.clear()
                waiting.forEach(::runWork)
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {}
        main.post(publishAnalysis)
    }

    fun error(message: Int) {
        if (!closed)
            android.widget.Toast.makeText(
                    host.activity,
                    s(message),
                    android.widget.Toast.LENGTH_LONG,
                )
                .show()
    }

    override fun scaleChanged() {
        if (!closed) {
            canvas.save(host.ref)
            host.changed.run()
        }
    }

    override fun selectionCleared() {
        selectionEpoch.incrementAndGet()
        if (selectionMode != null) {
            val mode: android.view.ActionMode = requireNotNull(selectionMode)
            selectionMode = null
            mode.finish()
        }
    }

    override fun openPage(page: Int) {
        go(page)
    }

    override fun preview(page: Int) {
        val view = pageEngine
        val pixels = canvas.previewPixels(page)
        task({
            if (closed || view !== pageEngine || !canvas.pageWanted(page)) {
                main.post({ if (view === pageEngine) canvas.previewReady(page, null, false) })
                return@task
            }
            try {
                analyzeSpread(view, page)
                // Analysis can itself render. Check again, preserving visible preview priority.
                if (foreground) renderPreview(view, page, pixels)
                else task { renderPreview(view, page, pixels) }
            } catch (e: java.lang.RuntimeException) {
                main.post({ if (view === pageEngine) canvas.previewReady(page, null, true) })
            } catch (e: java.lang.OutOfMemoryError) {
                main.post({ if (view === pageEngine) canvas.previewReady(page, null, true) })
            }
        })
    }

    private fun renderPreview(view: PdfEngine, page: Int, pixels: Int) {
        if (closed || view !== pageEngine || !canvas.pageWanted(page)) {
            main.post { if (view === pageEngine) canvas.previewReady(page, null, false) }
            return
        }
        try {
            val size: IntArray =
                PdfReaderSession.Companion.rasterSize(view.sizes().get(page), 256, pixels)
            val image: android.graphics.Bitmap =
                view.render(page, size[0], size[1], 0, 0, size[0], size[1])
            val monochrome = PageColors.monochrome(image)
            main.post({ if (view === pageEngine) canvas.previewReady(page, image, false, monochrome) else image.recycle() })
        } catch (e: java.lang.RuntimeException) {
            main.post({ if (view === pageEngine) canvas.previewReady(page, null, true) })
        } catch (e: java.lang.OutOfMemoryError) {
            main.post({ if (view === pageEngine) canvas.previewReady(page, null, true) })
        }
    }

    override fun crop(page: Int) {
        val view = pageEngine
        task({
            if (closed || view !== pageEngine || !canvas.pageWanted(page)) {
                main.post({ if (view === pageEngine) canvas.cropReady(page, null) })
                return@task
            }
            var image: android.graphics.Bitmap? = null
            try {
                val size: IntArray =
                    PdfReaderSession.Companion.rasterSize(view.sizes().get(page), 1100, 700000)
                image = view.render(page, size[0], size[1], 0, 0, size[0], size[1])
                val bounds: PdfMargins.Bounds = PdfMargins.detect(image)
                main.post({ if (view === pageEngine) canvas.cropReady(page, bounds) })
            } catch (e: java.lang.RuntimeException) {
                main.post({
                    if (view !== pageEngine) return@post
                    canvas.cropReady(page, PdfMargins.Bounds.FULL)
                    if (!closed && !cropErrorShown) {
                        cropErrorShown = true
                        error(R.string.pdf_crop_error)
                    }
                })
            } catch (e: java.lang.OutOfMemoryError) {
                main.post({
                    if (view !== pageEngine) return@post
                    canvas.cropReady(page, PdfMargins.Bounds.FULL)
                    if (!closed && !cropErrorShown) {
                        cropErrorShown = true
                        error(R.string.pdf_crop_error)
                    }
                })
            } finally {
                if (image != null) image.recycle()
            }
        })
    }

    override fun tile(tile: PdfCanvas.Tile) {
        val view = pageEngine
        if (failedTiles.contains(tile)) {
            canvas.pending.remove(tile)
            return
        }
        task({
            if (closed || view !== pageEngine || !canvas.wanted(tile)) {
                main.post({ if (view === pageEngine) canvas.tileReady(tile, null) })
                return@task
            }
            try {
                val bitmap: android.graphics.Bitmap =
                    view.render(
                        tile.page,
                        tile.width,
                        tile.height,
                        tile.x,
                        tile.y,
                        tile.w,
                        tile.h,
                    )
                main.post({
                    if (view !== pageEngine) { bitmap.recycle(); return@post }
                    canvas.tileReady(tile, bitmap)
                    if (!closed && canvas.wanted(tile) && !links.containsKey(tile.page)) loadLinks(tile.page)
                })
            } catch (e: java.lang.RuntimeException) {
                main.post({
                    if (view !== pageEngine) return@post
                    canvas.pending.remove(tile)
                    failedTiles.add(tile)
                    if (!renderErrorShown) {
                        renderErrorShown = true
                        error(R.string.pdf_render_error)
                    }
                })
            } catch (e: java.lang.OutOfMemoryError) {
                main.post({
                    if (view !== pageEngine) return@post
                    canvas.pending.remove(tile)
                    failedTiles.add(tile)
                    if (!renderErrorShown) {
                        renderErrorShown = true
                        error(R.string.pdf_render_error)
                    }
                })
            }
        })
    }

    fun loadLinks(page: Int) {
        if (closed || links.containsKey(page)) return
        val view = pageEngine
        val token = Any()
        linkRequests[page] = token
        links.put(page, mutableListOf<PdfEngine.Link>())
        task({ !closed && view === pageEngine && linkRequests[page] === token }, {
            try {
                val result: List<PdfEngine.Link> = view.links(page)
                main.post({
                    if (linkRequests.remove(page, token) && !closed && view === pageEngine && links.containsKey(page))
                        links.put(page, result)
                })
            } catch (ignored: java.lang.RuntimeException) { linkRequests.remove(page, token) }
        })
    }

    @Volatile private var textPage = -1
    override fun interaction() { search?.navigationChanged() }

    override fun pageChanged(page: Int) {
        var page: Int = page
        if (closed) return
        page = max(0, min(pageEngine.sizes().size - 1, page))
        search?.pageChanged(page)
        val label: String =
            pageLabel(page, true) ?: host.activity.getString(R.string.pdf_page_of, page + 1, pageEngine.sizes().size)
        val app = host.activity as? MainActivity
        if (app != null) {
            val position = host.ref.copy()
            canvas.save(position)
            app.bookmarks.sourceLocationChanged(position)
        }
        val marks = app?.bookmarks?.mode() == true
        footer =
            footer.copy(
                title = app?.bookmarks?.label(label) ?: label,
                bookmarks = marks,
                previous = if (marks) app!!.bookmarks.canStep(-1) else page > 0,
                next = if (marks) app!!.bookmarks.canStep(1) else page < pageEngine.sizes().size - 1,
                previousLabel =
                    if (marks) R.string.bookmark_previous else R.string.pdf_previous_page,
                nextLabel = if (marks) R.string.bookmark_next else R.string.pdf_next_page,
            )
        if (app != null) app.display.hint()
        host.changed.run()
        if (app?.sourceOpen == true && textPage != page) {
            textPage = page
            canvas.save(host.ref)
            host.ref.codeY = 0f
            app.loadSource(false, false, false)
        }
    }

    override fun tap(page: Int, x: Float, y: Float) {
        if (closed) return
        for (link in links.getOrDefault(page, mutableListOf<PdfEngine.Link>())) if (
            link.bounds.contains(x, y)
        ) {
            if (link.page != null) go(link.page)
            else if (link.uri != null) host.openLink.accept(link.uri)
            return
        }
    }

    @JvmOverloads
    fun go(page: Int, record: Boolean = true) {
        if (closed || page < 0 || page >= pageEngine.sizes().size) return
        savePosition(navigation.get(navIndex))
        canvas.clearSelection()
        if (selectionMode != null) selectionMode!!.finish()
        canvas.go(page, 0f)
        val ref: DocRef = host.ref.copy()
        savePosition(ref)
        host.route.accept(ref, record)
        host.changed.run()
    }

    override fun canNavigate(direction: Int): Boolean {
        return navIndex + direction >= 0 && navIndex + direction < navigation.size
    }

    override fun navigate(direction: Int) {
        if (!canNavigate(direction)) return
        savePosition(navigation.get(navIndex))
        navIndex += direction
        canvas.position(navigation.get(navIndex))
        host.changed.run()
    }

    override fun savePosition(ref: DocRef) {
        canvas.save(ref)
    }

    override fun dismissTransientUI(): Boolean {
        if (selectionMode != null) {
            selectionMode!!.finish()
            return true
        }
        return false
    }

    override fun sourceAvailable(): Boolean = true

    override fun find(result: TextSearch.Result): TextSearch = find(result, true)

    fun find(result: TextSearch.Result, wholeDocument: Boolean): TextSearch {
        if (search != null) search!!.close()
        return PdfSearch(result, wholeDocument).also { search = it }
    }

    override fun pageLabel(page: Int, total: Boolean): String? =
        if (spreadConfig.method == SpreadSettings.Method.AUTO) SpreadUi.pageLabel(host.activity, sequence, page, total) else null

    fun pageDialog() {
        val automatic = spreadConfig.method == SpreadSettings.Method.AUTO
        modal =
            ReaderModal.Number(
                s(R.string.pdf_go_page),
                (if (automatic) sequence.part(canvas.currentPage()).source else canvas.currentPage()) + 1,
                if (automatic) sequence.sources else pageEngine.sizes().size,
                { go(if (automatic) sequence.index(it) else it) },
            )
    }

    fun tools(): List<ReaderToolEntry> {
        val view = PdfReadMode.entries.map { mode ->
            ReaderToolEntry(if (mode == PdfReadMode.CONTINUOUS) 20 else 21,
                s(mode.label), checked = canvas.readMode == mode, exclusive = true, action = {
                    canvas.mode(mode)
                    preferences().edit().putString("pdf_read_mode", mode.id).apply()
                    host.changed.run()
                })
        }.toMutableList()
        view.add(ReaderToolEntry(13, s(R.string.pdf_crop_margins), checked = canvas.cropEnabled, dividerBefore = true, action = {
            canvas.crop(!canvas.cropEnabled)
            preferences().edit().putBoolean("pdf_crop_margins", canvas.cropEnabled).apply()
            host.changed.run()
        }))
        view.add(ReaderToolEntry(6000, s(R.string.zoom_menu), action = {
            PageZoomCommands.choose(host.activity, canvas.rasterUnits, canvas.readMode == PdfReadMode.CONTINUOUS,
                canvas::zoomTo, canvas::thumbnails)
        }))
        (host.activity as? MainActivity)?.let { app ->
            view.add(ViewerSettingsUi.rotationEntry(app, ContentRotation.DOCUMENTS))
            view.add(ReaderToolEntry(R.string.spread_pages, s(R.string.spread_pages),
                action = { SpreadUi.document(app, false, host.ref.id()) }))
            if (sequence.mode != PageSequence.Mode.OFF) {
                val source = sequence.part(canvas.currentPage()).source.toString()
                view.add(ReaderToolEntry(R.string.spread_page_rule, s(R.string.spread_page_rule),
                    action = { SpreadUi.exception(app, host.ref.id(), source) }))
            }
            view.add(ReaderToolEntry(R.string.reading_theme, s(R.string.reading_theme),
                action = { ReadingThemeUi.choose(app) }))
        }
        val instruments = mutableListOf(
            ReaderToolEntry(R.string.pdf_go_page, s(R.string.pdf_go_page), action = ::pageDialog),
            ReaderToolEntry(6, s(R.string.pdf_page_text), action = { textDialog(canvas.currentPage()) }),
        )
        if (engine is OcrPdfEngine) {
            instruments.add(ReaderToolEntry(8, s(R.string.ocr_page), enabled = !engine.busy(),
                action = { startOcr(false) }))
            instruments.add(ReaderToolEntry(9, s(R.string.ocr_document), enabled = !engine.busy(),
                action = { startOcr(true) }))
            if (engine.busy()) instruments.add(ReaderToolEntry(10, s(R.string.ocr_cancel), action = ::cancelOcr))
        }
        val bookmark = ReaderToolEntry(4, s(R.string.add_reading_bookmark), action = {
            val ref = host.ref.copy()
            savePosition(ref)
            val label = host.activity.getString(R.string.reading_screen, ref.pdfPage + 1)
            val mark = ReadingBookmark("", ref, label, label, "page", false, 0, ref.pdfPage, 0)
            ocrScope.launch {
                host.library.addBookmark(LibraryBookmark.capture(mark), host.location)
                bookmarksChanged()
                host.changed.run()
            }
        })
        val app = host.activity as? MainActivity
        return if (app == null) listOf(bookmark,
            ReaderToolEntry(R.string.document_view, s(R.string.document_view), children = view),
            ReaderToolEntry(R.string.document_instruments, s(R.string.document_instruments), children = instruments))
        else DocumentTools.menu(app,
            bookmark, view, instruments)
    }

    fun startOcr(wholeDocument: Boolean) {
        if (engine !is OcrPdfEngine || closed || engine.busy()) return
        if (!wholeDocument) {
            val source = sequence.part(canvas.currentPage()).source
            beginOcr(source, source, false)
        }
        else
            modal =
                ReaderModal.Ocr(
                    host.activity.getString(R.string.ocr_document_desc, s(engine.profile().label))
                ) { skip ->
                    beginOcr(0, engine.sizes().size - 1, skip)
                }
    }

    fun beginOcr(first: Int, last: Int, skip: Boolean) {
        if (closed) return
        refreshOcr()
        host.ocr?.begin(first, last, skip)
    }

    fun cancelOcr() {
        if (!closed) host.ocr?.cancel()
    }

    fun ocrProfileChanged(profile: OcrProfile) {
        if (closed) return
        host.ocr?.profile(profile)
        refreshOcr()
    }

    private fun observeOcr() {
        val owner = host.ocr ?: return
        ocrScope.launch {
            var run = 0
            var through = -1
            var finished = 0
            owner.changes.collect { work ->
                if (work.run != run) {
                    run = work.run
                    through = work.first - 1
                }
                val selection = canvas.selection
                if (selection != null && selection.page in (through + 1)..work.completedThrough) {
                    selectionEpoch.incrementAndGet()
                    selectionMode?.finish()
                    canvas.clearSelection()
                }
                through = work.completedThrough
                val outcome = work.outcome
                val text =
                    when {
                        outcome != null -> {
                            var summary =
                                s(work.profile.label) +
                                    "\n" +
                                    host.activity.getString(
                                        R.string.ocr_summary,
                                        outcome.recognized,
                                        outcome.skipped,
                                        outcome.failed,
                                    )
                            if (outcome.cancelled) summary += "\n" + s(R.string.ocr_cancelled)
                            else if (outcome.failed > 0)
                                summary +=
                                    "\n" +
                                        s(
                                            when (outcome.error) {
                                                "memory" -> R.string.ocr_memory
                                                "models" -> R.string.ocr_models_error
                                                "engine" -> R.string.ocr_engine_error
                                                "limit" -> R.string.ocr_limit
                                                else -> R.string.ocr_error
                                            }
                                        )
                            summary
                        }
                        work.cancelling -> s(R.string.ocr_cancelling)
                        work.active ->
                            host.activity.getString(
                                R.string.ocr_progress,
                                s(work.profile.label),
                                work.page + 1,
                                engine.sizes().size,
                                work.percent,
                            )
                        else -> ""
                    }
                ocr =
                    OcrUiState(
                        work.visible,
                        text,
                        if (work.active) work.progress else null,
                        work.active,
                        work.cancelling,
                    )
                if (outcome != null && work.run != finished) {
                    finished = work.run
                    refreshOcr()
                }
            }
        }
    }

    fun refreshOcr() {
        selectionEpoch.incrementAndGet()
        if (selectionMode != null) selectionMode!!.finish()
        canvas.clearSelection()
        canvas.highlight(-1, mutableListOf<android.graphics.RectF>())
        if (search != null && search!!.active) search!!.query(search!!.queryText)
        (host.activity as? MainActivity)?.let { if (it.sourceOpen) it.loadSource(false, false, false) }
    }

    fun themePages(scope: PageThemeScope) {
        preferences().edit().putInt(PageThemeScope.DOCUMENTS, scope.ordinal).apply()
        refreshPageTheme()
    }

    fun refreshPageTheme() {
        val scope = PageThemeScope.selected(preferences(), PageThemeScope.DOCUMENTS)
        canvas.colors(if (scope != PageThemeScope.OFF)
            PageColors(ReadingTheme.selected(preferences()).palette(host.palette), scope) else null)
    }

    fun navigationDialog(selected: Boolean) {
        if (host.activity is MainActivity)
            (host.activity as MainActivity)
                .bookmarks
                .show(selected || (host.activity as MainActivity).bookmarks.mode())
    }

    fun outlineDialog() {
        if (host.activity is MainActivity) (host.activity as MainActivity).bookmarks.show(false)
    }

    fun bookmarkDialog() {
        if (host.activity is MainActivity) (host.activity as MainActivity).bookmarks.show(true)
    }

    override fun sections(): MutableList<BookmarkController.Section> {
        val outline: List<PdfEngine.Outline> = pageEngine.outline()
        if (!outline.isEmpty()) {
            val items: MutableList<BookmarkController.Section> =
                java.util.ArrayList<BookmarkController.Section>()
            for (entry in outline) items.add(
                BookmarkController.Section(
                    entry.title,
                    pageLabel(entry.page, false) ?: host.activity.getString(R.string.reading_screen, entry.page + 1),
                    entry.depth,
                    { go(entry.page) },
                )
            )
            return items
        }
        return object : java.util.AbstractList<BookmarkController.Section>() {
            override val size: Int
                get() {
                    return pageEngine.sizes().size
                }

            override fun get(page: Int): BookmarkController.Section {
                return BookmarkController.Section(
                    pageLabel(page, false) ?: host.activity.getString(R.string.reading_screen, page + 1),
                    "",
                    0,
                    { go(page) },
                )
            }
        }
    }

    override fun sectionTitle(): Int {
        return if (pageEngine.outline().isEmpty()) R.string.bookmark_pages else R.string.chm_chapters
    }

    override fun bookmarksChanged() {
        pageChanged(canvas.currentPage())
    }

    fun turn(direction: Int) {
        if ((host.activity as? MainActivity)?.bookmarks?.step(direction) != true) go(canvas.currentPage() + direction, false)
    }

    override fun swipeTarget(page: Int, direction: Int): Int? {
        return page + direction
    }

    override fun swipeCommand(page: Int): Runnable {
        return Runnable { go(page, false) }
    }

    override fun openBookmark(mark: ReadingBookmark): Boolean {
        savePosition(navigation.get(navIndex))
        canvas.clearSelection()
        canvas.position(mark.ref)
        canvas.save(host.ref)
        host.route.accept(host.ref, true)
        host.changed.run()
        return true
    }

    override fun select(page: Int, x: Float, y: Float, anchor: Int?) {
        if (fullscreen) return
        val view = pageEngine
        val token: Int = selectionEpoch.incrementAndGet()
        if (anchor != null && canvas.selection != null && canvas.selection?.page != page) return
        task({ token == selectionEpoch.get() && view === pageEngine }, {
            try {
                val selected: PdfEngine.Selection? = view.select(page, x, y, anchor)
                main.post({
                    if (
                        closed ||
                            token != selectionEpoch.get() ||
                            selected == null ||
                            selected.text.isEmpty()
                    )
                        return@post
                    canvas.selection = selected
                    canvas.invalidate()
                    if (selectionMode == null) startSelectionMode()
                })
            } catch (e: java.lang.RuntimeException) {
                main.post({ error(R.string.pdf_text_limit) })
            }
        })
    }

    fun startSelectionMode() {
        selectionMode =
            host.activity.startActionMode(
                object : android.view.ActionMode.Callback {
                    override fun onCreateActionMode(
                        mode: android.view.ActionMode,
                        menu: android.view.Menu,
                    ): Boolean {
                        menu
                            .add(0, 1, 0, s(R.string.pdf_copy_text))
                            .setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM)
                        menu.add(0, 2, 1, s(R.string.pdf_page_text))
                        return true
                    }

                    override fun onPrepareActionMode(
                        mode: android.view.ActionMode,
                        menu: android.view.Menu,
                    ): Boolean {
                        return false
                    }

                    override fun onActionItemClicked(
                        mode: android.view.ActionMode,
                        item: android.view.MenuItem,
                    ): Boolean {
                        val selected = canvas.selection ?: return false
                        if (item.getItemId() == 1) copy(selected.text)
                        else textDialog(selected.page)
                        mode.finish()
                        return true
                    }

                    override fun onDestroyActionMode(mode: android.view.ActionMode) {
                        selectionMode = null
                        selectionEpoch.incrementAndGet()
                        canvas.clearSelection()
                    }
                }
            )
    }

    fun copy(text: String) {
        if (text.toByteArray(java.nio.charset.StandardCharsets.UTF_8).size > 512 * 1024) {
            error(R.string.pdf_copy_limit)
            return
        }
        try {
            (host.activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager)
                .setPrimaryClip(android.content.ClipData.newPlainText(host.ref.label(), text))
            error(R.string.pdf_text_copied)
        } catch (e: java.lang.RuntimeException) {
            error(R.string.pdf_copy_limit)
        }
    }

    fun pageText(result: (app.reader404.reader.SourcePayload?, Int) -> Unit) {
        val page = canvas.currentPage()
        val view = pageEngine
        textPage = page
        val palette = host.palette
        task({ textPage == page && view === pageEngine }) {
            if (closed || textPage != page || view !== pageEngine) return@task
            try {
                val text = view.text(page, java.util.function.BooleanSupplier { closed || textPage != page || view !== pageEngine }).ifEmpty { s(R.string.pdf_no_text) }
                if (text.toByteArray(Charsets.UTF_8).size > app.reader404.formats.TextCodec.SOURCE_LIMIT)
                    throw IllegalArgumentException("text limit")
                val html = app.reader404.formats.CodeRenderer.pageText(text, palette)
                val payload = app.reader404.reader.SourcePayload(text, html, html.toByteArray(Charsets.UTF_8), false)
                main.post { if (!closed && textPage == page && view === pageEngine) result(payload, 0) }
            } catch (_: Exception) {
                main.post { if (!closed && textPage == page && view === pageEngine) result(null, R.string.pdf_text_limit) }
            }
        }
    }

    fun textDialog(page: Int) {
        val app = host.activity as? MainActivity ?: return
        if (app.display.active()) return
        if (page != canvas.currentPage()) go(page)
        if (!app.sourceOpen) app.toggleSource()
    }

    inner class PdfSearch(result: TextSearch.Result, private val wholeDocument: Boolean = true) : TextSearch {
        val result: TextSearch.Result
        val epoch: java.util.concurrent.atomic.AtomicInteger =
            java.util.concurrent.atomic.AtomicInteger()
        @Volatile var active: Boolean = true
        var matches: MutableList<PdfEngine.Match> = mutableListOf<PdfEngine.Match>()
        var index: Int = -1
        var busy: Boolean = false
        var queryText: String = ""
        private var scopedPage = canvas.currentPage()
        private var observedPage = scopedPage
        private var revealGeneration = 0

        fun navigationChanged() { ++revealGeneration }

        init {
            this.result = result
        }

        override fun query(query: String) = restart(query, true)

        fun pageChanged(page: Int) {
            if (observedPage != page) navigationChanged()
            observedPage = page
            if (active && !wholeDocument && page != scopedPage) restart(queryText, false)
        }

        private fun restart(query: String, reveal: Boolean) {
            if (!active || closed) return
            scopedPage = canvas.currentPage()
            queryText = query
            val token: Int = epoch.incrementAndGet()
            matches = mutableListOf<PdfEngine.Match>()
            index = -1
            canvas.highlight(-1, mutableListOf<android.graphics.RectF>())
            busy = !query.isEmpty()
            result.update(0, 0, busy)
            if (busy) scan(query, if (wholeDocument) 0 else scopedPage, token, java.util.ArrayList<PdfEngine.Match>(), reveal, revealGeneration)
        }

        fun stale(token: Int): Boolean {
            return closed || !active || token != epoch.get()
        }

        fun scan(
            query: String,
            page: Int,
            token: Int,
            found: java.util.ArrayList<PdfEngine.Match>,
            reveal: Boolean,
            revealOwner: Int,
        ) {
            task({ !stale(token) }, {
                if (stale(token)) return@task
                try {
                    for (match in
                        pageEngine.search(
                            page,
                            query,
                            java.util.function.BooleanSupplier { stale(token) },
                        )) {
                        if (found.size >= 100000) break
                        found.add(match)
                    }
                    if (stale(token)) return@task
                    val done: Boolean = !wholeDocument || page + 1 >= pageEngine.sizes().size || found.size >= 100000
                    if (done) {
                        main.post({
                            if (stale(token)) return@post
                            busy = false
                            matches = found
                            index = if (found.isEmpty()) -1 else 0
                            result.update(index + 1, found.size, false)
                            if (found.size >= 100000) error(R.string.pdf_search_limit)
                            show(token, reveal, revealOwner)
                        })
                    } else {
                        if (page % 8 == 0)
                            main.post({
                                if (!stale(token)) result.update(0, found.size, true)
                            })
                        scan(query, page + 1, token, found, reveal, revealOwner)
                    }
                } catch (e: java.lang.RuntimeException) {
                    main.post({
                        if (!stale(token)) {
                            busy = false
                            result.update(0, 0, false)
                            error(R.string.pdf_search_error)
                        }
                    })
                }
            })
        }

        fun show(token: Int, reveal: Boolean, revealOwner: Int = revealGeneration) {
            if (index < 0 || index >= matches.size) return
            val match: PdfEngine.Match = matches.get(index)
            task({ !stale(token) }, {
                if (stale(token)) return@task
                try {
                    val bounds: List<android.graphics.RectF> = pageEngine.bounds(match)
                    main.post({
                        if (!stale(token)) canvas.highlight(match.page, bounds, reveal && revealOwner == revealGeneration)
                    })
                } catch (e: java.lang.RuntimeException) {
                    main.post({ if (!stale(token)) error(R.string.pdf_search_error) })
                }
            })
        }

        override fun next(forward: Boolean) {
            if (!active || busy || matches.isEmpty()) return
            index = (index + (if (forward) 1 else matches.size - 1)) % matches.size
            val token: Int = epoch.incrementAndGet()
            result.update(index + 1, matches.size, false)
            show(token, true)
        }

        override fun close() {
            active = false
            main.post(publishAnalysis)
            epoch.incrementAndGet()
            matches = mutableListOf<PdfEngine.Match>()
            canvas.highlight(-1, mutableListOf<android.graphics.RectF>())
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        links.clear(); linkRequests.clear()
        main.removeCallbacks(publishAnalysis)
        ocrScope.cancel()
        if (search != null) search!!.close()
        selectionEpoch.incrementAndGet()
        if (selectionMode != null) selectionMode!!.finish()
        modal = null
        menuExpanded = false
        canvas.close()
        val signal = releaseSignal
        worker.execute { deferredWork.clear(); analyzer.close(); signal.complete(Unit) }
        worker.shutdown()
    }

    companion object {
        @JvmStatic
        fun rasterSize(size: PdfEngine.PageSize, maxEdge: Int, maxPixels: Int): IntArray {
            val scale: Double =
                min(
                    maxEdge.toDouble() / max(size.width, size.height),
                    sqrt(maxPixels.toDouble() / (size.width.toDouble() * size.height)),
                )
            return intArrayOf(
                max(1, floor(size.width * scale).toInt()),
                max(1, floor(size.height * scale).toInt()),
            )
        }
    }
}
