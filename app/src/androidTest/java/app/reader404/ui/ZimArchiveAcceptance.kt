package app.reader404.ui

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.webkit.WebView
import app.reader404.AcceptanceRunner
import app.reader404.R
import app.reader404.formats.ZimDocument
import app.reader404.formats.ZimSite
import app.reader404.reader.ReadingDocument
import app.reader404.storage.DocRef
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/** Opt-in checks on a private copy. Run the restore suite in a new instrumentation process. */
internal object ZimArchiveAcceptance {
    private fun fixtureUri(r: AcceptanceRunner, archive: String): Uri {
        check(r.targetContext.packageName.endsWith(".qa"))
        require(archive.matches(Regex("qa-zim-[a-f0-9]{12,32}/[a-zA-Z0-9._-]+[.]zim")))
        val tree = DocumentsContract.buildTreeDocumentUri(r.fixtureAuthority, "root/" + archive.substringBefore('/'))
        return DocumentsContract.buildDocumentUriUsingTree(tree, "root/$archive")
    }

    /** A killed stress run can leave this fixture selected for automatic opening before cycle 1. */
    @JvmStatic
    fun prepareStress(r: AcceptanceRunner, archive: String) {
        val id = DocRef(fixtureUri(r, archive).toString()).id()
        val prefs = r.targetContext.getSharedPreferences("preferences", Context.MODE_PRIVATE)
        if (prefs.getString("last", null) == id) {
            check(prefs.edit().remove("last").commit())
            r.report.append("Skipped automatic reopening of the stress fixture\n")
        }
    }

    @JvmStatic
    fun run(r: AcceptanceRunner, archive: String, article: String, fullText: String, cycles: Int) {
        val app = r.a
        val restore = r.suite == "zim-real-restore"
        val uri = fixtureUri(r, archive)
        require((article.isNotBlank() || r.suite == "zim-scroll") && article.length <= 128 && fullText.length <= 128)
        val root = File(app.filesDir, "fixtures")
        val file = File(root, archive)
        check(file.isFile && file.canonicalFile == File(root.canonicalFile, archive))
        val id = DocRef(uri.toString()).id()
        val previous = app.prefs.getString("last", null)?.takeUnless { it == id }
        val library = app.libraryState.library
        val report = JSONObject().put("archive", file.name).put("bytes", file.length())
            .put("pid", android.os.Process.myPid()).put("restore", restore)
        fun session() = app.readerSession as ZimReaderSession
        fun page(key: String? = null) {
            // On a software emulator the first WebView can take several minutes to initialize.
            val cold = key == null && Build.HARDWARE in setOf("ranchu", "goldfish")
            val end = SystemClock.elapsedRealtime() + if (cold) 240_000L else 60_000L
            while (!r.state {
                app.ready && app.current?.id() == id && app.readerSession is ZimReaderSession &&
                    (key == null || app.current?.chmPath == key) && session().view.contentHeight > 0
            }) {
                check(SystemClock.elapsedRealtime() < end) { "Timed out opening ${key ?: file.name}" }
                Thread.sleep(25)
            }
            check(r.state {
                val view = session().view
                !view.settings.javaScriptEnabled && view.settings.blockNetworkLoads &&
                    !view.title.isNullOrBlank() && app.prompt == null
            })
            // onPageFinished schedules position restoration for the next visual state.
            val drawn = AtomicBoolean()
            r.ui {
                session().view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) = drawn.set(true)
                })
            }
            r.until { drawn.get() }
        }
        fun now() = SystemClock.elapsedRealtime()
        val saved = runBlocking { library.bookmarkWindow(id, "", 0, 2) }
        check(if (restore) saved.size == 1 else saved.isEmpty()) { "Use a fresh QA directory for each run" }
        var markId: String? = null
        var keep = false
        try {
            if (r.suite == "zim-stress") {
                require(cycles == 6 || cycles == 24)
                require(fullText.count { it == '|' } < cycles)
                stress(r, file, uri, article, fullText, cycles, ::page)
                return
            }
            report.put("pssBeforeKiB", Debug.getPss())
            val start = now()
            r.ui { app.openUri(uri, "application/x-zim") }
            page()
            report.put("openMs", now() - start)
            lateinit var zim: ZimDocument
            r.ui { zim = requireNotNull(app.libraryState.reading?.prepared?.zim) }
            check(zim.version.length == file.length())
            if (r.suite == "zim-scroll") {
                ZimSearchStress(r, fullText).compareScroll(zim)
                return
            }
            report.put("openBytes", zim.bytesRead).put("entries", zim.entryCount)
            if (restore) {
                val mark = saved.single().restore()
                markId = mark.id
                check(mark.ref.id() == id && mark.ref.y > 0 && mark.ref.chmPath != zim.catalog.home)
                @Suppress("DEPRECATION")
                fun restored() = r.state {
                    app.ready && app.current?.chmPath == mark.ref.chmPath &&
                        abs(session().view.scrollY - mark.ref.y * session().view.scale) < 8
                }
                @Suppress("DEPRECATION")
                fun verifyScroll() {
                    try {
                        r.until { restored() }
                    } catch (failure: AssertionError) {
                        throw AssertionError(r.textState {
                            val web = session().view
                            "Expected ${mark.ref.chmPath} at ${mark.ref.y}. " +
                                "Got ${app.current?.chmPath} at ${app.current?.y}, scrollY=${web.scrollY}, " +
                                "scale=${web.scale}, height=${web.height}, content=${web.contentHeight}"
                        }, failure)
                    }
                }
                r.step("Reopen the saved article and scroll position in a new process") {
                    verifyScroll()
                    report.put("article", mark.ref.chmPath).put("scrollY", mark.ref.y.toDouble())
                }
                r.step("Return to the same position from the home page using the bookmark") {
                    r.ui { session().home() }
                    page(zim.catalog.home)
                    r.ui { app.bookmarks.open(mark) }
                    verifyScroll()
                    r.ui { app.bookmarks.mode(false) }
                }
            } else {
                val home = zim.catalog.home
                r.step("Open the archive home page through SAF") {
                    check(r.state { app.current?.chmPath == home })
                    report.put("home", home)
                }
                lateinit var hit: ZimDocument.Hit
                val byText = fullText.isNotBlank()
                val mode = if (byText) "full text" else "title"
                r.step("Find an article by $mode and render its HTML") {
                    // Dropping even one letter can push the requested article out of the result window.
                    val query = if (byText) fullText else article
                    val search = now()
                    val before = zim.bytesRead
                    r.ui { session().showTitles(query, fullText = byText) }
                    r.until { r.state {
                        val result = session().titleSearch
                        result != null && result.query == query && result.message != R.string.wait
                    } }
                    report.put("searchMs", now() - search).put("mode", mode).put("searchBytes", zim.bytesRead - before)
                    val selected = now()
                    r.ui {
                        val result = requireNotNull(session().titleSearch)
                        hit = checkNotNull(result.items.firstOrNull { it.title == article }) {
                            "Expected article missing from ${result.items.size} $mode results for '$query'"
                        }
                        session().chooseTitle(hit)
                    }
                    page(hit.key)
                    report.put("articleMs", now() - selected).put("article", hit.key)
                }
                var link: Uri? = null
                lateinit var target: String
                r.step("Read a stylesheet and an image and resolve a real article link") {
                    ZimSite(zim, "", "", "", null).use { site ->
                        val url = site.url(hit.key)
                        val response = site.intercept(url, true, "GET")
                        check(response.statusCode == 200)
                        val dom = response.data.use { Jsoup.parse(it, "UTF-8", url.toString()) }
                        report.put("cssBytes", asset(site, dom, "link[rel=stylesheet]", "href", "text/css"))
                        report.put("imageBytes", asset(site, dom, "img[src]", "src", "image/"))
                        val origin = Uri.parse(r.textState { session().view.url })
                        for (a in dom.select("a[href]")) {
                            val destination = Uri.parse(a.absUrl("href"))
                            val key = site.page(destination) ?: continue
                            if (key == hit.key) continue
                            target = key
                            link = destination.buildUpon().authority(origin.authority).build()
                            break
                        }
                        check(link != null) { "Select an article containing an internal link" }
                    }
                }
                r.step("Follow the internal link and return through article history") {
                    val navigation = now()
                    r.ui { session().follow(requireNotNull(link)) }
                    page(target)
                    report.put("linkMs", now() - navigation).put("destination", target)
                    r.ui { app.moveInDocument(-1) }
                    page(hit.key)
                }
                r.step("Persist a nonzero reading position and bookmark") {
                    r.ui { session().view.scrollTo(0, 360) }
                    r.until { r.state { session().view.scrollY > 0 } }
                    val done = AtomicBoolean()
                    r.ui {
                        app.savePosition()
                        app.bookmarks.add { done.set(true) }
                    }
                    r.until { done.get() }
                    runBlocking {
                        library.barrier()
                        val mark = library.bookmarkWindow(id, "", 0, 2).single().restore()
                        markId = mark.id
                        check(mark.ref.chmPath == hit.key && mark.ref.y > 0)
                        val progress = requireNotNull(library.document(id)).restore()
                        check(progress.chmPath == mark.ref.chmPath && progress.y == mark.ref.y) {
                            "Saved ${progress.chmPath} at ${progress.y} and ${mark.ref.chmPath} at ${mark.ref.y}"
                        }
                        report.put("scrollY", mark.ref.y.toDouble())
                    }
                }
            }
            report.put("pssAfterKiB", Debug.getPss()).put("inputBytes", zim.bytesRead)
                .put("cacheBytes", zim.cachedBytes)
            r.report.append("ZIM_REAL $report\n")
            keep = !restore
        } finally {
            r.ui { app.closeReader() }
            runBlocking {
                if (!keep) {
                    markId?.let { library.removeBookmark(it) }
                    library.removeHistory(id)
                    library.clearProgress(id)
                }
                library.barrier()
            }
            check(app.prefs.edit().putString("last", previous).commit())
            r.ui { app.finish() }
        }
    }

    private fun stress(
        r: AcceptanceRunner, file: File, uri: Uri, article: String, fullText: String, cycles: Int,
        page: (String?) -> Unit,
    ) {
        val app = r.a
        val search = fullText.takeIf { it.isNotBlank() }?.let { ZimSearchStress(r, it) }
        // Android may alias /data/data and /data/user/0. Compare the kernel's own
        // paths without following descriptors to unrelated, restricted targets.
        val target = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
            Os.readlink("/proc/self/fd/${it.fd}")
        }
        val runtime = Runtime.getRuntime()
        val documents = mutableListOf<WeakReference<ZimDocument>>()
        val views = mutableListOf<WeakReference<WebView>>()
        val sessions = mutableListOf<WeakReference<ZimReaderSession>>()
        fun nowUs() = SystemClock.elapsedRealtimeNanos() / 1000
        fun sample(cycle: Int, phase: String, zim: ZimDocument? = null): Int {
            val paths = checkNotNull(File("/proc/self/fd").listFiles()).mapNotNull { fd ->
                try {
                    Os.readlink(fd.path)
                } catch (e: ErrnoException) {
                    // The directory handle itself is closed by listFiles().
                    if (e.errno != OsConstants.ENOENT) throw e
                    null
                }
            }
            val archiveFds = paths.count { it == target }
            val data = JSONObject().put("cycle", cycle).put("phase", phase)
                .put("fds", paths.size).put("archiveFds", archiveFds).put("cacheBytes", zim?.cachedBytes ?: 0)
                .put("inputBytes", zim?.bytesRead ?: 0)
                .put("pssKiB", Debug.getPss()).put("nativeBytes", Debug.getNativeHeapAllocatedSize())
                .put("heapBytes", runtime.totalMemory() - runtime.freeMemory())
            r.report.append("ZIM_STRESS $data\n")
            return archiveFds
        }
        fun session() = app.readerSession as ZimReaderSession
        r.report.append("Archive ${file.name} bytes=${file.length()} pid=${android.os.Process.myPid()}\n")
        check(sample(0, "before") == 0)
        for (cycle in 1..cycles) {
            r.step("ZIM cycle $cycle opens an article and releases the archive") {
                val start = nowUs()
                r.ui { app.openUri(uri, "application/x-zim") }
                page(null)
                val openUs = nowUs() - start
                lateinit var owner: ReadingDocument
                r.ui {
                    owner = checkNotNull(app.libraryState.reading)
                    val reader = session()
                    check(reader.titleSearch == null) { "Search survived reopening in cycle $cycle" }
                    sessions.add(WeakReference(reader))
                    views.add(WeakReference(reader.view))
                    reader.showTitles(article)
                }
                val zim = checkNotNull(owner.prepared.zim)
                documents.add(WeakReference(zim))
                r.until { r.state { session().titleSearch?.items?.any { it.title == article } == true } }
                val key = r.textState {
                    val hit = checkNotNull(session().titleSearch).items.first { it.title == article }
                    session().chooseTitle(hit)
                    hit.key
                }
                page(key)
                search?.exercise(cycle, zim, key, page)
                check(zim.version.length == file.length() && zim.cachedBytes in 0..(2 shl 20))
                check(sample(cycle, "open", zim) > 0) { "Archive descriptor not observed" }
                // Alternate ordinary closes with closing during the search debounce. Hold only
                // the release signal across the wait so the diagnostics can collect the session.
                val pending = cycle % 2 == 0
                val closing = nowUs()
                lateinit var released: Deferred<Unit>
                r.ui {
                    val reader = session()
                    released = reader.released
                    if (pending) {
                        reader.showTitles(article, fullText = search != null)
                        check(reader.titleSearch?.query == article)
                    }
                    app.closeReader()
                    check(reader.titleSearch == null && app.readerSession == null)
                    app.libraryState.clearReading()
                    app.sourceLayout()
                }
                runBlocking { withTimeout(15_000) { owner.awaitClosed() } }
                val closeUs = nowUs() - closing
                check(released.isCompleted && !released.isCancelled) { "Unreleased session in cycle $cycle" }
                check(sample(cycle, "closed", zim) == 0) { "Archive still open after cycle $cycle" }
                check(zim.cachedBytes == 0) { "Cluster still cached after cycle $cycle" }
                val lifecycle = JSONObject().put("cycle", cycle).put("pendingSearch", pending)
                    .put("openUs", openUs).put("closeUs", closeUs)
                r.report.append("ZIM_LIFECYCLE $lifecycle\n")
            }
            if (cycle % 6 == 0) {
                // Collection is advisory. Keep these diagnostics separate from the
                // deterministic checks on the closed channel and cluster cache.
                r.waitForIdleSync()
                runtime.gc()
                System.runFinalization()
                runtime.gc()
                val data = JSONObject().put("cycle", cycle)
                    .put("documents", documents.count { it.get() != null })
                    .put("views", views.count { it.get() != null })
                    .put("sessions", sessions.count { it.get() != null })
                    .put("pssKiB", Debug.getPss())
                    .put("heapBytes", runtime.totalMemory() - runtime.freeMemory())
                r.report.append("ZIM_RETAINED $data\n")
            }
        }
        search?.verifyInterruptions()
    }

    private fun asset(site: ZimSite, dom: Document, selector: String, attr: String, mime: String): Int {
        val elements = dom.select(selector)
        for (element in elements) {
            val uri = Uri.parse(element.absUrl(attr))
            if (!site.owns(uri)) continue
            val response = site.intercept(uri, false, "GET")
            response.data.use { input ->
                if (response.statusCode == 200 && response.mimeType.startsWith(mime)) {
                    val bytes = input.readBytes()
                    if (bytes.isNotEmpty()) return bytes.size
                }
            }
        }
        val inline = elements.count { it.attr(attr).startsWith("data:", ignoreCase = true) }
        error("Select an article with a readable $mime archive entry ($inline of ${elements.size} references inline)")
    }
}
