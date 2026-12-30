package app.reader404.ui

import android.net.Uri
import app.reader404.AcceptanceRunner
import app.reader404.fixtures.ZimFixture
import app.reader404.reader.ReadingDocument
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Interrupt document selection before decoder preparation, with a real reading session attached. */
internal object FormatSwitchAcceptance {
    @JvmStatic
    fun run(r: AcceptanceRunner) {
        check(r.a.packageName.endsWith(".qa"))
        val library = r.a.libraryState.library
        val previous = r.a.prefs.getString("last", null)
        val archive = File.createTempFile("switch-", ".zim", r.a.filesDir)
        val uri = Uri.fromFile(archive)
        val home = "C/dir/home.html"
        val article = "C/" + ZimFixture.SECOND
        fun session() = r.a.readerSession as ZimReaderSession
        fun page(key: String) = r.until { r.state {
            r.a.ready && r.a.readerSession is ZimReaderSession && r.a.current?.uri == uri.toString() &&
                r.a.current?.chmPath == key && session().view.isAttachedToWindow
        } }
        fun released(owner: ReadingDocument) = runBlocking { withTimeout(15_000) { owner.awaitClosed() } }
        try {
            ZimFixture.write(archive, true, true)
            r.bookOpen("reader3.epub")
            val book = requireNotNull(r.a.libraryState.reading)
            r.step("Back cancels ZIM selection and keeps the EPUB search and both matches") {
                r.ui {
                    r.a.startSearch(false)
                    r.a.changeSearch("ORCHID505")
                }
                r.until { r.state { r.a.ready && !r.a.busySearch && r.a.searchTotal == 2 } }
                r.ui {
                    val finder = requireNotNull(r.a.finder)
                    r.a.openUri(uri, "application/x-zim")
                    check(r.a.pendingOpening())
                    r.a.onBackPressedDispatcher.onBackPressed()
                    check(!r.a.pendingOpening() && r.a.finder === finder && r.a.finding)
                    check(r.a.query == "ORCHID505" && r.a.searchTotal == 2)
                    check(r.a.libraryState.reading === book)
                    r.a.closeSearch()
                }
            }
            r.step("The pending ZIM selection survives an Activity recreation over EPUB") {
                // Pause only the QA library queue so the lookup cannot finish before recreation.
                val dispatcher = library.javaClass.getDeclaredField("dispatcher").run {
                    isAccessible = true
                    get(library) as ExecutorCoroutineDispatcher
                }
                val entered = CountDownLatch(1)
                val resume = CountDownLatch(1)
                dispatcher.executor.execute {
                    entered.countDown()
                    resume.await(30, TimeUnit.SECONDS)
                }
                try {
                    check(entered.await(5, TimeUnit.SECONDS))
                    LifecycleAcceptance.reconfigure(r) {
                        r.a.openUri(uri, "application/x-zim")
                        check(r.a.pendingOpening())
                        r.a.recreate()
                    }
                    check(r.state { r.a.libraryState.reading === book && r.a.pendingOpening() })
                } finally {
                    resume.countDown()
                }
                page(home)
                released(book)
            }
            val zim = requireNotNull(r.a.libraryState.reading)
            r.step("Recreate ZIM at a nonzero offset and keep its article history") {
                val old = session()
                r.ui { old.follow(Uri.parse(old.view.url).buildUpon().path("/alias").clearQuery().build()) }
                page(article)
                r.ui { session().view.scrollTo(0, 360) }
                r.until { r.state { session().view.scrollY == 360 } }
                LifecycleAcceptance.reconfigure(r) {
                    r.a.savePosition()
                    r.a.recreate()
                }
                page(article)
                r.until { r.state { session().view.scrollY == 360 } }
                check(r.state {
                    session() !== old && r.a.libraryState.reading === zim && r.a.canMoveInDocument(-1)
                })
                r.ui { r.a.moveInDocument(-1) }
                page(home)
                r.ui { r.a.moveInDocument(1) }
                page(article)
                r.until { r.state { session().view.scrollY == 360 } }
            }
            r.step("Switch to PDF while ZIM title search is pending and release the archive") {
                val pdf = Uri.fromFile(r.pdfFixture("reader.pdf"))
                r.ui {
                    session().showTitles("Caf")
                    check(session().titleSearch != null)
                    r.a.openUri(pdf, "application/pdf")
                }
                r.until { r.state { r.a.ready && r.a.readerSession is PdfReaderSession } }
                released(zim)
                check(r.state { r.a.page == null && r.a.prompt == null })
            }
            r.step("Reopen ZIM from PDF at the saved article and offset") {
                val pdf = requireNotNull(r.a.libraryState.reading)
                r.ui { r.a.openUri(uri, "application/x-zim") }
                page(article)
                r.until { r.state { session().view.scrollY == 360 } }
                released(pdf)
                check(r.state { r.a.libraryState.reading !== zim && session().titleSearch == null })
            }
        } finally {
            r.ui {
                r.a.closeReader()
                r.a.libraryState.clearReading()
            }
            runBlocking {
                library.removeHistory(uri.toString())
                library.clearProgress(uri.toString())
            }
            check(r.a.prefs.edit().putString("last", previous).commit())
            check(archive.delete())
            r.ui { r.a.finish() }
        }
    }
}
