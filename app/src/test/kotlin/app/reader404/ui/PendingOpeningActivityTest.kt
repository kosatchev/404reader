package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.reader.DocumentLoader
import app.reader404.reader.OpeningState

import android.net.Uri
import android.os.Looper
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [ActivityTest.Workers::class])
internal class PendingOpeningActivityTest {
    @get:org.junit.Rule val readerUi = ReaderUiRule()

    private fun await(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 10000
        while (System.currentTimeMillis() < until) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Pending document did not settle")
    }

    @Test
    fun backCancelsOnlyThePendingDocumentAndKeepsTheCurrentFinderAndWebViewAlive() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        val app = activity.get()
        val release = CountDownLatch(1)
        val started = CountDownLatch(1)
        val engine = PdfReaderTest.FakePdf()
        try {
            val html =
                File(app.filesDir, "retained.html").apply { writeText("<p>Current document</p>") }
            app.openUri(Uri.fromFile(html), "text/html")
            await { app.page != null }
            val web = requireNotNull(app.page)
            web.webViewClient.onPageFinished(web, web.url)
            assertTrue(app.ready)
            app.startSearch(false)
            app.changeSearch("Current")
            val finder = app.finder
            val epoch = app.loadEpoch
            app.pdfFactory = DocumentLoader.PdfFactory { _, _ ->
                started.countDown()
                while (true) {
                    try {
                        if (release.await(5, TimeUnit.SECONDS)) break
                    } catch (_: InterruptedException) {}
                }
                engine
            }
            val pdf = File(app.filesDir, "pending.pdf").apply { writeText("%PDF-1.7 fixture") }
            app.openUri(Uri.fromFile(pdf), "application/pdf")
            await { started.count == 0L }
            assertEquals(epoch, app.loadEpoch)
            assertSame(finder, app.finder)
            assertSame(web, app.page)
            app.onBackPressedDispatcher.onBackPressed()
            assertTrue(app.libraryState.opening.changes.value is OpeningState.Idle)
            assertFalse(app.loading)
            assertSame(finder, app.finder)
            assertTrue(app.finding)
            assertTrue(app.ready)
            release.countDown()
            await { engine.closed }
            assertSame(web, app.page)
            assertEquals(epoch, app.loadEpoch)
            assertEquals("Current", app.query)
        } finally {
            release.countDown()
            activity.pause().stop().destroy()
        }
    }
}
