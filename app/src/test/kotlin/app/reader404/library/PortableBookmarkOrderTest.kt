package app.reader404.library

import android.content.Context
import android.net.Uri
import app.reader404.formats.EbookBook
import app.reader404.storage.DocRef
import java.io.File
import java.util.function.Function
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class PortableBookmarkOrderTest {
    private lateinit var context: Context
    private lateinit var folder: File
    private lateinit var repository: LibraryRepository

    @Before fun start() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE); context.deleteDatabase("portable-index.db")
        context.getSharedPreferences("preferences", 0).edit().clear().commit()
        folder = File(context.cacheDir, "bookmark-order-${System.nanoTime()}").apply { mkdirs() }
        repository = LibraryRepository(LibraryStore(context))
    }

    @After fun stop() = runBlocking {
        repository.close(); repository.awaitClosed()
        folder.deleteRecursively()
        Unit
    }

    @Test fun epubSpineAndSupplementBookmarksKeepTheirOrderAndNeighboursAfterTransfer() = runBlocking {
        val input = File(folder, "reader.epub")
        File("../testdata/books/reader2.epub").copyTo(input)
        EbookBook(input, input.name, "epub", Function { "" }, null).use { book ->
            val supplement = "/OPS/nav.xhtml"
            assertTrue(book.isPage(supplement)); assertEquals(-1, book.chapters.indexOf(supplement))
            val ref = DocRef(Uri.fromFile(input).toString()).apply {
                name = input.name; mime = "application/epub+zip"; chmPath = book.chapters.first()
            }
            repository.visit(DocumentSnapshot.capture(ref))
            for ((path, title) in listOf(book.chapters[0] to "First", book.chapters[1] to "Second", supplement to "Supplement")) {
                val position = ref.copy().apply { chmPath = path; bookAnchor = "0" }
                repository.addBookmark(LibraryBookmark.capture(ReadingBookmark("", position, title, "", "text", false,
                    0, book.chapters.indexOf(path), 0)))
            }
            val expected = listOf("First", "Second", "Supplement")
            assertEquals(expected, repository.bookmarkWindow(ref.id(), "", 0, 64).map { it.title })
            repository.flushPortable(); repository.close(); repository.awaitClosed()
            context.deleteDatabase(LibraryStore.DATABASE); context.deleteDatabase("portable-index.db")
            repository = LibraryRepository(LibraryStore(context))
            repository.document(DocumentSnapshot.capture(ref))
            val imported = repository.bookmarkWindow(ref.id(), "", 0, 64)
            assertEquals(expected, imported.map { it.title })
            assertEquals(-1, imported.last().sequence)
            val neighbours = repository.bookmarkNavigation(imported[1])
            assertEquals("First", neighbours.previous!!.title)
            assertEquals("Supplement", neighbours.next!!.title)
            assertEquals("Second", neighbours.current!!.title)
            assertEquals(2, neighbours.rank)
            repository.save(DocumentSnapshot.capture(ref)); repository.flushPortable()
            val marks = JSONObject(File(folder, PortableJson.NAME).readText()).getJSONObject("documents")
                .getJSONObject(ref.name).getJSONArray("bookmarks")
            assertEquals(-1, marks.getJSONObject(2).getInt("sequence"))
        }
    }
}
