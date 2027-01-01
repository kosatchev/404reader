package app.reader404.reader

import app.reader404.R
import app.reader404.library.DocumentSnapshot
import app.reader404.storage.DocRef
import app.reader404.storage.StorageAccess
import app.reader404.ui.PdfReaderTest

import android.net.Uri
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class SourceLoadingTest {
    private class Storage(var bytes: ByteArray) :
        StorageAccess(RuntimeEnvironment.getApplication()) {
        val opens = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        var block = false

        override fun open(uri: Uri): java.io.InputStream {
            opens.incrementAndGet()
            if (block) {
                started.countDown()
                while (true) {
                    try {
                        if (release.await(5, TimeUnit.SECONDS)) break
                    } catch (_: InterruptedException) {}
                }
            }
            return ByteArrayInputStream(bytes)
        }
    }

    private fun request(ref: DocRef = DocRef("file:///source.json")) =
        SourceRequest(DocumentSnapshot.capture(ref), AppPalette.forMode(false), false, WebAccess())

    private suspend fun await(condition: () -> Boolean) {
        withTimeout(10000) { while (!condition()) delay(5) }
    }

    @Test
    fun repeatedUiAttachmentReusesThePayloadButAChangedPaletteRendersAgain() = runBlocking {
        val storage = Storage("{\"message\": \"Москва, ёжик <script>\"}".toByteArray())
        val source = SourceLoading(this, SourceRenderer(storage))
        try {
            val first = source.select(request(), null)
            await { source.changes.value is SourceLoadState.Available }
            val payload = (source.changes.value as SourceLoadState.Available).payload
            assertTrue(payload.html.contains("&lt;script&gt;"))
            val moved = DocRef("file:///source.json").apply { codeY = 800f }
            assertEquals(first, source.select(request(moved), null))
            assertSame(payload, (source.changes.value as SourceLoadState.Available).payload)
            assertEquals(1, storage.opens.get())
            source.select(request(moved).copy(palette = AppPalette.forMode(true)), null)
            await {
                (source.changes.value as? SourceLoadState.Available)?.token != first &&
                    source.changes.value is SourceLoadState.Available
            }
            assertEquals(2, storage.opens.get())
        } finally {
            source.close()
            source.awaitClosed()
        }
    }

    @Test
    fun cancelledUninterruptibleReadKeepsItsDocumentAliveUntilTheReadReallyEnds() = runBlocking {
        val storage = Storage("[404]".toByteArray()).apply { block = true }
        val engine = PdfReaderTest.FakePdf()
        val document =
            ReadingDocument(
                DocumentLoader.Prepared(
                    DocRef("file:///source.json"),
                    true,
                    false,
                    false,
                    null,
                    engine,
                    null,
                ),
                this,
                DocumentLocations().attach(DocumentSnapshot.capture(DocRef("file:///source.json"))),
            )
        val source = SourceLoading(this, SourceRenderer(storage))
        try {
            source.select(request(), document)
            await { storage.started.count == 0L }
            document.close()
            source.cancel()
            assertFalse(engine.closed)
            storage.release.countDown()
            source.awaitClosed()
            withTimeout(5000) { document.awaitClosed() }
            assertTrue(engine.closed)
            assertTrue(source.changes.value is SourceLoadState.Idle)
        } finally {
            storage.release.countDown()
            source.close()
            source.awaitClosed()
            document.close()
            document.awaitClosed()
        }
    }

    @Test
    fun declaredCp1251AndLargePlainCodeKeepLiteralTextWithoutExecutingMarkup() = runBlocking {
        val storage =
            Storage(
                "<meta charset='windows-1251'>Москва, ёжик <script>"
                    .toByteArray(charset("Windows-1251"))
            )
        val source = SourceLoading(this, SourceRenderer(storage))
        try {
            source.select(request(), null)
            await { source.changes.value is SourceLoadState.Available }
            assertEquals(
                "<meta charset='windows-1251'>Москва, ёжик <script>",
                (source.changes.value as SourceLoadState.Available).payload.text,
            )
            source.cancel()
            storage.bytes = "404\n".repeat(4500).toByteArray()
            source.select(request(), null)
            await { source.changes.value is SourceLoadState.Available }
            assertTrue((source.changes.value as SourceLoadState.Available).payload.plain)
        } finally {
            source.close()
            source.awaitClosed()
        }
    }

    @Test
    fun disabledNetworkNeverStartsAnHttpTransfer() = runBlocking {
        val source = SourceLoading(this, SourceRenderer(Storage(ByteArray(0))))
        try {
            source.select(request(DocRef("http://127.0.0.1:9/source")), null)
            await { source.changes.value is SourceLoadState.Failed }
            assertEquals(
                R.string.source_error,
                (source.changes.value as SourceLoadState.Failed).message,
            )
        } finally {
            source.close()
            source.awaitClosed()
        }
    }
}
