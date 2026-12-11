package app.reader404.reader

import app.reader404.library.DocumentSnapshot
import app.reader404.formats.ComicArchive
import app.reader404.storage.DocRef
import app.reader404.storage.StorageAccess
import android.net.Uri
import app.reader404.ui.PdfReaderTest

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class ReadingDocumentTest {
    private class Engine : PdfReaderTest.FakePdf() {
        val closes = AtomicInteger()
        var closeThread = ""
        var failure = false

        override fun close() {
            closeThread = Thread.currentThread().name
            closes.incrementAndGet()
            if (failure) throw IllegalStateException("close failed")
            super.close()
        }
    }

    private fun prepared(engine: Engine, cache: File? = null) =
        DocumentLoader.Prepared(
            DocRef("file:///retained.pdf"),
            false,
            false,
            false,
            cache,
            engine,
            null,
        )

    @Test
    fun recreationCanReplaceTheUiWhileKeepingOneEngineAndAnIndependentPosition() = runBlocking {
        val engine = Engine()
        val document =
            ReadingDocument(
                prepared(engine),
                this,
                DocumentLocations().attach(DocumentSnapshot.capture(DocRef("file:///retained.pdf"))),
            )
        val first = document.attach()
        first.ref.pdfPage = 3
        document.remember(DocumentSnapshot.capture(first.ref))
        first.close()
        val second = document.attach()
        assertSame(engine, second.prepared.pdf)
        assertEquals(3, second.ref.pdfPage)
        second.ref.pdfPage = 1
        assertEquals(3, first.ref.pdfPage)
        assertEquals(0, engine.closes.get())
        second.close()
        document.close()
        withTimeout(5000) { document.awaitClosed() }
        assertEquals(1, engine.closes.get())
    }

    @Test
    fun retiringWaitsForEveryRendererFenceAndRepeatedCloseReleasesOnlyOnce() = runBlocking {
        val engine = Engine()
        val document =
            ReadingDocument(
                prepared(engine),
                this,
                DocumentLocations().attach(DocumentSnapshot.capture(DocRef("file:///retained.pdf"))),
            )
        val outgoing = document.attach()
        val incoming = document.attach()
        document.close()
        document.close()
        incoming.close()
        incoming.close()
        assertEquals(0, engine.closes.get())
        assertThrows(IllegalStateException::class.java) { document.attach() }
        outgoing.close()
        withTimeout(5000) { document.awaitClosed() }
        assertEquals(1, engine.closes.get())
        assertNotEquals(Thread.currentThread().name, engine.closeThread)
    }

    @Test
    fun failedEngineCloseStillDeletesItsTemporaryFileAndCompletesTheOwner() = runBlocking {
        val file = File.createTempFile("reader-resource-", ".pdf")
        val engine = Engine().apply { failure = true }
        val document =
            ReadingDocument(
                prepared(engine, file),
                this,
                DocumentLocations().attach(DocumentSnapshot.capture(DocRef("file:///retained.pdf"))),
            )
        document.close()
        try {
            withTimeout(5000) { document.awaitClosed() }
            fail("The close failure must be observable")
        } catch (expected: IllegalStateException) {
            assertEquals("close failed", expected.message)
        }
        assertFalse(file.exists())
        document.close()
        assertEquals(1, engine.closes.get())
    }

    @Test
    fun aRetainedComicKeepsItsDecoderUntilEveryUiLeaseIsReleased() = runBlocking {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val original = File("../testdata/comics/solid5.cbr")
        val storage = object : StorageAccess(context) {
            override fun open(uri: Uri) = original.inputStream()
        }
        val ref = DocRef("content://retained-comic/solid5.cbr")
        val comic = ComicArchive.open(context, storage, Uri.parse(ref.uri))
        val prepared = DocumentLoader.Prepared(ref, false, false, false, null, null, null, image = true, comic = comic)
        val document = ReadingDocument(prepared, this, DocumentLocations().attach(DocumentSnapshot.capture(ref)))
        val first = document.attach()
        first.ref.pdfPage = 2
        document.remember(DocumentSnapshot.capture(first.ref))
        val second = document.attach()
        assertEquals(2, second.ref.pdfPage)
        assertSame(comic, second.prepared.comic)
        document.close()
        second.close()
        assertTrue(comic.source.exists())
        assertTrue(comic.directory.exists())
        assertArrayEquals(File("../testdata/comics/${comic.pages[2].name}").readBytes(),
            File(comic.extract(2).path!!).readBytes())
        first.close()
        withTimeout(5000) { document.awaitClosed() }
        assertFalse(comic.source.exists())
        assertFalse(comic.directory.exists())
        assertTrue(original.exists())
    }
}
