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
    private class Text(override val profile: String, val text: (String) -> String) : BookTextSource {
        val reads = AtomicInteger()
        val closes = AtomicInteger()
        override val released = java.util.concurrent.CompletableFuture<Void>()
        override fun read(path: String): String { reads.incrementAndGet(); return text(path) }
        override fun cancel() {}
        override fun close() { closes.incrementAndGet(); released.complete(null) }
    }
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
        val search = BookSearch(RuntimeEnvironment.getApplication(), book).apply { configure(BookSearchFixture.source(book)) }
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
            val search = BookSearch(RuntimeEnvironment.getApplication(), book).apply { configure(BookSearchFixture.source(book)) }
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
        val search = BookSearch(RuntimeEnvironment.getApplication(), book).apply { configure(BookSearchFixture.source(book)) }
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

    @Test fun profileChangesInvalidateResultsButIdenticalProfilesReuseRenderedText() = runBlocking {
        val book = book()
        val first = Text("width-390", { "narrow needle" })
        val wide = Text("width-900", { "wide needle" })
        var search = BookSearch(RuntimeEnvironment.getApplication(), book)
        try {
            search.configure(first); search.show(inline = true); search.query("narrow")
            await { !search.changes.value.indexing && !search.changes.value.searching && search.changes.value.matches.size == 2 }
            search.configure(wide)
            await { !search.changes.value.indexing && !search.changes.value.searching }
            assertTrue(search.changes.value.matches.isEmpty())
            search.query("wide")
            await { search.changes.value.matches.size == 2 }
            assertEquals(1, first.closes.get())
            search.close(); search.awaitClosed()
            val cached = Text("width-900", { error("A complete matching profile must not render again") })
            search = BookSearch(RuntimeEnvironment.getApplication(), book)
            search.configure(cached); search.show(inline = true); search.query("wide")
            await { !search.changes.value.indexing && !search.changes.value.searching && search.changes.value.matches.size == 2 }
            assertEquals(0, cached.reads.get())
        } finally { search.close(); search.awaitClosed(); book.close(); book.file.delete() }
    }

    @Test fun reopeningSearchRetriesOnlyChaptersMissingAfterARenderTimeout() = runBlocking {
        val book = book()
        val search = BookSearch(RuntimeEnvironment.getApplication(), book)
        val reads = mutableListOf<String>()
        try {
            search.configure(Text("same-viewport") { path ->
                reads.add(path)
                if (path == "two.html" && reads.size == 2) throw java.io.IOException("search_render_timeout")
                "needle"
            })
            search.show(inline = true)
            search.query("needle")
            await { !search.changes.value.indexing && !search.changes.value.searching }
            assertEquals(1, search.changes.value.index.failed)
            assertEquals(listOf("one.html"), search.changes.value.matches.map { it.path })
            search.dismiss()
            search.show(inline = true)
            search.query("needle")
            await { !search.changes.value.indexing && !search.changes.value.searching }
            assertEquals(listOf("one.html", "two.html", "two.html"), reads)
            assertEquals(0, search.changes.value.index.failed)
            assertEquals(book.chapters, search.changes.value.matches.map { it.path })
        } finally { search.close(); search.awaitClosed(); book.close(); book.file.delete() }
    }

    @Test fun selectedOccurrenceSurvivesResultRefreshAndDisplayProfileReplacement() = runBlocking {
        val book = book()
        val search = BookSearch(RuntimeEnvironment.getApplication(), book)
        try {
            search.configure(Text("initial", { "needle" })); search.show(inline = true); search.query("needle")
            await { !search.changes.value.indexing && !search.changes.value.searching && search.changes.value.selected != null }
            search.step(true)
            val selected = search.changes.value.selected
            assertEquals("two.html", selected!!.path)
            search.reconcile("one.html", "needle", 2)
            await { !search.changes.value.searching && search.changes.value.matches.size == 3 }
            assertEquals(selected, search.changes.value.selected)
            search.configure(Text("resized", { "needle" }))
            assertEquals(selected, search.changes.value.selected)
            await { !search.changes.value.indexing && !search.changes.value.searching }
            assertEquals(selected, search.changes.value.selected)
            search.step(true)
            assertEquals("one.html", search.changes.value.selected!!.path)
            search.query("missing")
            await { !search.changes.value.searching }
            assertNull(search.changes.value.selected)
        } finally { search.close(); search.awaitClosed(); book.close(); book.file.delete() }
    }

    @Test fun navigationDuringAProfileChangeIsAppliedOnceToTheCompletedIndex() = runBlocking {
        val book = book()
        val search = BookSearch(RuntimeEnvironment.getApplication(), book)
        val resume = CountDownLatch(1)
        try {
            search.configure(Text("before-resize") { "needle" })
            search.show(inline = true)
            search.query("needle")
            await { !search.changes.value.indexing && !search.changes.value.searching &&
                search.changes.value.selected?.path == "one.html" }
            search.configure(Text("during-resize") { resume.await(10, TimeUnit.SECONDS); "needle" })
            assertTrue(search.changes.value.matches.isEmpty())
            search.step(true)
            resume.countDown()
            await { !search.changes.value.indexing && !search.changes.value.searching }
            assertEquals("two.html", search.changes.value.selected?.path)
            search.query("needle")
            await { !search.changes.value.searching }
            assertEquals("two.html", search.changes.value.selected?.path)
        } finally { resume.countDown(); search.close(); search.awaitClosed(); book.close() }
    }

    @Test fun pendingNavigationStaysWithTheQueryAndSupportsReverseWrap() = runBlocking {
        val book = book()
        val search = BookSearch(RuntimeEnvironment.getApplication(), book)
        val resume = CountDownLatch(1)
        try {
            search.configure(Text("reverse") { resume.await(10, TimeUnit.SECONDS); "one two two" })
            search.show(inline = true)
            search.query("one")
            search.step(true)
            search.query("two", initialSteps = -1)
            search.step(false)
            search.step(true)
            resume.countDown()
            await { !search.changes.value.indexing && !search.changes.value.searching }
            assertEquals(4, search.changes.value.matches.size)
            assertEquals(search.changes.value.matches.last(), search.changes.value.selected)
        } finally { resume.countDown(); search.close(); search.awaitClosed(); book.close() }
    }

    @Test fun refreshingTheSameQueryDoesNotDiscardAnAcceptedNextCommand() = runBlocking {
        val book = book()
        val search = BookSearch(RuntimeEnvironment.getApplication(), book)
        try {
            search.configure(Text("refresh-next", { "needle" })); search.show(inline = true); search.query("needle")
            await { !search.changes.value.indexing && !search.changes.value.searching && search.changes.value.selected != null }
            val before = search.changes.value.selected
            search.reconcile("one.html", "needle", 2)
            search.step(true)
            val accepted = search.changes.value.selected
            assertNotEquals(before, accepted)
            await { !search.changes.value.searching }
            assertEquals(accepted, search.changes.value.selected)
        } finally { search.close(); search.awaitClosed(); book.close(); book.file.delete() }
    }

    @Test fun retiringAnOldRendererCannotPublishItsDelayedTextIntoANewProfile() = runBlocking {
        val book = book()
        val started = CountDownLatch(1); val resume = CountDownLatch(1)
        val old = Text("old", {
            started.countDown()
            while (true) try { if (resume.await(20, TimeUnit.MILLISECONDS)) break } catch (_: InterruptedException) {}
            "obsolete"
        })
        val replacement = Text("new", { "current" })
        val search = BookSearch(RuntimeEnvironment.getApplication(), book)
        try {
            search.configure(old); search.show(inline = true); search.query("obsolete")
            assertTrue(started.await(5, TimeUnit.SECONDS))
            search.configure(replacement); search.query("current")
            resume.countDown()
            await { !search.changes.value.indexing && !search.changes.value.searching && search.changes.value.matches.size == 2 }
            assertEquals("current", search.changes.value.query)
            search.query("obsolete")
            await { !search.changes.value.searching }
            assertTrue(search.changes.value.matches.isEmpty())
        } finally { resume.countDown(); search.close(); search.awaitClosed(); book.close(); book.file.delete() }
    }

    @Test fun backgroundWaitsAndReturningResumesTheSameQuery() = runBlocking {
        val book = book()
        val text = Text("foreground", { "needle" })
        val search = BookSearch(RuntimeEnvironment.getApplication(), book)
        try {
            search.configure(text); search.foreground(false); search.show(inline = true); search.query("needle")
            delay(300)
            assertEquals(0, text.reads.get())
            search.foreground(true)
            await { !search.changes.value.indexing && !search.changes.value.searching && search.changes.value.matches.size == 2 }
        } finally { search.close(); search.awaitClosed(); book.close(); book.file.delete() }
    }

    @Test fun liveDocumentCountsReplaceCachedCountsOnlyForTheCurrentQuery() = runBlocking {
        val book = book()
        val search = BookSearch(RuntimeEnvironment.getApplication(), book)
        try {
            search.configure(Text("interactive", { "needle" })); search.show(inline = true)
            search.query("needle", livePath = "one.html", liveCount = 0)
            await { !search.changes.value.indexing && !search.changes.value.searching }
            assertEquals(listOf("two.html"), search.changes.value.matches.map { it.path })
            search.reconcile("two.html", "needle", 0)
            await { !search.changes.value.searching && search.changes.value.matches.isEmpty() }
            search.reconcile("one.html", "needle", 2)
            await { search.changes.value.matches.size == 2 }
            assertEquals(listOf(0, 1), search.changes.value.matches.map { it.ordinal })
            search.query("different")
            search.reconcile("one.html", "needle", 20)
            await { !search.changes.value.searching }
            assertTrue(search.changes.value.matches.isEmpty())
        } finally { search.close(); search.awaitClosed(); book.close(); book.file.delete() }
    }

    @Test fun pastedWhitespaceHasTheSameMeaningAsInTheBrowser() = runBlocking {
        val book = book()
        val search = BookSearch(RuntimeEnvironment.getApplication(), book)
        try {
            search.configure(Text("whitespace", { "alpha beta" })); search.show(inline = true)
            for (space in listOf('\t', '\n', '\u000b', '\u000c', '\r', ' ', '\u00a0', '\u1680',
                    '\u2000', '\u200a', '\u2028', '\u2029', '\u202f', '\u205f', '\u3000', '\ufeff')) {
                val query = "${space}alpha${space}${space}beta${space}"
                assertEquals("alpha beta", TextSearch.normalized(query))
                search.query(query)
                await { !search.changes.value.indexing && !search.changes.value.searching && search.changes.value.matches.size == 2 }
            }
            assertEquals("alpha\u200bbeta", TextSearch.normalized("alpha\u200bbeta"))
        } finally { search.close(); search.awaitClosed(); book.close(); book.file.delete() }
    }

    @Test fun bookClosureWaitsForRendererResourceFenceEvenAfterIndexWorkersFinish() = runBlocking {
        val book = book()
        val fence = java.util.concurrent.CompletableFuture<Void>()
        val source = object : BookTextSource {
            override val profile = "resource-fence"
            override val released = fence
            override fun read(path: String) = "needle"
            override fun cancel() {}
            override fun close() {}
        }
        val search = BookSearch(RuntimeEnvironment.getApplication(), book).apply { configure(source) }
        val owner = document(book, this, search); val ui = owner.attach()
        try {
            search.show(); search.query("needle")
            await { !search.changes.value.indexing && search.changes.value.results.size == 2 }
            owner.close(); ui.close()
            val closing = async { owner.awaitClosed() }
            delay(100)
            assertFalse(closing.isCompleted); assertFalse(book.closed)
            fence.complete(null)
            withTimeout(10000) { closing.await() }
            assertTrue(book.closed)
        } finally { fence.complete(null); ui.close(); owner.close(); withTimeout(10000) { owner.awaitClosed() } }
    }
}
