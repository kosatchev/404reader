package app.reader404.reader

import app.reader404.formats.BookContent
import app.reader404.library.DocumentSnapshot
import app.reader404.storage.DocRef

import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class BookSearchTest {
    private class Book(val file: File) :
        BookContent(file, "Search test", "epub", Function { null }) {
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val reads = AtomicInteger()
        val closes = AtomicInteger()

        init {
            listOf("one.html", "two.html").forEach { path ->
                chapters.add(path)
                entries[path] = Entry(path, 64)
                labels[path] = path
            }
        }

        override fun read(path: String, limit: Int): ByteArray {
            check(!closed)
            if (reads.incrementAndGet() == 1) {
                started.countDown()
                while (true) {
                    try {
                        if (resume.await(20, TimeUnit.MILLISECONDS)) break
                    } catch (_: InterruptedException) {
                        /* Simulate a native read that cannot abort. */
                    }
                }
            }
            check(!closed)
            return "<p>ORCHID ${if (path == "one.html") "First" else "Second"}</p>".toByteArray()
        }

        override fun close() {
            closed = true
            closes.incrementAndGet()
        }
    }

    private fun book() =
        Book(
            File.createTempFile("search-owner-", ".book").apply {
                writeText(UUID.randomUUID().toString())
            }
        )

    private suspend fun await(condition: () -> Boolean) =
        withTimeout(10000) { while (!condition()) delay(10) }

    private fun document(book: Book, scope: CoroutineScope, search: BookSearch) =
        ReadingDocument(
            DocumentLoader.Prepared(
                DocRef("file:///search.epub"),
                false,
                false,
                false,
                book.file,
                null,
                book,
            ),
            scope,
            DocumentLocations().attach(DocumentSnapshot.capture(DocRef("file:///search.epub"))),
            bookSearch = search,
        )

    @Test
    fun replacingTheUiKeepsTheIndexJobQueryAndResults() = runBlocking {
        val book = book()
        val search = BookSearch(RuntimeEnvironment.getApplication(), book)
        val owner = document(book, this, search)
        val first = owner.attach()
        try {
            search.show()
            search.query("ORCHID")
            assertTrue(book.started.await(5, TimeUnit.SECONDS))
            first.close()
            val second = owner.attach()
            assertSame(search, second.bookSearch)
            assertTrue(search.changes.value.indexing && search.changes.value.visible)
            assertEquals("ORCHID", search.changes.value.query)
            book.resume.countDown()
            await { !search.changes.value.indexing && search.changes.value.results.size == 2 }
            assertEquals(2, book.reads.get())
            second.close()
        } finally {
            book.resume.countDown()
            first.close()
            owner.close()
            withTimeout(10000) { owner.awaitClosed() }
        }
        assertEquals(1, book.closes.get())
        assertFalse(book.file.exists())
    }

    @Test
    fun retiringWaitsForTheUninterruptibleReadBeforeClosingTheBookAndDeletingItsContainer() =
        runBlocking {
            val book = book()
            val search = BookSearch(RuntimeEnvironment.getApplication(), book)
            val owner = document(book, this, search)
            val ui = owner.attach()
            try {
                search.show()
                assertTrue(book.started.await(5, TimeUnit.SECONDS))
                owner.close()
                ui.close()
                val closing = async { owner.awaitClosed() }
                delay(100)
                assertFalse(closing.isCompleted)
                assertFalse(book.closed)
                assertTrue(book.file.isFile)
                book.resume.countDown()
                withTimeout(10000) { closing.await() }
                assertTrue(book.closed)
                assertFalse(book.file.exists())
                assertFalse(search.changes.value.visible)
            } finally {
                book.resume.countDown()
                ui.close()
                owner.close()
                withTimeout(10000) { owner.awaitClosed() }
            }
        }

    @Test
    fun rebuildAndRapidQueriesPublishOnlyTheCurrentRequest() = runBlocking {
        val book = book()
        val search = BookSearch(RuntimeEnvironment.getApplication(), book)
        try {
            search.show()
            assertTrue(book.started.await(5, TimeUnit.SECONDS))
            search.query("obsolete")
            search.rebuild()
            search.stop()
            book.resume.countDown()
            search.rebuild()
            repeat(100) { search.query("obsolete $it") }
            search.query("Second")
            await { !search.changes.value.indexing && search.changes.value.results.size == 1 }
            assertEquals("Second", search.changes.value.query)
            assertEquals("two.html", search.changes.value.results.single().path)
            assertFalse(search.changes.value.error)
        } finally {
            book.resume.countDown()
            search.close()
            withTimeout(10000) { search.awaitClosed() }
            book.close()
            book.file.delete()
        }
    }
}
