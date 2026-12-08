package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.reader.DocumentLoader
import app.reader404.reader.OpeningState
import app.reader404.storage.DocRef
import android.net.Uri
import android.os.Looper
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [ActivityTest.Workers::class])
internal class ProgressResetActivityTest {
    @get:Rule val readerUi = ReaderUiRule()
    private lateinit var activity: org.robolectric.android.controller.ActivityController<MainActivity>
    private val app get() = activity.get()
    private val releases = mutableListOf<CountDownLatch>()

    private class Engine : PdfReaderTest.FakePdf() {
        val closes = AtomicInteger()
        override fun close() { closes.incrementAndGet(); super.close() }
    }
    @Before fun start() { activity = Robolectric.buildActivity(MainActivity::class.java).setup() }
    @After fun stop() {
        releases.forEach { it.countDown() }
        activity.pause().stop().destroy()
    }
    private fun release() = CountDownLatch(1).also(releases::add)
    private fun await(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 12000
        while (System.currentTimeMillis() < until) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        }
        fail("Progress reset did not settle")
    }
    private fun waitUninterruptibly(latch: CountDownLatch) {
        while (true) try {
            if (latch.await(5, TimeUnit.SECONDS)) return
        } catch (_: InterruptedException) {}
    }
    private fun savedPdf(name: String): DocRef {
        val file = File(app.filesDir, name).apply { writeText("%PDF-1.7 fixture") }
        return DocRef(Uri.fromFile(file).toString()).apply {
            this.name = name; pdfPage = 2; pdfZoom = 2f; pageZoomMode = "width2"
            app.store.save(this)
        }
    }
    private fun blockLibrary(): CountDownLatch {
        val entered = CountDownLatch(1)
        val release = release()
        val dispatcher = ReflectionHelpers.getField<ExecutorCoroutineDispatcher>(app.libraryState.library, "dispatcher")
        dispatcher.executor.execute { entered.countDown(); waitUninterruptibly(release) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        return release
    }

    @Test fun clearingAllProgressReopensThePendingPdfAtTheBeginningAndClosesItsOldEngine() {
        val ref = savedPdf("pending-reset.pdf")
        app.store.places.addPage(ref, 2)
        val entered = CountDownLatch(1)
        val release = release()
        val stale = Engine()
        val fresh = Engine()
        val calls = AtomicInteger()
        app.pdfFactory = DocumentLoader.PdfFactory { _, _ ->
            if (calls.incrementAndGet() == 1) {
                entered.countDown(); waitUninterruptibly(release); stale
            } else fresh
        }
        app.openUri(Uri.parse(ref.uri), "application/pdf")
        await { entered.count == 0L }
        app.openAux("settings")
        app.resetProgress(true)
        await { app.ready && app.readerSession is PdfReaderSession }
        readerUi.libraryBarrier(app)
        assertSame(fresh, (app.readerSession as PdfReaderSession).engine)
        assertEquals(0, (app.readerSession as PdfReaderSession).canvas.currentPage())
        assertEquals(0, app.current!!.pdfPage)
        assertEquals(0, app.store.get(ref.id())!!.pdfPage)
        assertEquals(2f, app.current!!.pdfZoom, 0f)
        assertEquals("width2", app.current!!.pageZoomMode)
        assertEquals(listOf(2), app.store.places.pages(ref))
        release.countDown()
        await { stale.closes.get() == 1 }
        assertEquals(0, fresh.closes.get())
    }

    @Test fun resettingTheCurrentBookDoesNotCancelOpeningADifferentBookOrClearItsProgress() {
        val first = savedPdf("first.pdf")
        val next = savedPdf("next.pdf")
        app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> Engine() }
        app.openUri(Uri.parse(first.uri), "application/pdf")
        await { app.ready && app.readerSession is PdfReaderSession }
        val entered = CountDownLatch(1)
        val release = release()
        val calls = AtomicInteger()
        app.pdfFactory = DocumentLoader.PdfFactory { _, _ ->
            calls.incrementAndGet(); entered.countDown(); waitUninterruptibly(release); Engine()
        }
        app.openUri(Uri.parse(next.uri), "application/pdf")
        await { entered.count == 0L }
        app.openAux("settings")
        app.resetProgress(false)
        await { app.store.get(first.id())!!.pdfPage == 0 }
        await { app.settingsReload }
        app.leaveAux()
        assertTrue(app.libraryState.opening.changes.value is OpeningState.Loading)
        release.countDown()
        await { app.ready && app.current!!.id() == next.id() }
        assertEquals(1, calls.get())
        assertEquals(2, app.current!!.pdfPage)
        readerUi.libraryBarrier(app)
        assertEquals(0, app.store.get(first.id())!!.pdfPage)
        assertEquals(2, app.store.get(next.id())!!.pdfPage)
    }

    @Test fun clearingProgressAlsoReplacesAPositionLookupThatHasNotReachedPreparation() {
        val ref = savedPdf("lookup-reset.pdf")
        val release = blockLibrary()
        app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> Engine() }
        app.openUri(Uri.parse(ref.uri), "application/pdf")
        assertTrue(app.libraryState.opening.changes.value is OpeningState.Idle)
        app.resetProgress(true)
        release.countDown()
        await { app.ready && app.readerSession is PdfReaderSession }
        readerUi.libraryBarrier(app)
        assertEquals(ref.id(), app.current!!.id())
        assertEquals(0, app.current!!.pdfPage)
        assertEquals(0, app.store.get(ref.id())!!.pdfPage)
        assertEquals(2f, app.current!!.pdfZoom, 0f)
    }

    @Test fun cancellingTheReplacementOpenDuringTheResetDoesNotRestartItLater() {
        val ref = savedPdf("cancel-reset.pdf")
        val entered = CountDownLatch(1)
        val release = release()
        val calls = AtomicInteger()
        val engine = Engine()
        app.pdfFactory = DocumentLoader.PdfFactory { _, _ ->
            calls.incrementAndGet(); entered.countDown(); waitUninterruptibly(release); engine
        }
        app.openUri(Uri.parse(ref.uri), "application/pdf")
        await { entered.count == 0L }
        val database = blockLibrary()
        app.resetProgress(true)
        app.onBackPressedDispatcher.onBackPressed()
        assertTrue(app.libraryState.opening.changes.value is OpeningState.Idle)
        database.countDown(); release.countDown()
        await { engine.closes.get() == 1 && app.store.get(ref.id())!!.pdfPage == 0 }
        assertTrue(app.libraryState.opening.changes.value is OpeningState.Idle)
        assertFalse(app.loading)
        assertNull(app.current)
        assertEquals(1, calls.get())
    }

    @Test fun requestingACurrentDocumentResetWithoutADocumentDoesNotClearTheWholeLibrary() {
        val ref = savedPdf("keep.pdf")
        app.resetProgress(false)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        readerUi.libraryBarrier(app)
        assertEquals(2, app.store.get(ref.id())!!.pdfPage)
    }

    @Test fun clearingBooksKeepsAnOpaqueMediaUriUsingItsStoredTypeWhileMetadataIsLoading() {
        val uri = Uri.parse("content://test.documents/document/opaque-id")
        val ref = DocRef(uri.toString()).apply { name = "clip.mp4"; videoPosition = 8000 }
        app.store.save(ref)
        val entered = CountDownLatch(1)
        val release = release()
        val queries = AtomicInteger()
        val provider = object : android.content.ContentProvider() {
            override fun onCreate() = true
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): android.database.Cursor {
                if (queries.incrementAndGet() > 1) {
                    entered.countDown(); waitUninterruptibly(release)
                }
                return android.database.MatrixCursor(arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)).apply {
                    addRow(arrayOf("clip.mp4"))
                }
            }
            override fun getType(uri: Uri) = "video/mp4"
            override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = error("read only")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = error("read only")
            override fun update(uri: Uri, values: android.content.ContentValues?, selection: String?,
                selectionArgs: Array<out String>?) = error("read only")
        }
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("test.documents", provider)
        app.openUri(uri, null)
        await { entered.count == 0L }
        val pending = app.libraryState.opening.changes.value as OpeningState.Loading
        app.resetProgress(true)
        assertEquals(pending.token, (app.libraryState.opening.changes.value as OpeningState.Loading).token)
        app.libraryState.opening.cancel()
        release.countDown()
        readerUi.libraryBarrier(app)
        assertEquals(8000L, app.store.get(ref.id())!!.videoPosition)
    }

    @Test fun cancellingAnotherBookAfterResetRestoresTheClearedCurrentDocument() {
        val first = savedPdf("restore-first.pdf")
        val next = savedPdf("cancel-next.pdf")
        app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> Engine() }
        app.openUri(Uri.parse(first.uri), "application/pdf")
        await { app.ready && app.readerSession is PdfReaderSession }
        val entered = CountDownLatch(1)
        val release = release()
        val stale = Engine()
        app.pdfFactory = DocumentLoader.PdfFactory { _, _ ->
            entered.countDown(); waitUninterruptibly(release); stale
        }
        app.openUri(Uri.parse(next.uri), "application/pdf")
        await { entered.count == 0L }
        app.resetProgress(false)
        await { app.store.get(first.id())!!.pdfPage == 0 }
        readerUi.libraryBarrier(app)
        val fresh = Engine()
        app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> fresh }
        app.onBackPressedDispatcher.onBackPressed()
        await { app.ready && app.readerSession is PdfReaderSession }
        assertEquals(first.id(), app.current!!.id())
        assertEquals(0, app.current!!.pdfPage)
        assertSame(fresh, (app.readerSession as PdfReaderSession).engine)
        release.countDown()
        await { stale.closes.get() == 1 }
    }
}
