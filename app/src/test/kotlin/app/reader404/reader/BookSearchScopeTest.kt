package app.reader404.reader

import app.reader404.formats.BookContent
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.function.Function
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class BookSearchScopeTest {
    private class Book(val file: File) : BookContent(file, "Scoped energy check", "epub", Function { null }) {
        init { repeat(6) { val path = "chapter$it.html"; chapters.add(path); entries[path] = Entry(path, 64) } }
        override fun read(path: String, limit: Int): ByteArray = error("Use the rendered text source")
        override fun close() { closed = true; file.delete() }
    }
    private class Text : BookTextSource {
        override val profile = UUID.randomUUID().toString()
        override val released = CompletableFuture<Void>()
        val paths = CopyOnWriteArrayList<String>()
        var blockAt = 1
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        override fun read(path: String): String {
            paths.add(path)
            if (paths.size == blockAt) {
                entered.countDown()
                while (resume.count > 0) try {
                    check(resume.await(10, TimeUnit.SECONDS))
                } catch (_: InterruptedException) { /* Controlled uninterruptible boundary. */ }
            }
            return "needle $path"
        }
        override fun cancel() {}
        override fun close() { released.complete(null) }
    }
    private lateinit var book: Book
    private lateinit var text: Text
    private lateinit var search: BookSearch
    @Before fun start() {
        book = Book(File.createTempFile("scope-power-", ".book").apply { writeText(UUID.randomUUID().toString()) })
        text = Text()
        search = BookSearch(RuntimeEnvironment.getApplication(), book)
        search.configure(text)
    }
    @After fun stop() = runBlocking {
        text.resume.countDown(); search.close(); withTimeout(10000) { search.awaitClosed() }; book.close(); Unit
    }
    private suspend fun completed() = withTimeout(10000) {
        while (search.changes.value.indexing || search.changes.value.searching) delay(5)
    }
    @Test fun currentChapterQueryMustNotRenderAllOtherChapters() = runBlocking {
        val chapter = book.chapters.first()
        search.show(inline = true, path = chapter)
        assertTrue(text.entered.await(5, TimeUnit.SECONDS))
        search.query("needle", chapter)
        text.resume.countDown(); completed()
        assertEquals(1, search.changes.value.matches.size)
        assertEquals(chapter, search.changes.value.matches.single().path)
        println("CURRENT_CHAPTER_SEARCH rendered=${text.paths} matches=${search.changes.value.matches.size}")
        assertEquals("Searching only the current chapter must not render five unrelated chapters", listOf(chapter), text.paths.toList())
    }
    @Test fun wholeBookQueryRendersEveryChapterAsRequested() = runBlocking {
        search.show(inline = true)
        assertTrue(text.entered.await(5, TimeUnit.SECONDS))
        search.query("needle")
        text.resume.countDown(); completed()
        assertEquals(6, search.changes.value.matches.size)
        assertEquals(book.chapters, text.paths.toList())
    }
    @Test fun backgroundPreventsTheNextIndexReadFromStarting() {
        search.show(inline = true)
        assertTrue(text.entered.await(5, TimeUnit.SECONDS))
        search.foreground(false); text.resume.countDown()
        val worker = ReflectionHelpers.getField<ExecutorService>(search, "indexWorker")
        worker.submit {}.get(5, TimeUnit.SECONDS)
        assertEquals(listOf(book.chapters.first()), text.paths.toList())
    }

    @Test fun resumingAnInterruptedSearchReusesTheCompletedChapterAndRetriesTheNext() = runBlocking {
        text.blockAt = 2
        search.show(inline = true)
        search.query("needle")
        assertTrue(text.entered.await(5, TimeUnit.SECONDS))
        search.foreground(false)
        text.resume.countDown()
        search.foreground(true)
        completed()

        val result = search.changes.value
        assertEquals(book.chapters.take(2) + book.chapters.drop(1), text.paths.toList())
        assertEquals("needle", result.query)
        assertTrue(result.index.complete)
        assertEquals(0, result.index.failed)
        assertEquals(book.chapters, result.matches.map { it.path })
        assertEquals(result.matches.first(), result.selected)
    }

    @Test fun expandingAScopedSearchReusesItsRenderedChapterAndCompletesTheBook() = runBlocking {
        val chapter=book.chapters.first()
        search.show(inline=true,path=chapter);search.query("needle",chapter)
        text.resume.countDown();completed()
        assertEquals(listOf(chapter),text.paths.toList())
        search.query("needle");completed()
        assertEquals(6,search.changes.value.matches.size)
        assertEquals(book.chapters,text.paths.toList())
        assertTrue(search.changes.value.index.complete)
    }
    @Test fun movingBetweenScopedChaptersDoesNotPrepareTheRestOfTheBook() = runBlocking {
        val first=book.chapters[0];val second=book.chapters[1]
        search.show(inline=true,path=first);search.query("needle",first)
        text.resume.countDown();completed()
        search.query("needle",second);completed()
        assertEquals(listOf(first,second),text.paths.toList())
        assertEquals(second,search.changes.value.matches.single().path)
    }

    @Test fun partialPreparationRemainsAnEvictableIncompleteBookCache() = runBlocking {
        val chapter=book.chapters.first()
        search.show(inline=true,path=chapter);search.query("needle",chapter)
        text.resume.countDown();completed()
        app.reader404.formats.ChmSearchIndex(RuntimeEnvironment.getApplication(),book.searchIdentity()+":"+text.profile).use {
            assertEquals(6,it.state().total);assertEquals(1,it.state().indexed);assertFalse(it.state().complete)
        }
    }

}
