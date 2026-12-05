package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.ComicTest
import app.reader404.formats.BookContent
import app.reader404.formats.EbookTest
import app.reader404.formats.OcrTest
import app.reader404.reader.DocumentLoader
import app.reader404.reader.SourceLoadState

import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class ReadingLifecycleComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app
        get() = compose.activity

    private class Engine : PdfReaderTest.FakePdf() {
        val closes = AtomicInteger()

        override fun close() {
            closes.incrementAndGet()
            super.close()
        }
    }

    private fun await(condition: () -> Boolean) {
        compose.waitUntil(15000) {
            var result = false
            compose.runOnIdle { result = condition() }
            result
        }
    }

    private fun openPdf(): Pair<Engine, AtomicInteger> {
        val engine = Engine()
        val opens = AtomicInteger()
        compose.runOnIdle {
            app.pdfFactory = DocumentLoader.PdfFactory { _, _ ->
                opens.incrementAndGet()
                engine
            }
            val file = File(app.filesDir, "retained.pdf").apply { writeText("%PDF-1.7 fixture") }
            app.openUri(Uri.fromFile(file), "application/pdf")
        }
        await { app.ready && app.readerSession is PdfReaderSession }
        return engine to opens
    }

    @Test
    fun recreatingPdfReusesTheEngineAndTemporaryContainerAtTheSavedPosition() {
        val (engine, opens) = openPdf()
        val owner = app.libraryState.reading!!
        val cache = owner.prepared.cache!!
        val originalActivity = app
        val router = app.server
        compose.runOnIdle {
            val pdf = app.readerSession as PdfReaderSession
            pdf.go(2)
            pdf.canvas.go(2, .2f)
            app.savePosition()
        }
        compose.activityRule.scenario.recreate()
        await { app.ready && app.readerSession is PdfReaderSession }
        compose.runOnIdle {
            assertNotSame(originalActivity, app)
            assertSame(router, app.server)
            assertSame(owner, app.libraryState.reading)
            assertSame(engine, (app.readerSession as PdfReaderSession).engine)
            assertEquals(1, opens.get())
            assertEquals(0, engine.closes.get())
            assertTrue(cache.isFile)
            assertEquals(2, (app.readerSession as PdfReaderSession).canvas.currentPage())
            assertTrue(app.canMoveInDocument(-1))
            app.moveInDocument(-1)
            assertEquals(0, (app.readerSession as PdfReaderSession).canvas.currentPage())
        }
    }

    @Test
    fun finishingWaitsForTheUiFenceAndClosesTheEngineOnlyOnce() {
        val (engine, _) = openPdf()
        val cache = app.libraryState.reading!!.prepared.cache!!
        compose.activityRule.scenario.close()
        val until = System.currentTimeMillis() + 10000
        while ((!engine.closed || cache.exists()) && System.currentTimeMillis() < until) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue(engine.closed)
        assertFalse(cache.exists())
        assertEquals(1, engine.closes.get())
    }

    @Test
    fun recreatingABookKeepsItsContainerAndNavigationWithANewWebView() {
        compose.runOnIdle {
            app.openUri(Uri.fromFile(EbookTest.fixture("reader3.epub")), "application/epub+zip")
        }
        await { app.readerSession is BookReaderSession }
        val original = app.readerSession as BookReaderSession
        val firstPath = app.current!!.chmPath
        compose.runOnIdle {
            original.intercept(Uri.parse(original.view.url))
            original.view.webViewClient.onPageFinished(original.view, original.view.url)
            original.open(BookContent.Target(original.book.chapters[1], ""), "")
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
        }
        await { app.current!!.chmPath != firstPath && !original.chapterPending }
        compose.runOnIdle {
            original.view.webViewClient.onPageFinished(original.view, original.view.url)
            assertNotEquals(firstPath, app.current!!.chmPath)
            app.current!!.bookAnchor = "3"
            app.current!!.bookOffset = .4f
            app.savePosition()
        }
        val owner = app.libraryState.reading
        compose.activityRule.scenario.recreate()
        await { app.readerSession is BookReaderSession }
        val replacement = app.readerSession as BookReaderSession
        compose.runOnIdle {
            replacement.intercept(Uri.parse(replacement.view.url))
            replacement.view.webViewClient.onPageFinished(replacement.view, replacement.view.url)
            assertSame(owner, app.libraryState.reading)
            assertSame(original.book, replacement.book)
            assertNotSame(original.view, replacement.view)
            assertEquals("3", app.current!!.bookAnchor)
            assertEquals(.4f, app.current!!.bookOffset, .001f)
            assertTrue(replacement.book.source(app.current!!.chmPath).isNotEmpty())
            assertTrue(app.canMoveInDocument(-1))
            app.moveInDocument(-1)
            assertEquals(firstPath, app.current!!.chmPath)
        }
    }

    @Test
    fun recreatingComicKeepsItsArchiveUsableAndTheSelectedPage() {
        compose.runOnIdle {
            app.openUri(
                Uri.fromFile(ComicTest.fixture("reader5.cbr")),
                "application/vnd.comicbook-rar",
            )
        }
        await { app.ready && app.readerSession is ImageReaderSession }
        val original = app.readerSession as ImageReaderSession
        compose.runOnIdle {
            original.active(false)
            requireNotNull(ReaderToolEntry.find(original.tools(), 1)).activate()
            original.canvas.go(2)
            app.savePosition()
        }
        val archive = original.comic!!
        compose.activityRule.scenario.recreate()
        await { app.ready && app.readerSession is ImageReaderSession }
        val replacement = app.readerSession as ImageReaderSession
        compose.runOnIdle {
            replacement.active(false)
            assertSame(archive, replacement.comic)
            assertFalse(archive.canceled)
            assertEquals(2, replacement.canvas.currentPage())
        }
        assertTrue(File(archive.extract(0).path!!).isFile)
    }

    @Test
    fun ocrContinuesAcrossRecreationAndTheNewUiCanCancelTheSameTask() {
        val fixture = OcrTest().apply { context = RuntimeEnvironment.getApplication() }
        val harness = fixture.Harness("retained-ocr-${System.nanoTime()}").apply { pauseCall = 2 }
        compose.runOnIdle {
            app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> harness.engine }
            val file =
                File(app.filesDir, "retained-ocr.pdf").apply { writeText("%PDF-1.7 fixture") }
            app.openUri(Uri.fromFile(file), "application/pdf")
        }
        await { app.ready && app.readerSession is PdfReaderSession }
        compose.runOnIdle { (app.readerSession as PdfReaderSession).beginOcr(0, 3, false) }
        await {
            harness.paused.count == 0L && (app.readerSession as PdfReaderSession).ocr.progress == 25
        }
        val owner = app.libraryState.reading!!.ocr
        compose.activityRule.scenario.recreate()
        await {
            app.ready &&
                app.readerSession is PdfReaderSession &&
                (app.readerSession as PdfReaderSession).ocr.cancellable
        }
        compose.runOnIdle {
            assertSame(owner, app.libraryState.reading!!.ocr)
            assertTrue(harness.engine.busy())
            assertEquals(2, harness.calls.get())
            assertNotNull(harness.engine.layer(0))
        }
        compose.onNodeWithTag("ocr-status").assertIsDisplayed()
        compose.onNodeWithTag("ocr-cancel").performClick()
        await {
            !harness.engine.busy() && (app.readerSession as PdfReaderSession).ocr.progress == null
        }
        compose
            .onNodeWithTag("ocr-status")
            .assertTextContains(app.getString(R.string.ocr_cancelled), substring = true)
        compose.runOnIdle {
            assertNotNull(harness.engine.layer(0))
            assertNull(harness.engine.layer(1))
        }
    }

    @Test
    fun sourcePayloadSurvivesRecreationAndOnlyTheWebViewIsReplaced() {
        compose.runOnIdle {
            val file =
                File(app.filesDir, "retained-source.json").apply {
                    writeText("{\"message\": \"404 remains readable\"}")
                }
            app.openUri(Uri.fromFile(file), "application/json")
        }
        await { app.standalone && app.code != null }
        val original = app.code!!
        val source = app.libraryState.source
        val loaded = source.changes.value as SourceLoadState.Available
        compose.runOnIdle {
            original.webViewClient.shouldInterceptRequest(
                original,
                MarkdownActivityTest.request(SourceViewClient.DOCUMENT_URL, true),
            )
            original.webViewClient.onPageFinished(original, original.url)
            app.savePosition()
        }
        compose.activityRule.scenario.recreate()
        await { app.standalone && app.code != null }
        compose.runOnIdle {
            assertSame(source, app.libraryState.source)
            assertSame(loaded.payload, (source.changes.value as SourceLoadState.Available).payload)
            assertNotSame(original, app.code)
            val replacement = app.code!!
            replacement.webViewClient.shouldInterceptRequest(
                replacement,
                MarkdownActivityTest.request(SourceViewClient.DOCUMENT_URL, true),
            )
            replacement.webViewClient.onPageFinished(replacement, replacement.url)
            assertTrue(app.sourceReady)
            assertTrue(app.ready)
            assertTrue(app.sourceText.contains("404 remains readable"))
        }
    }

    @Test
    fun fullBookSearchKeepsItsQueryResultsAndOpenDialogAcrossRecreation() {
        val file = File(app.filesDir, "retained-search.epub")
        java.nio.file.Files.copy(
            EbookTest.fixture("reader3.epub").toPath(),
            file.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
        )
        compose.runOnIdle { app.openUri(Uri.fromFile(file), "application/epub+zip") }
        await { app.readerSession is BookReaderSession }
        compose.runOnIdle {
            val reader = app.readerSession as BookReaderSession
            reader.searchDialog()
            reader.searchQuery("ORCHID505")
        }
        await {
            !(app.readerSession as BookReaderSession).indexing &&
                (app.readerSession as BookReaderSession).results.size == 2
        }
        val search = app.libraryState.reading!!.bookSearch
        val old = app.readerSession
        compose.activityRule.scenario.recreate()
        await { app.readerSession is BookReaderSession && app.readerSession !== old }
        compose
            .onNodeWithTag("book-search-query")
            .assertTextEquals(app.s(R.string.chm_search_book), "ORCHID505")
        compose.runOnIdle {
            val reader = app.readerSession as BookReaderSession
            assertSame(search, reader.searchModel)
            assertEquals(2, reader.results.size)
            assertTrue(reader.dialog is BookDialog.Search)
        }
    }
}
