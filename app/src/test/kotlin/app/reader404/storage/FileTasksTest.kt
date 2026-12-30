package app.reader404.storage

import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryBookmark
import app.reader404.library.LibraryRepository
import app.reader404.library.LibraryStore

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FilterInputStream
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
internal class FileTasksTest {
    private lateinit var context: Context
    private lateinit var scratch: File
    private lateinit var library: LibraryRepository
    private lateinit var owner: CoroutineScope
    private lateinit var tasks: FileTasks

    @Before
    fun start() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        scratch = File(context.cacheDir, "file-tasks-${System.nanoTime()}").apply { mkdirs() }
        library = LibraryRepository(LibraryStore(context))
        owner = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        tasks = FileTasks(owner, library)
    }

    @After
    fun stop() = runBlocking {
        tasks.close()
        tasks.awaitClosed()
        owner.cancel()
        library.close()
        scratch.deleteRecursively()
        Unit
    }

    private suspend fun completed(): FileTaskState =
        withTimeout(10000) {
            while (tasks.busy) delay(5)
            tasks.changes.value
        }

    @Test
    fun movingAFileRelocatesProgressAndBookmarksBeforeReportingSuccess() = runBlocking {
        val source =
            File(scratch, "orbital-period.txt").apply {
                writeText("A year is an orbital period.\n")
            }
        val target = File(scratch, "science").apply { mkdir() }
        val ref =
            DocRef(Uri.fromFile(source).toString()).apply {
                name = source.name
                y = 178f
            }
        val mark =
            LibraryBookmark("", DocumentSnapshot.capture(ref), "A year", "", "text", false, 0, 0, 0)
        library.visit(DocumentSnapshot.capture(ref))
        library.addBookmark(mark)
        val destination = FileDestination(Uri.fromFile(target).toString(), "", Uri.fromFile(target))
        assertTrue(
            tasks.transfer(
                StorageAccess(context),
                emptyList(),
                DocumentSnapshot.capture(ref),
                destination,
                true,
                FileOperations.Collision.KEEP_BOTH,
                setOf(ref.id()),
            )
        )
        val state = completed()
        assertNull(state.failure)
        assertEquals(1, state.completed)
        assertFalse(source.exists())
        assertEquals("A year is an orbital period.\n", File(target, source.name).readText())
        val next = requireNotNull(state.relocated[ref.id()]).restore()
        assertNull(library.document(ref.id()))
        assertEquals(178f, library.document(next.id())!!.restore().y, 0f)
        assertEquals(1, library.bookmarkCount(next.id(), ""))
        assertEquals(next.id(), library.window(true, "", 0, 64).single().id)
    }

    private class HeldStorage(context: Context, private val source: Uri) : StorageAccess(context) {
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)

        override fun open(uri: Uri): InputStream {
            val stream = super.open(uri)
            if (uri != source) return stream
            return object : FilterInputStream(stream) {
                override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                    reading.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    return super.read(buffer, offset, count)
                }
            }
        }
    }

    private fun directory(file: File) = DocRef(Uri.fromFile(file).toString()).apply {
        name = file.name
        mime = android.provider.DocumentsContract.Document.MIME_TYPE_DIR
        tree = Uri.fromFile(scratch).toString()
        path = file.relativeTo(scratch).invariantSeparatorsPath
    }

    @Test fun renamingAFolderRebasesNestedHistoryBookmarksAndLiveDocumentLocations() = runBlocking {
        val source = File(scratch, "before").apply { mkdir() }
        val chapter = File(source, "chapter").apply { mkdir() }
        val file = File(chapter, "book.txt").apply { writeText("A nested document") }
        val ref = DocRef(Uri.fromFile(file).toString()).apply {
            name = file.name; tree = Uri.fromFile(scratch).toString(); path = "before/chapter/book.txt"; y = 52f
        }
        library.visit(DocumentSnapshot.capture(ref))
        library.addBookmark(LibraryBookmark("", DocumentSnapshot.capture(ref), "Reading", "", "text", false, 0, 0, 1))
        library.locations.attach(DocumentSnapshot.capture(ref)).use { lease ->
            assertTrue(tasks.rename(StorageAccess(context), DocumentSnapshot.capture(directory(source)), "after", setOf(ref.id())))
            val result = completed()
            assertNull(result.failure)
            val next = requireNotNull(result.relocated[ref.id()]).restore()
            assertEquals("after/chapter/book.txt", next.path)
            assertEquals("A nested document", File(scratch, next.path).readText())
            assertFalse(source.exists())
            assertEquals(52f, library.document(next.id())!!.restore().y, 0f)
            assertEquals(1, library.bookmarkCount(next.id(), ""))
            assertEquals(next.id(), library.window(true, "", 0, 32).single().id)
            assertEquals(next.id(), lease.apply(DocumentSnapshot.capture(ref)).restore().id())
        }
    }

    @Test fun movingAFolderKeepsNestedAndHiddenFilesEmptyDirectoriesAndAnExistingDestination() = runBlocking {
        val source = File(scratch, "album").apply { mkdir() }
        File(source, "empty").mkdir()
        File(source, ".hidden").writeText("metadata")
        File(source, "image.jpg").writeText("image")
        val target = File(scratch, "target").apply { mkdir() }
        File(target, "album").apply { mkdir(); File(this, "existing.txt").writeText("untouched") }
        assertTrue(tasks.transfer(StorageAccess(context), emptyList(), DocumentSnapshot.capture(directory(source)),
            FileDestination(Uri.fromFile(scratch).toString(), "target", Uri.fromFile(target)), true,
            FileOperations.Collision.KEEP_BOTH, emptySet()))
        val result = completed()
        assertNull(result.failure)
        assertEquals(1, result.completed)
        assertFalse(source.exists())
        val moved = File(target, "album (1)")
        assertTrue(File(moved, "empty").isDirectory)
        assertEquals("metadata", File(moved, ".hidden").readText())
        assertEquals("image", File(moved, "image.jpg").readText())
        assertEquals("untouched", File(target, "album/existing.txt").readText())
    }

    @Test fun movingAFolderIntoItsDescendantIsRejectedBeforeChangingFiles() = runBlocking {
        val source = File(scratch, "album").apply { mkdir() }
        val child = File(source, "child").apply { mkdir() }
        val file = File(source, "book.txt").apply { writeText("keep me") }
        assertTrue(tasks.transfer(StorageAccess(context), emptyList(), DocumentSnapshot.capture(directory(source)),
            FileDestination(Uri.fromFile(scratch).toString(), "album/child", Uri.fromFile(child)), true,
            FileOperations.Collision.KEEP_BOTH, emptySet()))
        assertEquals(app.reader404.R.string.file_folder_inside_error, completed().failure)
        assertEquals("keep me", file.readText())
        assertTrue(child.listFiles()!!.isEmpty())
    }

    @Test fun selectingAFolderAndItsChildMovesTheSubtreeOnlyOnceAndClosesTheIndexes() = runBlocking {
        val source = File(scratch, "album").apply { mkdir() }
        val file = File(source, "book.txt").apply { writeText("selected twice") }
        val target = File(scratch, "target").apply { mkdir() }
        val storage = StorageAccess(context)
        val indexes = listOf(scratch to "album", source to file.name).map { (parent, selected) ->
            DirectoryIndex.build(context, storage, Uri.fromFile(parent).toString(), "", android.os.CancellationSignal()) {}.apply {
                select(requireNotNull(named(selected)), true)
            }
        }
        assertTrue(tasks.transfer(storage, indexes, null,
            FileDestination(Uri.fromFile(scratch).toString(), "target", Uri.fromFile(target)), true,
            FileOperations.Collision.KEEP_BOTH, emptySet()))
        val result = completed()
        assertNull(result.failure)
        assertEquals(1, result.completed)
        assertEquals("selected twice", File(target, "album/book.txt").readText())
        indexes.forEach { assertEquals(0, it.owners.get()) }
        assertTrue(context.cacheDir.listFiles()!!.none { it.name.startsWith("file-selection-") })
    }

    @Test
    fun cancellationLeavesTheSourceIntactAndRemovesTheIncompleteCopy() = runBlocking {
        val source = File(scratch, "source.txt").apply { writeText("Reader ".repeat(30000)) }
        val target = File(scratch, "target").apply { mkdir() }
        val uri = Uri.fromFile(source)
        val storage = HeldStorage(context, uri)
        val ref = DocRef(uri.toString()).apply { name = source.name }
        try {
            assertTrue(
                tasks.transfer(
                    storage,
                    emptyList(),
                    DocumentSnapshot.capture(ref),
                    FileDestination(Uri.fromFile(target).toString(), "", Uri.fromFile(target)),
                    true,
                    FileOperations.Collision.KEEP_BOTH,
                    emptySet(),
                )
            )
            assertTrue(withContext(Dispatchers.IO) { storage.reading.await(5, TimeUnit.SECONDS) })
            assertFalse(tasks.rename(storage, DocumentSnapshot.capture(ref), "other.txt"))
            tasks.cancel()
            storage.release.countDown()
            val state = completed()
            assertTrue(state.cancelled)
            assertNull(state.failure)
            assertEquals(0, state.completed)
            assertEquals("Reader ".repeat(30000), source.readText())
            assertTrue(target.listFiles()!!.isEmpty())
        } finally {
            storage.release.countDown()
        }
    }

    @Test
    fun renameUpdatesTheSavedIdentityAndAnAcceptedCommandFinishesWithoutAUiObserver() =
        runBlocking {
            val source = File(scratch, "before.txt").apply { writeText("A retained command.") }
            val ref =
                DocRef(Uri.fromFile(source).toString()).apply {
                    name = source.name
                    y = 51f
                }
            library.save(DocumentSnapshot.capture(ref))
            assertTrue(
                tasks.rename(StorageAccess(context), DocumentSnapshot.capture(ref), "after.txt")
            )
            val state = completed()
            assertNull(state.failure)
            assertFalse(source.exists())
            assertEquals("A retained command.", File(scratch, "after.txt").readText())
            val next = state.relocated.values.single().restore()
            assertEquals(51f, library.document(next.id())!!.restore().y, 0f)
            tasks.acknowledge(state.id)
            assertEquals(0L, tasks.changes.value.id)
        }
    @Test
    fun oneMoveStreamsSelectionsFromSeveralDirectoriesAndClosesEveryLease() = runBlocking {
        val storage = StorageAccess(context)
        val roots = listOf("left", "right").map { name -> File(scratch, name).apply { mkdir() } }
        val inputs = roots.mapIndexed { index, root -> File(root, "planet$index.txt").apply { writeText("Venus $index") } }
        val indexes = roots.map { root ->
            DirectoryIndex.build(context, storage, Uri.fromFile(root).toString(), "", android.os.CancellationSignal(), DirectoryIndex.Progress {}).apply {
                select(window(0, 1, false, "", null).single(), true)
            }
        }
        val target = File(scratch, "collected").apply { mkdir() }
        assertTrue(tasks.transfer(storage, indexes, null,
            FileDestination(Uri.fromFile(target).toString(), "", Uri.fromFile(target)), true,
            FileOperations.Collision.KEEP_BOTH, emptySet()))
        val result = completed()
        assertNull(result.failure)
        assertEquals(2, result.completed)
        inputs.forEach { assertFalse(it.exists()); assertTrue(File(target, it.name).exists()) }
        indexes.forEach { assertEquals(0, it.owners.get()); assertFalse(it.db.isOpen) }
    }


    @Test
    fun replaceKeepsBothInputsWhenSelectedFoldersContainTheSameName() = runBlocking {
        val storage = StorageAccess(context)
        val roots = listOf("left", "right").map { File(scratch, it).apply { mkdir() } }
        val inputs = roots.map { File(it, "Notes.txt").apply { writeText(parentFile!!.name) } }
        val indexes = roots.map { root ->
            DirectoryIndex.build(context, storage, Uri.fromFile(root).toString(), "",
                android.os.CancellationSignal(), DirectoryIndex.Progress {}).apply {
                select(window(0, 1, false, "", null).single(), true)
            }
        }
        val target = File(scratch, "target").apply { mkdir() }
        assertTrue(tasks.transfer(storage, indexes, null,
            FileDestination(Uri.fromFile(target).toString(), "", Uri.fromFile(target)), true,
            FileOperations.Collision.REPLACE, emptySet()))
        val result = completed()
        assertNull(result.failure)
        assertEquals(2, result.completed)
        assertEquals("left", File(target, "Notes.txt").readText())
        assertEquals("right", File(target, "Notes (1).txt").readText())
        assertTrue(inputs.none { it.exists() })
    }

    @Test
    fun userCommandsCannotTakeTheFolderDataName() = runBlocking {
        val storage = StorageAccess(context)
        val file = File(scratch, "test.txt").apply { writeText("original") }
        val doc = DocRef(Uri.fromFile(file).toString()).apply { name = file.name }
        assertTrue(tasks.rename(storage, DocumentSnapshot.capture(doc), ".404reader"))
        assertEquals(app.reader404.R.string.file_reserved_error, completed().failure)
        assertEquals("original", file.readText())
        assertTrue(tasks.create(storage, FolderLocation(Uri.fromFile(scratch).toString()), ".404READER"))
        assertEquals(app.reader404.R.string.file_reserved_error, completed().failure)
        assertEquals(listOf(file), scratch.listFiles()!!.toList())
    }

    private suspend fun replaceUnread(move: Boolean, identical: Boolean) {
        val source = File(scratch, "book.txt").apply { writeText(if (identical) "old" else "new") }
        val target = File(scratch, "read").apply { mkdir() }
        val old = File(target, source.name).apply { writeText("old") }
        val ref = DocRef(Uri.fromFile(old).toString()).apply {
            name = old.name; title = "Old title"; author = "Author"; y = 2187f; chmPath = "old.html"
        }
        val saved = DocumentSnapshot.capture(ref)
        library.visit(saved)
        library.addBookmark(LibraryBookmark("", saved, "Note", "", "text", false, 0, 0, 0))
        library.flushPortable()
        val input = DocRef(Uri.fromFile(source).toString()).apply { name = source.name; mime = "text/plain" }
        assertTrue(tasks.transfer(StorageAccess(context), emptyList(), DocumentSnapshot.capture(input),
            FileDestination(Uri.fromFile(target).toString(), "", Uri.fromFile(target)), move,
            FileOperations.Collision.REPLACE, emptySet()))
        assertNull(completed().failure)
        assertEquals(!move, source.exists())
        assertEquals(if (identical) "old" else "new", old.readText())
        library.flushPortable()
        val result = library.document(saved)!!.restore()
        assertEquals(if (identical) "Old title" else "", result.title)
        assertEquals(if (identical) "Author" else "", result.author)
        assertEquals(if (identical) 2187f else 0f, result.y, 0f)
        assertEquals(identical, library.chapter(saved, "old.html") != null)
        assertEquals(1, library.bookmarkCount(ref.id(), ""))
        val exported = org.json.JSONObject(File(target, ".404reader").readText())
            .getJSONObject("documents").getJSONObject(ref.name)
        assertEquals(if (identical) 2187 else 0, exported.getJSONObject("progress").getInt("scrollY"))
        assertEquals(identical, exported.getJSONObject("chapterProgress").has("old.html"))
        assertEquals(1, exported.getJSONArray("bookmarks").length())
    }

    @Test fun copyingAnUnreadReplacementResetsStaleMetadataAndKeepsBookmarks() = runBlocking {
        replaceUnread(move = false, identical = false)
    }

    @Test fun movingAnUnreadReplacementResetsStaleMetadataAndKeepsBookmarks() = runBlocking {
        replaceUnread(move = true, identical = false)
    }

    @Test fun replacingWithTheSameBytesKeepsThePosition() = runBlocking {
        replaceUnread(move = false, identical = true)
    }

    @Test
    fun aVerifiedReplacementInvalidatesLiveReadersBeforeTheCommandFinishes() = runBlocking {
        val source = File(scratch, "edition.txt").apply { writeText("New edition") }
        val target = File(scratch, "target").apply { mkdir() }
        val old = File(target, source.name).apply { writeText("Old edition") }
        val snapshot = DocumentSnapshot.capture(DocRef(Uri.fromFile(old).toString()))
        library.locations.attach(snapshot).use { lease ->
            val ref = DocRef(Uri.fromFile(source).toString()).apply { name = source.name }
            assertTrue(tasks.transfer(StorageAccess(context), emptyList(), DocumentSnapshot.capture(ref),
                FileDestination(Uri.fromFile(target).toString(), "", Uri.fromFile(target)), false,
                FileOperations.Collision.SKIP, emptySet()))
            assertEquals(1, completed().skipped)
            assertEquals(0L, lease.contentVersion)
            assertTrue(tasks.transfer(StorageAccess(context), emptyList(), DocumentSnapshot.capture(ref),
                FileDestination(Uri.fromFile(target).toString(), "", Uri.fromFile(target)), false,
                FileOperations.Collision.REPLACE, emptySet()))
            assertNull(completed().failure)
            assertEquals("New edition", old.readText())
            assertEquals(1L, lease.contentVersion)
        }
    }

    @Test
    fun cancellationAfterAReplacementCommitStillInvalidatesReadersAndKeepsTheSource() {
        val source = File(scratch, "edition.txt").apply { writeText("New edition") }
        val target = File(scratch, "target").apply { mkdir() }
        val old = File(target, source.name).apply { writeText("Old edition") }
        val signal = android.os.CancellationSignal()
        var notifications = 0
        val operations = FileOperations(StorageAccess(context)) { previous, committed ->
            assertEquals(Uri.fromFile(old), previous)
            assertEquals("New edition", File(committed.path!!).readText())
            notifications++
            signal.cancel()
        }
        val result = operations.copy(Uri.fromFile(source), Uri.fromFile(target), source.name, "text/plain",
            true, FileOperations.Collision.REPLACE, signal, FileOperations.Progress {})
        assertFalse(result.moved)
        assertEquals(1, notifications)
        assertEquals("New edition", source.readText())
        assertEquals("New edition", old.readText())
    }
}
