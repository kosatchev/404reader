package app.reader404.ui

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.MotionEvent
import app.reader404.AcceptanceRunner
import app.reader404.fixtures.ZimFixture
import app.reader404.formats.ZimCatalog
import app.reader404.storage.DocRef
import java.io.File
import java.util.UUID

/** Uses only generated archives in the isolated QA provider. No external storage is needed. */
internal object ZimAcceptance {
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
        fun page(key: String, first: Boolean = false) {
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
        fun session() = app.readerSession as ZimReaderSession
        try {
            ZimFixture.write(modern, true, true)
            ZimFixture.write(legacy, false, false)
            r.step("ZIM ACTION_VIEW opens a provider asset with scripts and networking disabled") {
                r.ui {
                    app.handleIntent(Intent(Intent.ACTION_VIEW).setDataAndType(uri(modern), "application/x-zim"))
                }
                page("C/dir/home.html", first = true)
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
            r.step("Home and native page search work without JavaScript") {
                r.ui { session().home() }
                page("C/dir/home.html")
                r.ui { app.startSearch(false); app.changeSearch("ZimHomeNeedle") }
                r.until { r.state { app.searchTotal == 1 } }
                r.ui { app.onBackPressedDispatcher.onBackPressed() }
                r.check(r.state { !app.finding && app.current?.chmPath == "C/dir/home.html" }, "Back must close search")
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
        } finally {
            r.ui {
                if (app.prefs.getString("last", null)?.contains(prefix) == true)
                    app.prefs.edit().remove("last").apply()
            }
            r.ui { app.finish() }
            modern.delete()
            legacy.delete()
        }
    }
}
