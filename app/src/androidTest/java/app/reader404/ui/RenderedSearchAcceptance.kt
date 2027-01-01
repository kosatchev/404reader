package app.reader404.ui

import app.reader404.reader.WebAccess
import android.app.ActivityManager
import androidx.lifecycle.Lifecycle
import app.reader404.AcceptanceRunner
import app.reader404.formats.BookContent
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Function
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/** Actual Android browser, CSS, resource interception and streamed index text. */
internal object RenderedSearchAcceptance {
    private class Book(val file: File, val html: String, val resources: Map<String, String>, format: String = "epub") :
        BookContent(file, "Rendered search", format, Function { null }) {
        init {
            chapters.add("/chapter.html")
            entries[key("/chapter.html")] = Entry("/chapter.html", html.length.toLong())
            resources.forEach { (name, value) -> entries[key(name)] = Entry(name, value.length.toLong()) }
        }
        override fun read(path: String, limit: Int): ByteArray {
            val value = if (path == "/chapter.html") html else resources[path] ?: throw FileNotFoundException(path)
            return value.toByteArray()
        }
        override fun close() { closed = true; file.delete() }
    }

    @JvmStatic fun run(r: AcceptanceRunner) {
        val fixtures = JSONArray(r.a.assets.open("books/search-layout.json").bufferedReader().use { it.readText() })
        val worker = Executors.newSingleThreadExecutor()
        try {
            for (mode in 0..2) for (width in listOf(390, 900)) {
                for (i in 0 until fixtures.length()) {
                    val fixture = fixtures.getJSONObject(i)
                    val resources = fixture.getJSONObject("resources").let { values ->
                        values.keys().asSequence().associateWith { values.getString(it) }
                    }
                    val file = File(r.a.cacheDir, "qa-search-${UUID.randomUUID()}.book").apply { writeText(fixture.toString()) }
                    Book(file, fixture.getString("html"), resources).use { book ->
                        val density = r.a.resources.displayMetrics.density
                        val source = BookTextRenderer(r.a.applicationContext, book, "device-$mode-$width-$i",
                            (width * density).toInt(), (844 * density).toInt(), 100, mode == 1,
                            mode == 2, if (mode == 2) TextZoomController.REFLOW else "", false,
                            WebAccess(), false, r.a.webPower)
                        try {
                            r.step("rendered search: mode=$mode width=$width ${fixture.getString("name")}") {
                                val text = worker.submit<String> { source.read("/chapter.html") }.get(30, TimeUnit.SECONDS)
                                val modeName = if (mode == 1) "paged" else if (mode == 2) "scroll" else "chapter"
                                val expected = fixture.optJSONObject("modeTexts")?.optString(modeName)?.takeIf { it.isNotEmpty() }
                                    ?: fixture.optJSONObject("texts")?.optString(width.toString())?.takeIf { it.isNotEmpty() }
                                    ?: fixture.getString("text")
                                r.check(text == expected, "Expected '$expected', received '$text'")
                            }
                        } finally {
                            source.close(); source.released.get(10, TimeUnit.SECONDS)
                        }
                    }
                }
            }
            for (scroll in listOf(false, true)) r.step("nonvisual fixed-layout callbacks finish before indexing, scroll=$scroll") {
                val html = "<style>.target{display:none}#readerFixedLayout[style*='width'] .target{display:block}</style><p class='target'>needle first</p><p>needle second</p>"
                val file = File(r.a.cacheDir, "qa-fit-${UUID.randomUUID()}.book").apply { writeText(html) }
                Book(file, html, emptyMap()).use { book ->
                    val density = r.a.resources.displayMetrics.density
                    val source = BookTextRenderer(r.a.applicationContext, book, "fixed-$scroll", (390*density).toInt(),
                        (844*density).toInt(), 100, false, scroll, "", true, WebAccess(), false, r.a.webPower)
                    try {
                        val text = worker.submit<String> { source.read("/chapter.html") }.get(30, TimeUnit.SECONDS)
                        r.check(text == "needle first needle second", "fixed layout executed: $text")
                    } finally { source.close(); source.released.get(10, TimeUnit.SECONDS) }
                }
            }
            r.step("CHM authored scripts see the same local storage policy as the reading view") {
                val html = "<p id='result'>storage unavailable</p><script>try{localStorage.setItem('reader-search-test','needle');document.getElementById('result').textContent=localStorage.getItem('reader-search-test')}catch(e){}</script>"
                val file = File(r.a.cacheDir, "qa-storage-${UUID.randomUUID()}.book").apply { writeText(html) }
                Book(file, html, emptyMap(), "chm").use { book ->
                    val source = BookTextRenderer(r.a.applicationContext, book, "local-storage", 1080, 1920,
                        100, false, false, "", false, WebAccess(), true, r.a.webPower)
                    try {
                        val text = worker.submit<String> { source.read("/chapter.html") }.get(30, TimeUnit.SECONDS)
                        r.check(text == "needle", "authored script can use local storage: $text")
                    } finally { source.close(); source.released.get(10, TimeUnit.SECONDS) }
                }
            }
            runUi(r)
            runMarkdown(r)
        } finally { worker.shutdownNow(); worker.awaitTermination(10, TimeUnit.SECONDS) }
    }
    @JvmStatic fun runUi(r: AcceptanceRunner) = r.withBookPreferences {
        r.step("full-book search uses the rendered index and reveals each match in the reading UI") {
            verifyMatches(r, startSearch(r))
        }
    }

    @JvmStatic fun runResume(r: AcceptanceRunner) = r.withBookPreferences {
        val app = r.a
        check(app.packageName.endsWith(".qa"))
        val reader = startSearch(r)
        val states = reader.searchModel.changes
        @Suppress("DEPRECATION")
        val task = app.getSystemService(ActivityManager::class.java).appTasks.single { it.taskInfo?.id == app.taskId }
        r.step("Stop the QA task while the EPUB search index is incomplete") {
            // Force a real render even if a previous run populated the cache.
            r.ui { reader.rebuildIndex() }
            runBlocking {
                withTimeout(10_000) { states.first { it.indexing && !it.index.complete } }
            }
            r.ui {
                check(states.value.indexing && app.resumed && app.hasWindowFocus())
                check(app.moveTaskToBack(true))
            }
            r.until { r.state { !app.resumed && app.lifecycle.currentState == Lifecycle.State.CREATED } }
            val paused = states.value
            r.report.append("EPUB_STOPPED ${paused.index}\n")
            check(!paused.indexing && !paused.index.complete && paused.query == "ORCHID505")
        }
        r.step("Resume the same EPUB search and reveal both matches without typing again") {
            task.moveToFront()
            r.until { r.state { app.resumed && app.hasWindowFocus() && app.readerSession === reader } }
            verifyMatches(r, reader)
        }
    }

    private fun startSearch(r: AcceptanceRunner): BookReaderSession {
        r.ui { r.a.prefs.edit().putBoolean("book_scroll", false).putBoolean("book_paged", false).apply() }
        r.bookOpen("reader3.epub")
        r.ui {
            r.a.startSearch(false); r.a.setSearchScope(true)
            r.a.changeSearch("obsolete"); r.a.changeSearch("ORCHID505")
        }
        r.until { r.state { r.a.ready && !r.a.busySearch && r.a.searchTotal > 0 } }
        return r.a.readerSession as BookReaderSession
    }

    private fun verifyMatches(r: AcceptanceRunner, reader: BookReaderSession) {
        r.until { r.state { r.a.ready && !r.a.busySearch && r.a.searchTotal > 0 } }
        val result = reader.searchModel.changes.value
        val matches = result.matches
        r.report.append("EPUB_SEARCH ${result.index} matches=${matches.size}\n")
        check(result.query == "ORCHID505" && !result.error && !result.indexing && !result.searching)
        check(result.index.complete && !result.index.limited && result.index.failed == 0 &&
            result.index.indexed == 2 && result.index.total == 2)
        r.check(matches.map { it.path } == reader.book.chapters, "one match in each chapter")
        for (position in matches.indices) {
            if (position > 0) r.ui { r.a.finder!!.next(true) }
            try {
                r.until { r.state {
                    r.a.ready && r.a.searchCurrent == position + 1 && r.a.searchTotal == 2 &&
                        r.a.current!!.chmPath == matches[position].path
                } }
            } catch (failure: AssertionError) {
                val detail = r.textState {
                    "position=$position expected=${matches[position]} current=${r.a.current?.chmPath} " +
                        "ready=${r.a.ready} counter=${r.a.searchCurrent}/${r.a.searchTotal} " +
                        "busy=${r.a.busySearch} state=${reader.searchModel.changes.value}"
                }
                throw AssertionError(detail, failure)
            }
            r.jsTrue("!!document.documentElement.querySelector(':scope>canvas[aria-hidden=\"true\"]')")
        }
        r.ui { r.a.closeSearch() }
        r.check(!reader.searchModel.changes.value.visible, "closing search stops its work")
    }

    @JvmStatic fun runMarkdown(r: AcceptanceRunner) = r.withBookPreferences {
        for (mode in 0..2) {
            r.step("Markdown reveals both off-screen code matches, mode=$mode") {
                r.ui { r.a.prefs.edit().putBoolean("book_paged", mode == 1).putBoolean("book_scroll", mode == 2).apply() }
                r.bookOpen("search-navigation.md")
                val path = r.textState { r.a.current!!.chmPath }
                r.js("""
                    window.qaMarkdownDocument=()=>window.ReaderScroll?ReaderScroll.findDocument(${JSONObject.quote(path)}):document;
                    window.qaMarkdownVisible=(needle,ordinal=0)=>{
                      const d=qaMarkdownDocument();if(!d)return false;
                      const walker=d.createTreeWalker(d.body,NodeFilter.SHOW_TEXT);let n;
                      while((n=walker.nextNode())){
                        if(n.parentElement.closest('.md-raw,.md-toolbar,script,style'))continue;
                        let at=0;while((at=n.data.indexOf(needle,at))>=0){
                          if(ordinal--===0){const r=d.createRange();r.setStart(n,at);r.setEnd(n,at+needle.length);
                            const b=r.getBoundingClientRect(),o=d===document?{left:0,top:0}:d.defaultView.frameElement.getBoundingClientRect();
                            window.qaMarkdownDetail={needle,ordinal,left:b.left+o.left,right:b.right+o.left,top:b.top+o.top,bottom:b.bottom+o.top,width:innerWidth,height:innerHeight,page:window.ReaderPages?.state(),stats:d.defaultView.ReaderMd.stats()};
                            return b.width>0&&b.height>0&&b.left+o.left>=-1&&b.right+o.left<=innerWidth+1&&b.top+o.top>=-1&&b.bottom+o.top<=innerHeight+1;}
                          at+=needle.length;
                        }
                      }return false;
                    };true
                """.trimIndent())
                r.ui { r.a.startSearch(false); r.a.setSearchScope(true); r.a.changeSearch("FAR_MATCH") }
                r.until { r.state { !r.a.busySearch && r.a.searchTotal == 2 } }
                r.jsTrue("qaMarkdownVisible('FAR_MATCH')")
                r.ui { r.a.finder!!.next(true) }
                r.until { r.state { r.a.searchCurrent == 2 } }
                r.jsTrue("qaMarkdownVisible('FAR_MATCH',1)")
                if (mode == 1) r.jsTrue("ReaderPages.state().page>0&&document.getElementById('reader-page-viewport').scrollLeft===0")
            }
            r.step("Markdown reveals long code lines and wide table cells, mode=$mode") {
                for (needle in listOf("HORIZONTAL_MATCH", "TABLE_MATCH")) {
                    r.ui { r.a.changeSearch(needle) }
                    r.until { r.state { !r.a.busySearch && r.a.searchTotal == 1 } }
                    try { r.jsTrue("qaMarkdownVisible(${JSONObject.quote(needle)})") }
                    catch (failure: Throwable) { throw AssertionError(r.js("JSON.stringify(window.qaMarkdownDetail)"), failure) }
                    r.jsTrue("(function(){const c=document.documentElement.querySelector(':scope>canvas[aria-hidden=\"true\"]');return c&&c.getContext('2d').getImageData(0,0,c.width,c.height).data.some((v,i)=>i%4===3&&v>0)})()")
                }
                r.ui { r.a.closeSearch() }
                r.until { r.state {
                    val insets = androidx.core.view.ViewCompat.getRootWindowInsets(r.a.root)
                    insets == null || !insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())
                } }
            }
            r.step("Markdown cancellation and replacement release the target and suppress stale navigation, mode=$mode") {
                val path = r.textState { r.a.current!!.chmPath }
                // Closing the IME changes the viewport and can clamp a bottom position.
                // Establish a visible top anchor before comparing raw scroll coordinates.
                r.js("if(window.ReaderScroll)ReaderScroll.go({path:${JSONObject.quote(path)},ratio:0});else if(window.ReaderPages&&!ReaderPages.vertical)ReaderPages.go(0);else scrollTo(0,0);true")
                try { r.jsTrue("qaMarkdownVisible('START_MATCH')") }
                catch (failure: Throwable) { throw AssertionError(r.js("JSON.stringify(window.qaMarkdownDetail)"), failure) }
                val command = "window.ReaderScroll?ReaderTextFind.show(${JSONObject.quote(path)},'FAR_MATCH',0,'#805000'):ReaderTextFind.query('FAR_MATCH','#805000')"
                r.js("window.qaCancelled=false;window.qaBeforeScroll=scrollY;window.qaBeforePage=window.ReaderPages?.state().page;" +
                    "$command;ReaderTextFind.clear();setTimeout(()=>{window.qaCancelled=scrollY===qaBeforeScroll&&window.ReaderPages?.state().page===qaBeforePage&&qaMarkdownDocument().defaultView.ReaderMd.stats().retained===0&&!document.documentElement.querySelector(':scope>canvas[aria-hidden=\"true\"]')},150);true")
                r.jsTrue("window.qaCancelled===true")
                val start = "window.ReaderScroll?ReaderTextFind.show(${JSONObject.quote(path)},'START_MATCH',0,'#805000'):ReaderTextFind.query('START_MATCH','#805000')"
                r.js("window.qaReplaced=false;$command;$start;setTimeout(()=>{window.qaReplaced=qaMarkdownVisible('START_MATCH')&&qaMarkdownDocument().defaultView.ReaderMd.stats().retained===0},200);true")
                r.jsTrue("window.qaReplaced===true")
                r.js("ReaderTextFind.clear();true")
            }
        }
    }

}
