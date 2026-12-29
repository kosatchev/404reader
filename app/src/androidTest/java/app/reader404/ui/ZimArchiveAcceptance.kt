package app.reader404.ui

import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.provider.DocumentsContract
import android.webkit.WebView
import app.reader404.AcceptanceRunner
import app.reader404.formats.ZimDocument
import app.reader404.formats.ZimSite
import app.reader404.storage.DocRef
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/** Opt-in checks on a private copy. Run the restore suite in a new instrumentation process. */
internal object ZimArchiveAcceptance {
    @JvmStatic
    fun run(r: AcceptanceRunner, archive: String, article: String, restore: Boolean) {
        val app = r.a
        check(app.packageName.endsWith(".qa"))
        require(archive.matches(Regex("qa-zim-[a-f0-9]{12,32}/[a-zA-Z0-9._-]+[.]zim")))
        require(article.isNotBlank() && article.length <= 128)
        val root = File(app.filesDir, "fixtures")
        val file = File(root, archive)
        check(file.isFile && file.canonicalFile == File(root.canonicalFile, archive))
        val tree = DocumentsContract.buildTreeDocumentUri(r.fixtureAuthority, "root/" + archive.substringBefore('/'))
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, "root/$archive")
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
            report.put("pssBeforeKiB", Debug.getPss())
            val start = now()
            r.ui { app.openUri(uri, "application/x-zim") }
            page()
            report.put("openMs", now() - start)
            lateinit var zim: ZimDocument
            r.ui { zim = requireNotNull(app.libraryState.reading?.prepared?.zim) }
            check(zim.version.length == file.length())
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
                r.step("Find an article by title and render its HTML") {
                    val query = article.dropLast(1).ifBlank { article }
                    val search = now()
                    r.ui { session().showTitles(query) }
                    r.until { r.state { session().titleSearch?.items?.any { it.title == article } == true } }
                    report.put("searchMs", now() - search)
                    val selected = now()
                    r.ui {
                        hit = requireNotNull(session().titleSearch).items.first { it.title == article }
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

    private fun asset(site: ZimSite, dom: Document, selector: String, attr: String, mime: String): Int {
        for (element in dom.select(selector)) {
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
        error("Select an article containing a readable $mime resource")
    }
}
