package app.reader404.ui

import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.os.Debug
import android.os.SystemClock
import android.provider.DocumentsContract
import android.system.Os
import android.view.MotionEvent
import app.reader404.R
import app.reader404.AcceptanceRunner
import app.reader404.fixtures.ZimFixture
import app.reader404.formats.ZimCatalog
import app.reader404.formats.ZimDocument
import app.reader404.library.ReaderDataLocation
import app.reader404.storage.DocRef
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking

/** Uses only generated archives in the isolated QA provider. No external storage is needed. */
internal object ZimAcceptance {
    private fun waitForPage(r: AcceptanceRunner, key: String, first: Boolean = false) {
        val app = r.a
        // A software-emulated cold WebView must load and verify Chromium and the HTML parser.
        val virtual = android.os.Build.HARDWARE in setOf("ranchu", "goldfish")
        val deadline = SystemClock.elapsedRealtime() + if (first && virtual) 240000 else 60000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (r.state { app.ready && app.readerSession is ZimReaderSession && app.current?.chmPath == key })
                return
            Thread.sleep(200)
        }
        val state = r.textState {
            "ready=${app.ready} loading=${app.loading} path=${app.current?.chmPath} " +
                "title=${app.page?.title} progress=${app.page?.progress} dialog=${app.prompt?.javaClass?.simpleName}"
        }
        throw AssertionError("Expected ZIM page $key. $state")
    }

    @JvmStatic
    fun recovery(r: AcceptanceRunner, fromBook: Boolean) {
        val app = r.a
        check(app.packageName.endsWith(".qa"))
        val previous = app.prefs.getString("last", null)
        val directory = File(app.filesDir, "qa-zim-" + UUID.randomUUID()).apply { check(mkdir()) }
        val file = File(directory, "history.zim")
        val home = "C/dir/home.html"
        val article = "C/" + ZimFixture.SECOND
        var book: android.webkit.WebView? = null
        var bookId: String? = null
        fun session() = app.readerSession as ZimReaderSession
        fun follow(path: String, fragment: String? = null) = r.ui {
            val uri = Uri.parse(session().view.url).buildUpon().path(path).clearQuery().fragment(fragment)
            session().follow(uri.build())
        }
        try {
            ZimFixture.write(file, true, true, true, true)
            if (fromBook) r.step("The EPUB is ready and attached before switching documents") {
                r.bookOpen("reader3.epub")
                r.until { r.state { app.page?.isAttachedToWindow == true && app.page?.progress == 100 } }
                r.ui {
                    book = requireNotNull(app.page)
                    bookId = requireNotNull(app.current).id()
                }
            }
            r.step("A fresh link scrolls to the article anchor") {
                r.ui { app.openUri(Uri.fromFile(file), "application/x-zim") }
                waitForPage(r, home, first = true)
                if (fromBook) {
                    r.until { r.state { session().view.isAttachedToWindow } }
                    r.check(r.state { book?.parent == null && session().view !== book },
                        "The new article must replace the old EPUB view")
                }
                follow("/alias", "part")
                waitForPage(r, article)
                r.until { r.state { session().view.scrollY > 360 } }
            }
            for (offset in listOf(360, 0)) r.step("History restores the saved offset $offset over the anchor") {
                r.ui { session().view.scrollTo(0, offset) }
                r.until { r.state { session().view.scrollY == offset } }
                r.ui { app.moveInDocument(-1) }
                waitForPage(r, home)
                r.ui { app.moveInDocument(1) }
                waitForPage(r, article)
                val drawn = AtomicBoolean()
                r.ui {
                    session().view.postVisualStateCallback(42L, object : android.webkit.WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) = drawn.set(true)
                    })
                }
                r.until { drawn.get() && r.state { session().view.scrollY == offset && app.current?.fragment == "part" } }
            }
            r.step("An oversized article returns to the last readable page with working history") {
                follow("/oversize")
                r.until { r.state { (app.prompt as? ReaderModal.Message)?.message == app.s(R.string.zim_limit) } }
                r.ui { app.dismissPrompt() }
                waitForPage(r, article)
                r.check(r.state { app.canMoveInDocument(-1) && !app.canMoveInDocument(1) &&
                    session().view.scrollY == 0 }, "Failed navigation must preserve the previous route")
                r.ui { app.moveInDocument(-1) }
                waitForPage(r, home)
                r.ui { app.moveInDocument(1) }
                waitForPage(r, article)
            }
        } finally {
            r.ui { app.finish() }
            val last = app.prefs.getString("last", null)
            if (last == Uri.fromFile(file).toString() || (bookId != null && last == bookId))
                check(app.prefs.edit().putString("last", previous).commit())
            directory.deleteRecursively()
        }
    }

    @JvmStatic
    fun split(r: AcceptanceRunner) {
        val app = r.a
        check(app.packageName.endsWith(".qa"))
        val folder = File(app.filesDir, "fixtures/portable/parts-" + UUID.randomUUID())
        check(folder.mkdirs())
        val tree = DocumentsContract.buildTreeDocumentUri(r.fixtureAuthority, "root/portable")
        val path = folder.name + "/Atlas.zimaa"
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, "root/portable/$path")
        val first = DocRef(uri.toString()).also {
            it.tree = tree.toString()
            it.path = path
            it.name = "Atlas.zimaa"
        }
        val previous = app.prefs.getString("last", null)
        val library = app.libraryState.library
        fun errorPrompt(message: Int) {
            r.until { r.state { (app.prompt as? ReaderModal.Message)?.message == app.s(message) } }
            r.ui { app.dismissPrompt() }
        }
        try {
            val original = File(folder, "original.zim")
            ZimFixture.write(original, true, true, true, false, true)
            val bytes = original.readBytes()
            check(original.delete())
            val cuts = listOf(0, 7, 77, 157, bytes.size / 2, bytes.size - 7, bytes.size)
            val parts = cuts.zipWithNext().mapIndexed { i, (start, end) ->
                File(folder, "Atlas.zima${'a' + i}") to bytes.copyOfRange(start, end)
            }
            for ((file, content) in parts.reversed()) file.writeBytes(content)
            r.step("Selecting a single SAF document explains how to open the split archive") {
                r.ui { app.openUri(uri, "application/octet-stream") }
                errorPrompt(R.string.zim_folder)
            }
            r.step("A gap in the SAF folder is reported before reading any article") {
                val (file, content) = parts[2]
                check(file.delete())
                r.ui { app.open(first.copy(), true, true, false) }
                errorPrompt(R.string.zim_parts)
                file.writeBytes(content)
            }
            r.step("The six restored parts open as one ZIM with correct metadata and checksum") {
                r.ui { app.open(first.copy(), true, true, false) }
                waitForPage(r, "C/dir/home.html", first = true)
                val prepared = requireNotNull(app.libraryState.reading).prepared
                val zim = requireNotNull(prepared.zim)
                check(prepared.ref.id() == first.id() && prepared.ref.title == "ZIM тест")
                check(prepared.cache == null && zim.version.length == bytes.size.toLong())
                check(runBlocking { zim.verifyChecksum() })
            }
            r.step("Full-text search ranks the more frequent match first across SAF volumes") {
                val session = app.readerSession as ZimReaderSession
                r.ui { session.showTitles("temperature", fullText = true) }
                r.until { r.state { session.titleSearch?.items?.size == 2 } }
                r.check(r.state {
                    session.titleSearch?.items?.map { it.key } == listOf("C/cafe", "C/" + ZimFixture.SECOND)
                }, "Expected the second document before the first")
            }
            r.step("Visible full-text results receive highlighted article text after the title list") {
                val session = app.readerSession as ZimReaderSession
                r.ui { session.showTitles("temperature degrees", fullText = true) }
                r.until { r.state { session.titleSearch?.snippets?.get("C/cafe") != null } }
                r.check(r.state {
                    val search = requireNotNull(session.titleSearch)
                    val excerpt = requireNotNull(search.snippets["C/cafe"])
                    search.items.single().title == "Café" && excerpt.text().startsWith("Water temperature") &&
                        excerpt.highlights().map { excerpt.text().substring(it.start(), it.end()) } ==
                        listOf("temperature", "degrees")
                }, "Expected highlights in visible body text")
            }
            r.step("An apostrophe variant matches one required word across SAF volumes") {
                val session = app.readerSession as ZimReaderSession
                r.ui { session.showTitles("кав’ярня target", fullText = true) }
                r.until { r.state { session.titleSearch?.items?.singleOrNull()?.key == "C/" + ZimFixture.SECOND } }
                r.check(r.state { "C/cafe" !in requireNotNull(session.titleSearch).snippets }, "Stale snippet")
            }
            r.step("Full-text search spans SAF volumes and resolves a result to the original article") {
                val session = app.readerSession as ZimReaderSession
                r.ui {
                    session.showTitles("Target", fullText = true)
                    session.showTitles("temperature degrees", fullText = true)
                }
                r.until { r.state { session.titleSearch?.items?.singleOrNull()?.key == "C/cafe" } }
                r.ui { session.chooseTitle(requireNotNull(session.titleSearch).items.single()) }
                waitForPage(r, "C/cafe")
                r.ui { app.moveInDocument(-1) }
                waitForPage(r, "C/dir/home.html")
            }
            r.step("Article lookup and back navigation span volume boundaries") {
                val session = app.readerSession as ZimReaderSession
                r.ui { session.showTitles("Caf") }
                r.until { r.state { session.titleSearch?.items?.singleOrNull()?.title == "Café" } }
                r.ui { session.chooseTitle(requireNotNull(session.titleSearch).items.single()) }
                waitForPage(r, "C/cafe")
                r.ui { app.moveInDocument(-1) }
                waitForPage(r, "C/dir/home.html")
            }
        } finally {
            val owner = app.libraryState.reading
            r.ui {
                app.closeReader()
                app.libraryState.clearReading()
            }
            runBlocking {
                owner?.awaitClosed()
                library.removeHistory(first.id())
                library.clearProgress(first.id())
                library.flushPortable()
            }
            check(app.prefs.edit().putString("last", previous).commit())
            check(folder.deleteRecursively())
            r.ui { app.finish() }
        }
    }

    @JvmStatic
    fun run(r: AcceptanceRunner) {
        val app = r.a
        check(app.packageName.endsWith(".qa"))
        val folder = File(app.filesDir, "fixtures/portable").apply { mkdirs() }
        val tree = DocumentsContract.buildTreeDocumentUri(r.fixtureAuthority, "root/portable")
        val prefix = "qa-zim-" + UUID.randomUUID()
        val modern = File(folder, "$prefix.zim")
        val legacy = File(folder, "$prefix-old.zim")
        fun uri(file: File) = DocumentsContract.buildDocumentUriUsingTree(tree, "root/portable/" + file.name)
        fun page(key: String, first: Boolean = false) = waitForPage(r, key, first)
        fun session() = app.readerSession as ZimReaderSession
        val library = app.libraryState.library
        val fixtureIdPrefix = DocumentsContract.buildDocumentUri(r.fixtureAuthority, "root/portable/qa-zim-")
        val previousDocument = app.prefs.getString("last", null)?.takeUnless { it.startsWith(fixtureIdPrefix.toString()) }
        var savedBookmark: String? = null
        try {
            ZimFixture.write(modern, true, true)
            ZimFixture.write(legacy, false, false)
            r.step("ZIM ACTION_VIEW replaces a failed open and keeps scripts and networking disabled") {
                val missing = uri(File(folder, "$prefix-missing.zim"))
                var previousPrompt: ReaderModal? = null
                r.ui {
                    previousPrompt = app.prompt
                    app.openUri(missing, "application/x-zim")
                }
                r.until { r.state {
                    app.prompt !== previousPrompt && (app.prompt as? ReaderModal.Message)?.title == app.s(R.string.open_error)
                } }
                r.ui {
                    app.handleIntent(Intent(Intent.ACTION_VIEW).setDataAndType(uri(modern), "application/x-zim"))
                }
                page("C/dir/home.html", first = true)
                r.check(r.state { app.prompt == null }, "Previous opening error obscures the new article")
                r.until { r.state { app.page?.title == "ZIM home" && (app.page?.height ?: 0) > 0 } }
                r.check(r.state {
                    val settings = session().view.settings
                    !settings.javaScriptEnabled && !settings.allowFileAccess && !settings.allowContentAccess &&
                        settings.blockNetworkLoads && app.current?.author == "404reader QA" &&
                        app.current?.title == "ZIM тест" && !app.current?.cover.isNullOrEmpty()
                }, "provider metadata or WebView settings incorrect")
            }
            r.step("Tap a relative link through a redirect to an encoded article and anchor") {
                r.waitForIdleSync()
                r.ui {
                    val view = session().view
                    val time = SystemClock.uptimeMillis()
                    val point = 30f * view.resources.displayMetrics.density
                    for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val tap = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, point, point, 0)
                        try { view.dispatchTouchEvent(tap) } finally { tap.recycle() }
                    }
                }
                page("C/" + ZimFixture.SECOND)
                r.until { r.state { session().view.scrollY > 0 && app.current?.fragment == "part" } }
            }
            r.step("Article history and scroll offset survive back and forward") {
                r.ui { session().view.scrollTo(0, 360) }
                r.until { r.state { session().view.scrollY == 360 } }
                r.ui { app.moveInDocument(-1) }
                page("C/dir/home.html")
                r.ui { app.moveInDocument(1) }
                page("C/" + ZimFixture.SECOND)
                r.until { r.state { kotlin.math.abs(session().view.scrollY - 360) < 8 } }
            }
            r.step("A saved bookmark restores its article, anchor and scroll offset") {
                val done = AtomicBoolean()
                val id = r.textState { requireNotNull(app.current).id() }
                r.ui { app.bookmarks.add { done.set(true) } }
                r.until { done.get() }
                val mark = runBlocking { library.bookmarkWindow(id, "", 0, 2).single().restore() }
                savedBookmark = mark.id
                r.check(mark.ref.fragment == "part" && mark.ref.y > 0 && mark.ref.overallProgress > 0f &&
                    mark.title.contains("ZIM second"), "Bookmark must include the current article and progress")
                r.ui { session().home() }
                page("C/dir/home.html")
                r.ui { app.bookmarks.open(mark) }
                page("C/" + ZimFixture.SECOND)
                r.until { r.state { app.current?.fragment == "part" && kotlin.math.abs(session().view.scrollY - 360) < 8 } }
                r.ui { app.bookmarks.mode(false) }
            }
            r.step("Home and native page search work without JavaScript") {
                r.ui { session().home() }
                page("C/dir/home.html")
                r.ui { app.startSearch(false); app.changeSearch("ZimHomeNeedle") }
                r.until { r.state { app.searchTotal == 1 } }
                r.ui { app.onBackPressedDispatcher.onBackPressed() }
                r.check(r.state { !app.finding && app.current?.chmPath == "C/dir/home.html" }, "Back must close search")
            }
            r.step("Infoboxes and wide data tables keep the article within the viewport") {
                r.ui { session().showTitles("Caf") }
                r.until { r.state { session().titleSearch?.items?.singleOrNull()?.title == "Café" } }
                r.ui { session().chooseTitle(requireNotNull(session().titleSearch).items.single()) }
                page("C/cafe")
                val drawn = AtomicBoolean()
                r.ui {
                    session().view.postVisualStateCallback(0, object : android.webkit.WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) = drawn.set(true)
                    })
                }
                r.until { drawn.get() }
                r.check(r.state {
                    val view = session().view
                    !view.canScrollHorizontally(-1) && !view.canScrollHorizontally(1)
                }, "A wide table or reference expanded the page")
                r.ui { app.startSearch(false); app.changeSearch("WideTableEnd") }
                r.until { r.state { app.searchTotal == 1 } }
                r.ui { app.onBackPressedDispatcher.onBackPressed(); session().home() }
                page("C/dir/home.html")
            }
            var savedY = 0f
            r.step("A Cyrillic title prefix resolves an alias and supersedes the earlier query") {
                r.ui { session().showTitles("Home"); session().showTitles("ста") }
                r.until { r.state { session().titleSearch?.items?.singleOrNull()?.title == "Статья по ссылке" } }
                r.ui { session().chooseTitle(requireNotNull(session().titleSearch).items.single()) }
                page("C/" + ZimFixture.SECOND)
                r.until { r.state { session().view.title == "ZIM second" && session().titleSearch == null } }
                // A finished navigation can precede the first draw after the search dialog closes.
                val drawn = AtomicBoolean()
                r.ui {
                    session().view.postVisualStateCallback(0, object : android.webkit.WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) = drawn.set(true)
                    })
                }
                r.until { drawn.get() }
                r.ui { session().view.scrollTo(0, 460) }
                r.until { r.state { session().view.scrollY == 460 } }
                r.ui {
                    app.savePosition()
                    savedY = requireNotNull(app.current).y
                    check(savedY > 0f) { "Expected a nonzero saved position at 460 pixels" }
                }
                runBlocking { library.barrier() }
            }
            r.step("Folder reference without a main page opens the bounded legacy index") {
                r.ui {
                    val item = DocRef(uri(legacy).toString()).apply {
                        this.tree = tree.toString()
                        path = legacy.name
                        name = legacy.name
                    }
                    app.open(item, true, true, false)
                }
                page(ZimCatalog.INDEX)
                r.ui {
                    val origin = Uri.parse(session().view.url)
                    session().follow(origin.buildUpon().path("/A/dir/home.html").clearQuery().build())
                }
                page("A/dir/home.html")
                r.until { r.state { session().view.title == "ZIM home" } }
            }
            r.step("Legacy title lookup is bounded and reopening a different archive restores progress") {
                r.ui { session().showTitles("item") }
                r.until { r.state { session().titleSearch?.items?.size == 32 } }
                r.ui {
                    session().dismissTitles()
                    app.openUri(uri(modern), "application/x-zim")
                }
                page("C/" + ZimFixture.SECOND)
                try {
                    r.until { r.state { kotlin.math.abs(session().view.scrollY - 460) < 8 } }
                } catch (failure: AssertionError) {
                    throw AssertionError(r.textState {
                        val view = session().view
                        "Expected 460 pixels at y=$savedY. Restored y=${app.current?.y}, " +
                            "scroll=${view.scrollY}, scale=${view.pageScale}, content=${view.contentHeight}"
                    }, failure)
                }
            }
            r.step("A copied ZIM and .404reader restore progress and an independent bookmark") {
                portable(r, modern, uri(modern), File(folder, "$prefix-transfer"))
            }
            r.step("SAF reads a sparse ZIM above 4 GiB without copying or scanning the whole file") {
                val large = File(folder, "$prefix-large.zim")
                sparse(r, modern, large, uri(large))
            }
        } finally {
            savedBookmark?.let { id -> runBlocking { library.removeBookmark(id) } }
            r.ui { app.finish() }
            modern.delete()
            legacy.delete()
            // The instrumentation process can exit before an asynchronous preference write finishes.
            if (app.prefs.getString("last", null)?.contains(prefix) == true)
                check(app.prefs.edit().putString("last", previousDocument).commit())
        }
    }

    private fun portable(r: AcceptanceRunner, fixture: File, originalUri: Uri, folder: File) {
        val app = r.a
        val library = app.libraryState.library
        val priorMode = ReaderDataLocation.selected(app.prefs)
        val source = File(folder, "original/sample.zim")
        val copy = File(folder, "copy/sample.zim")
        val article = "C/" + ZimFixture.SECOND
        fun session() = app.readerSession as ZimReaderSession
        fun open(uri: Uri, path: String) {
            val id = DocRef(uri.toString()).id()
            r.ui { app.openUri(uri, "application/x-zim") }
            r.until { r.state {
                app.ready && app.current?.id() == id && app.current?.chmPath == path &&
                    app.readerSession is ZimReaderSession && app.prompt == null
            } }
        }
        check(folder.mkdir())
        try {
            runBlocking { library.setReaderDataLocation(ReaderDataLocation.FOLDERS) }
            fixture.copyTo(source)
            open(Uri.fromFile(source), "C/dir/home.html")
            r.ui {
                val url = Uri.parse(session().view.url)
                session().follow(url.buildUpon().path("/alias").clearQuery().fragment("part").build())
            }
            r.until { r.state { app.ready && app.current?.chmPath == article && session().view.scrollY > 0 } }
            r.ui { session().view.scrollTo(0, 420) }
            r.until { r.state { session().view.scrollY == 420 } }
            val saved = AtomicBoolean()
            r.ui { app.bookmarks.add { saved.set(true) } }
            r.until { saved.get() }
            runBlocking { library.flushPortable() }
            val data = File(source.parentFile, ".404reader")
            check(data.isFile && !data.readText().contains(folder.absolutePath))
            source.copyTo(copy)
            data.copyTo(File(copy.parentFile, data.name))
            val id = Uri.fromFile(copy).toString()
            open(Uri.fromFile(copy), article)
            r.until { r.state { app.current?.fragment == "part" && kotlin.math.abs(session().view.scrollY - 420) < 8 } }
            val mark = runBlocking { library.bookmarkWindow(id, "", 0, 2).single().restore() }
            check(mark.ref.id() == id && mark.ref.chmPath == article && mark.ref.fragment == "part")
            r.ui { session().home() }
            r.until { r.state { app.ready && app.current?.chmPath == "C/dir/home.html" } }
            r.ui { app.bookmarks.open(mark) }
            r.until { r.state {
                app.ready && app.current?.id() == id && app.current?.chmPath == article &&
                    app.current?.fragment == "part" && kotlin.math.abs(session().view.scrollY - 420) < 8
            } }
            r.ui { app.bookmarks.mode(false) }
            open(originalUri, article)
        } finally {
            try {
                runBlocking {
                    for (file in listOf(source, copy)) {
                        val id = Uri.fromFile(file).toString()
                        for (mark in library.bookmarkWindow(id, "", 0, 2)) library.removeBookmark(mark.restore().id)
                        library.removeHistory(id)
                        library.clearProgress(id)
                    }
                    library.flushPortable()
                }
            } finally {
                runBlocking { library.setReaderDataLocation(priorMode) }
                check(folder.deleteRecursively())
            }
        }
    }

    /** Move the tiny fixture's directory, index and cluster above the 32-bit boundary. */
    private fun sparse(r: AcceptanceRunner, fixture: File, file: File, uri: Uri) {
        val gap = 1L shl 32
        val bytes = fixture.readBytes()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val paths = header.getLong(32).toInt()
        val clusters = header.getLong(48).toInt()
        val first = header.getLong(clusters).toInt()
        val end = header.getLong(72).toInt()
        check(header.getInt(28) == 1 && header.getLong(40) == -1L && end == bytes.size - 16)
        fun shift(offset: Int) { header.putLong(offset, header.getLong(offset) + gap) }
        for (offset in listOf(32, 48, 72, clusters)) shift(offset)
        repeat(header.getInt(24)) { shift(paths + 8 * it) }
        val digest = MessageDigest.getInstance("MD5")
        digest.update(bytes, 0, first)
        val zeros = ByteArray(1 shl 20)
        repeat((gap / zeros.size).toInt()) { digest.update(zeros) }
        digest.update(bytes, first, end - first)
        check(file.createNewFile())
        try {
            RandomAccessFile(file, "rw").use { out ->
                out.write(bytes, 0, first)
                out.seek(gap + first)
                out.write(bytes, first, end - first)
                out.write(digest.digest())
            }
            val disk = Os.stat(file.path).st_blocks * 512L
            check(file.length() == gap + bytes.size && disk < 1L shl 20)
            val before = Debug.getPss()
            val start = SystemClock.elapsedRealtimeNanos()
            ZimDocument.open(r.a.storage, DocRef(uri.toString()), CancellationSignal()).use { zim ->
                val opened = SystemClock.elapsedRealtimeNanos()
                val openBytes = zim.bytesRead
                check(zim.version.length == file.length() && zim.catalog.home == "C/dir/home.html")
                fun read(path: String) = requireNotNull(zim.resource('C', path, 1L shl 20)).use { it.readBytes() }
                check(read("dir/home.html").isNotEmpty())
                val firstPage = SystemClock.elapsedRealtimeNanos()
                val firstBytes = zim.bytesRead
                val count = 20
                val search = LongArray(count)
                val loads = LongArray(count)
                runBlocking {
                    repeat(count) { i ->
                        val time = SystemClock.elapsedRealtimeNanos()
                        val hit = requireNotNull(zim.searchArticles("ста")).items.single()
                        val found = SystemClock.elapsedRealtimeNanos()
                        check(hit.key == "C/" + ZimFixture.SECOND)
                        check(read(hit.key.substring(2)).isNotEmpty())
                        search[i] = (found - time) / 1000
                        loads[i] = (SystemClock.elapsedRealtimeNanos() - found) / 1000
                    }
                }
                check(zim.bytesRead < 16L shl 20 && zim.cachedBytes == 0)
                val after = Debug.getPss()
                r.report.append("ZIM_SAF bytes=${file.length()} allocated=${disk} open_us=${(opened-start)/1000} " +
                    "open_bytes=$openBytes first_us=${(firstPage-start)/1000} first_bytes=$firstBytes " +
                    "samples=$count search_median_us=${search.sorted()[9]} read_median_us=${loads.sorted()[9]} " +
                    "input_bytes=${zim.bytesRead} cache_bytes=${zim.cachedBytes} pss_before_kib=$before pss_after_kib=$after\n")
            }
        } finally {
            check(file.delete())
        }
    }
}
