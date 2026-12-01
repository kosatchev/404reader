package app.reader404.library

import app.reader404.storage.DocRef

import android.content.Context
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class LibraryRepositoryTest {
    private lateinit var context: Context
    private lateinit var store: LibraryStore
    private lateinit var repository: LibraryRepository

    @Before
    fun start() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        store = LibraryStore(context)
        repository = LibraryRepository(store)
    }

    @After
    fun stop() = runBlocking {
        repository.close()
        repository.awaitClosed()
    }

    private fun book(number: Int) =
        DocRef("file:///books/$number.epub").apply {
            name = "$number.epub"
            title = "Книга $number"
            author = "Автор"
            chmPath = "/chapter.html"
            bookAnchor = "p$number"
        }

    @Test
    fun aCapturedBookmarkUsesItsLiveDocumentLocationAfterAMove() = runBlocking {
        val ref = book(97)
        val snapshot = DocumentSnapshot.capture(ref)
        val location = repository.locations.attach(snapshot)
        val next =
            ref.copy().apply {
                uri = "file:///moved-bookmark.epub"
                name = "moved-bookmark.epub"
            }
        repository.relocate(ref.uri, DocumentSnapshot.capture(next))
        val captured =
            LibraryBookmark.capture(
                ReadingBookmark("", ref, "Paragraph", "Paragraph 19", "text", false, 0, 19, 0)
            )
        val added = repository.addBookmark(captured, location)
        location.close()
        assertEquals(next.id(), added.document.restore().id())
        assertNull(repository.document(ref.id()))
        assertEquals(1, repository.bookmarkCount(next.id(), ""))
    }

    @Test
    fun oldDatabaseIsNotOpenedOrImported() = runBlocking {
        val old = context.openOrCreateDatabase("library.db", 0, null)
        old.execSQL("CREATE TABLE untouched (value TEXT)")
        old.execSQL("INSERT INTO untouched VALUES ('original')")
        old.version = 6
        old.close()
        assertEquals(0, repository.count(true))
        assertEquals(1, store.readableDatabase.version)
        context.openOrCreateDatabase("library.db", 0, null).use { db ->
            assertEquals(6, db.version)
            db.rawQuery("SELECT value FROM untouched", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("original", it.getString(0))
            }
        }
        assertTrue(context.deleteDatabase("library.db"))
    }

    @Test
    fun savedSnapshotDoesNotShareMutablePositionWithTheScreen() = runBlocking {
        val ref = book(1)
        val snapshot = DocumentSnapshot.capture(ref)
        ref.bookAnchor = "changed"
        repository.visit(snapshot)
        val restored = requireNotNull(repository.document(ref.id())).restore()
        assertEquals("p1", restored.bookAnchor)
        restored.bookAnchor = "another change"
        assertEquals(
            "p1",
            requireNotNull(repository.chapter(snapshot, "/chapter.html")).restore().bookAnchor,
        )
        assertEquals(1L, repository.changes.value)
    }

    @Test
    fun windowsAreBoundedAndFilterUsesLiteralUnicodeText() = runBlocking {
        repeat(150) { repository.visit(DocumentSnapshot.capture(book(it))) }
        assertEquals(150, repository.count(true, "АВТОР"))
        val first = repository.window(true, "", 0, 10000)
        assertEquals(128, first.size)
        val rest = repository.window(true, "", 128, 128)
        assertEquals(22, rest.size)
        assertEquals(150, (first + rest).map { it.id }.toSet().size)
        assertEquals(0, repository.count(true, "%"))
        assertTrue(
            repository.window(true, "КНИГА 14", 0, 128).all { it.title.startsWith("Книга 14") }
        )
    }

    @Test
    fun bookmarkGroupsOnlyContainDocumentsWithLocations() = runBlocking {
        val ref = book(7)
        repository.visit(DocumentSnapshot.capture(ref))
        assertEquals(0, repository.count(false))
        withContext(Dispatchers.IO) { store.places.addPage(ref, 3) }
        val group = repository.window(false, "автор", 0, 20).single()
        assertEquals(ref.id(), group.id)
        assertEquals(1, group.bookmarks)
        repository.relocate(
            ref.id(),
            DocumentSnapshot.capture(
                ref.copy().apply {
                    uri = "file:///renamed.epub"
                    name = "renamed.epub"
                }
            ),
        )
        assertNull(repository.document(ref.id()))
        assertEquals("file:///renamed.epub", repository.window(false, "", 0, 20).single().id)
    }

    @Test
    fun concurrentCommandsKeepAllCommitsAndClearProgressPreservesBookmarks() = runBlocking {
        coroutineScope {
            repeat(24) { n ->
                launch(Dispatchers.Default) { repository.visit(DocumentSnapshot.capture(book(n))) }
            }
        }
        assertEquals(24, repository.count(true))
        assertEquals(24L, repository.changes.value)
        val ref = book(4)
        withContext(Dispatchers.IO) { store.places.addPage(ref, 2) }
        repository.clearProgress(ref.id())
        assertEquals("", requireNotNull(repository.document(ref.id())).restore().bookAnchor)
        assertEquals(1, repository.window(false, "", 0, 10).single().bookmarks)
        repository.clearHistory()
        assertEquals(0, repository.count(true))
        assertEquals(1, repository.count(false))
    }

    @Test
    fun acceptedPositionIsImmutableAndTheNextReadWaitsForItsCommit() = runBlocking {
        val ref = book(91).apply { pdfPage = 3 }
        val accepted = repository.persist(DocumentSnapshot.capture(ref), visit = true)
        ref.pdfPage = 99
        val stored = repository.document(ref.id())!!.restore()
        assertEquals(3, stored.pdfPage)
        accepted.await()
        assertEquals(1, repository.count(true))
    }

    @Test
    fun cancellingTheCallerDoesNotCancelAnAcceptedCommit() = runBlocking {
        val ref = book(92)
        val caller =
            launch(start = CoroutineStart.UNDISPATCHED) {
                repository.save(DocumentSnapshot.capture(ref))
            }
        caller.cancel()
        repository.barrier()
        assertNotNull(repository.document(ref.id()))
        caller.join()
    }

    @Test
    fun queuedPositionsUseTheMovedLocationAfterTheUiLeaseIsReleased() = runBlocking {
        val original = book(93)
        repository.visit(DocumentSnapshot.capture(original))
        val identity = repository.locations.attach(DocumentSnapshot.capture(original))
        val moved =
            original.copy().apply {
                uri = "file:///moved/93.epub"
                name = "renamed.epub"
            }
        repository.relocate(original.uri, DocumentSnapshot.capture(moved))
        original.bookAnchor = "19"
        original.y = 700f
        val accepted = repository.persist(DocumentSnapshot.capture(original), identity = identity)
        identity.close()
        accepted.await()
        assertNull(repository.document(original.id()))
        val stored = repository.document(moved.id())!!.restore()
        assertEquals("19", stored.bookAnchor)
        assertEquals(700f, stored.y, 0f)
        assertEquals("renamed.epub", stored.name)
        assertEquals(1, repository.count(true))
    }

    @Test
    fun closeDrainsAcceptedWritesBeforeClosingTheDatabase() = runBlocking {
        val ref = book(94)
        val accepted = repository.persist(DocumentSnapshot.capture(ref), visit = true)
        repository.close()
        accepted.await()
        repository.awaitClosed()
        LibraryStore(context).use { reopened ->
            assertNotNull(reopened.get(ref.id()))
            assertEquals(1, reopened.documents(true).size)
        }
        assertThrows(IllegalStateException::class.java) {
            repository.persist(DocumentSnapshot.capture(ref))
        }
        Unit
    }
}
