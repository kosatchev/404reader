package app.reader404.library

import android.content.Context
import android.net.Uri
import app.reader404.storage.DocRef
import app.reader404.storage.StorageAccess
import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class DocumentPreviewsTest {
    private lateinit var context: Context
    private lateinit var repository: LibraryRepository
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        repository = LibraryRepository(LibraryStore(context))
        File(context.cacheDir, "document-previews").deleteRecursively()
    }
    @After fun teardown() = runBlocking { repository.close(); repository.awaitClosed() }

    @Test fun realEpubPreviewIsBoundedDoesNotModifyTheSourceOrCreateReadingProgress() = runBlocking {
        val folder = File(context.filesDir, "originals").apply { mkdirs() }
        val source = File(folder, "book.epub").apply { writeBytes(File("../testdata/books/reader3.epub").readBytes()) }
        val bytes = source.readBytes()
        val ref = DocRef(Uri.fromFile(source).toString()).apply { name = source.name }
        val previews = DocumentPreviews(context, StorageAccess(context), repository, CompletableDeferred(Unit))
        val item = previews.load(DocumentSnapshot.capture(ref), ListCoverMode.SMALL)
        assertEquals("book.epub", item.name)
        assertEquals("EPUB Контроль", item.preview.title)
        assertEquals("Иван Читатель", item.preview.author)
        assertEquals(2, item.preview.chapters.size)
        assertNotNull(item.preview.bitmap)
        assertTrue(item.preview.bitmap!!.width <= 160 && item.preview.bitmap.height <= 224)
        assertArrayEquals(bytes, source.readBytes())
        assertEquals(listOf("book.epub"), folder.listFiles()!!.map { it.name })
        assertNull(repository.document(ref.id()))
        assertNull(item.progress())
        assertTrue(File(context.cacheDir, "document-previews").listFiles()!!.isNotEmpty())
        val second = previews.load(DocumentSnapshot.capture(ref), ListCoverMode.LARGE)
        assertSame(item.preview.bitmap, second.preview.bitmap)
    }

    @Test fun disabledCoversAndUnsupportedMediaNeverOpenTheDocument() = runBlocking {
        val storage = object : StorageAccess(context) {
            override fun open(uri: Uri): InputStream = error("The list must not decode this file")
        }
        val previews = DocumentPreviews(context, storage, repository, CompletableDeferred(Unit))
        for ((name, mode) in listOf("book.epub" to ListCoverMode.NONE, "video.mp4" to ListCoverMode.LARGE,
            "picture.jpg" to ListCoverMode.SMALL, "source.json" to ListCoverMode.LARGE)) {
            val ref = DocRef("content://previews/$name").apply { this.name = name }
            val item = previews.load(DocumentSnapshot.capture(ref), mode)
            assertEquals(name, item.name)
            assertNull(item.preview.bitmap)
        }
        assertFalse(File(context.cacheDir, "document-previews").exists())
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun realComicCoversReleaseTheirDecoderAndDoNotCreateReadingProgress() = runBlocking {
        val previews = DocumentPreviews(context, StorageAccess(context), repository, CompletableDeferred(Unit))
        for (name in listOf("reader.cbz", "reader4.cbr", "reader5.cbr", "solid4.cbr", "solid5.cbr")) {
            val source = File(context.filesDir, name).apply { writeBytes(File("../testdata/comics/$name").readBytes()) }
            val bytes = source.readBytes()
            val ref = DocRef(Uri.fromFile(source).toString()).apply { this.name = name }
            val item = previews.load(DocumentSnapshot.capture(ref), ListCoverMode.SMALL)
            assertEquals(name, item.name)
            assertEquals(3, item.preview.pages)
            assertNotNull(item.preview.bitmap)
            assertTrue(item.preview.bitmap!!.width in 1..160 && item.preview.bitmap.height in 1..224)
            assertNull(item.progress())
            assertNull(repository.document(ref.id()))
            assertArrayEquals(bytes, source.readBytes())
            assertTrue(context.cacheDir.listFiles()!!.none { it.name.startsWith("comic-") || it.name.startsWith("list-preview-") })
        }
    }

    @Test fun aTemporaryReadFailureDoesNotPoisonTheCoverCache() = runBlocking {
        var reads = 0
        val bytes = File("../testdata/books/reader3.epub").readBytes()
        val storage = object : StorageAccess(context) {
            override fun open(uri: Uri): InputStream {
                if (++reads == 1) throw java.io.IOException("Temporarily unavailable")
                return bytes.inputStream()
            }
        }
        val previews = DocumentPreviews(context, storage, repository, CompletableDeferred(Unit))
        val ref = DocRef("content://previews/retry").apply { name = "book.epub" }
        assertNull(previews.load(DocumentSnapshot.capture(ref), ListCoverMode.SMALL).preview.bitmap)
        assertFalse(File(context.cacheDir, "document-previews").exists())
        val restored = previews.load(DocumentSnapshot.capture(ref), ListCoverMode.SMALL)
        assertEquals("EPUB Контроль", restored.preview.title)
        assertNotNull(restored.preview.bitmap)
        assertEquals(2, reads)
    }

    @Test fun cancellingAnOffscreenRowClosesItsStreamAndReleasesThePreviewQueue() = runBlocking {
        val entered = CountDownLatch(1)
        var closed = false
        val storage = object : StorageAccess(context) {
            override fun open(uri: Uri) = object : InputStream() {
                override fun read(): Int { entered.countDown(); Thread.sleep(30000); return -1 }
                override fun close() { closed = true }
            }
        }
        val previews = DocumentPreviews(context, storage, repository, CompletableDeferred(Unit))
        val ref = DocRef("content://previews/slow").apply { name = "book.epub" }
        val task = launch { previews.load(DocumentSnapshot.capture(ref), ListCoverMode.SMALL) }
        withContext(Dispatchers.IO) { assertTrue(entered.await(5, TimeUnit.SECONDS)) }
        withTimeout(5000) { task.cancelAndJoin() }
        assertTrue(closed)
        assertTrue(context.cacheDir.listFiles()!!.none { it.name.startsWith("list-preview-") })
        val none = withTimeout(5000) { previews.load(DocumentSnapshot.capture(ref), ListCoverMode.NONE) }
        assertNull(none.preview.bitmap)
    }

    @Test fun progressUsesTheSavedDocumentSummaryInsteadOfGuessingFromAChapter() {
        val ref = DocRef("file:///book.epub").apply { chmPath = "/two"; bookProgress = .5f }
        val preview = DocumentPreviews.Preview(chapters = listOf("/one" to 100L, "/two" to 300L))
        fun item() = DocumentPreviews.Item("book.epub", "EPUB", DocumentSnapshot.capture(ref), preview)
        assertNull(item().progress())
        ref.overallProgress = .625f
        assertEquals(.625f, item().progress()!!, .0001f)
        val restored = PortablePosition.read(PortablePosition.write(ref), DocRef(ref.uri))
        assertEquals(.625f, restored.overallProgress, .0001f)
        val old = PortablePosition.write(ref).apply { remove("overallFraction") }
        assertEquals(-1f, PortablePosition.read(old, ref).overallProgress, 0f)
        ref.readingPositionKnown = false
        assertNull(item().progress())
        ref.clearProgress()
        assertEquals(0f, item().progress()!!, 0f)
    }
}
