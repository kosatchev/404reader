package app.reader404.library

import android.content.Context
import android.net.Uri
import app.reader404.storage.DocRef
import java.io.File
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
internal class PortableCopyStateTest {
    private lateinit var context: Context
    private lateinit var scratch: File
    private lateinit var repository: LibraryRepository
    @Before fun start() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        context.deleteDatabase("portable-index.db")
        context.getSharedPreferences("preferences", 0).edit().clear().commit()
        scratch = File(context.cacheDir, "copy-identity-${System.nanoTime()}").apply { mkdirs() }
        repository = LibraryRepository(LibraryStore(context))
    }
    @After fun stop() = runBlocking {
        repository.close(); repository.awaitClosed(); scratch.deleteRecursively(); Unit
    }
    private fun snapshot(ref: DocRef) = DocumentSnapshot.capture(ref)
    private fun doc(folder: String): DocRef {
        val file = File(File(scratch, folder).apply { mkdirs() }, "book.pdf").apply { writeText("Document content") }
        return DocRef(Uri.fromFile(file).toString()).apply { name = file.name; mime = "application/pdf"; pdfPage = 2 }
    }
    private fun portable(ref: DocRef) = File(File(Uri.parse(ref.uri).path!!).parentFile, PortableJson.NAME)
    private suspend fun restart() {
        repository.close(); repository.awaitClosed(); repository = LibraryRepository(LibraryStore(context))
    }
    private suspend fun seed(ref: DocRef): LibraryBookmark {
        repository.visit(snapshot(ref))
        val mark = repository.addBookmark(LibraryBookmark.capture(ReadingBookmark("", ref.copy(),
            "Original note", "Page 3", "page", false, 0, 2, 0)))
        repository.flushPortable()
        return mark
    }
    private fun updatedLibrary(source: DocRef): String {
        val data = JSONObject(portable(source).readText())
        val mark = data.getJSONObject("documents").getJSONObject(source.name).getJSONArray("bookmarks").getJSONObject(0)
        mark.put("title", "Updated on another device")
        mark.put("updatedAt", System.currentTimeMillis() + 1000)
        return data.toString()
    }
    private suspend fun importAt(ref: DocRef, data: String) {
        portable(ref).writeText(data)
        repository.retryPortable(snapshot(ref))
    }

    @Test fun importingNewerOriginalLibraryIntoACopyMustNotStealTheOriginalBookmark() = runBlocking {
        val source = doc("source"); val mark = seed(source)
        val target = doc("copy")
        repository.copyState(snapshot(source), snapshot(target)); repository.flushPortable()
        val copiedId = repository.bookmarkWindow(target.id(), "", 0, 64).single().id
        assertNotEquals(mark.id, copiedId)
        importAt(target, updatedLibrary(source))
        assertEquals("Importing metadata into a copy must not remove bookmarks from the untouched original",
            1, repository.bookmarkCount(source.id(), ""))
        assertEquals(mark.id, repository.bookmarkWindow(source.id(), "", 0, 64).single().id)
        assertEquals("Original note", repository.bookmarkWindow(source.id(), "", 0, 64).single().title)
        val imported = repository.bookmarkWindow(target.id(), "", 0, 64).single()
        assertEquals(copiedId, imported.id)
        assertEquals("Updated on another device", imported.title)
    }

    @Test fun importingOriginalLibraryWithoutAnApplicationCopyKeepsIndependentOwners() = runBlocking {
        val source = doc("source"); val mark = seed(source)
        val target = doc("independent-folder")
        portable(target).writeText(updatedLibrary(source))
        repository.document(snapshot(target))
        assertEquals(1, repository.bookmarkCount(source.id(), ""))
        val imported = repository.bookmarkWindow(target.id(), "", 0, 64).single()
        assertNotEquals(mark.id, imported.id)
        assertEquals("Updated on another device", imported.title)
    }

    @Test fun reimportingTheCopiesOwnLibraryDoesNotAffectTheOriginal() = runBlocking {
        val source = doc("source"); val mark = seed(source)
        val target = doc("copy")
        repository.copyState(snapshot(source), snapshot(target)); repository.flushPortable()
        importAt(target, updatedLibrary(target))
        assertEquals(1, repository.bookmarkCount(source.id(), ""))
        assertEquals(mark.id, repository.bookmarkWindow(source.id(), "", 0, 64).single().id)
        assertEquals(1, repository.bookmarkCount(target.id(), ""))
    }

    @Test fun copiedDocumentHistoryDoesNotAppearOnlyAfterRestart() = runBlocking {
        val source = doc("source"); seed(source)
        val target = doc("copy")
        repository.copyState(snapshot(source), snapshot(target)); repository.flushPortable()
        val before = repository.window(true, "", 0, 64).map { it.id }.toSet()
        restart(); repository.prepareFolder(Uri.fromFile(File(Uri.parse(target.uri).path!!).parentFile).toString(), "")
        val after = repository.window(true, "", 0, 64).map { it.id }.toSet()
        assertEquals("Restart and metadata import must not invent an additional visit to the copy", before, after)
    }

    @Test fun movingTheDocumentKeepsTheBookmarkOwnerWhenPortableDataIsReimported() = runBlocking {
        val source = doc("source"); val mark = seed(source)
        val target = doc("moved")
        repository.relocate(source.id(), snapshot(target)); repository.flushPortable()
        importAt(target, updatedLibrary(target))
        assertEquals(0, repository.bookmarkCount(source.id(), ""))
        val moved = repository.bookmarkWindow(target.id(), "", 0, 64).single()
        assertEquals(mark.id, moved.id)
        assertEquals("Updated on another device", moved.title)
    }
    @Test fun replacingAnAlreadyImportedCopyMustKeepItsBookmarkOwnershipAfterRestart() = runBlocking {
        val source = doc("source"); val original = seed(source)
        val target = doc("copy")
        portable(target).writeText(updatedLibrary(source))
        repository.document(snapshot(target))
        val existing = repository.bookmarkWindow(target.id(), "", 0, 64).single()
        assertNotEquals(original.id, existing.id)
        app.reader404.storage.FileOperations(app.reader404.storage.StorageAccess(context)).copy(
            Uri.parse(source.uri), Uri.fromFile(File(Uri.parse(target.uri).path!!).parentFile),
            source.name, source.mime, false, app.reader404.storage.FileOperations.Collision.REPLACE,
            android.os.CancellationSignal(), {})
        repository.copyState(snapshot(source), snapshot(target)); repository.flushPortable()
        assertEquals(existing.id, repository.bookmarkWindow(target.id(), "", 0, 64).single().id)
        assertEquals(1, repository.bookmarkCount(source.id(), ""))
        restart(); repository.prepareFolder(Uri.fromFile(File(Uri.parse(target.uri).path!!).parentFile).toString(), "")
        println("REPLACED_IMPORTED_COPY originalMarks=${repository.bookmarkCount(source.id(), "")} " +
            "copyMarks=${repository.bookmarkCount(target.id(), "")} " +
            "originalId=$original existingCopyId=${existing.id}")
        assertEquals("Replacing a previously imported copy must not transfer the original's bookmark on restart",
            1, repository.bookmarkCount(source.id(), ""))
    }

    @Test fun deletingACopiedBookmarkKeepsItDeletedWhenOriginalPortableIdsReturn() = runBlocking {
        val source = doc("source"); seed(source)
        val target = doc("copy")
        repository.copyState(snapshot(source), snapshot(target)); repository.flushPortable()
        val copied = repository.bookmarkWindow(target.id(), "", 0, 64).single()
        repository.removeBookmark(copied.id); repository.flushPortable()
        importAt(target, updatedLibrary(source))
        assertEquals(0, repository.bookmarkCount(target.id(), ""))
        assertEquals(1, repository.bookmarkCount(source.id(), ""))
    }

    @Test fun removingADestinationAnnotationRejectsAllPortableAliasesFromRepeatedCopies() = runBlocking {
        val source = doc("source"); seed(source)
        val target = doc("target"); val local = seed(target)
        repository.renameBookmark(local.id, "My destination annotation")
        repository.copyState(snapshot(source), snapshot(target)); repository.flushPortable()
        assertEquals(local.id, repository.bookmarkWindow(target.id(), "", 0, 64).single().id)
        repository.removeBookmark(local.id); repository.flushPortable()
        importAt(target, updatedLibrary(source))
        assertEquals(0, repository.bookmarkCount(target.id(), ""))
        assertEquals(1, repository.bookmarkCount(source.id(), ""))
    }

}
