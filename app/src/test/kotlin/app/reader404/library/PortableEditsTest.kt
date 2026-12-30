package app.reader404.library

import android.content.Context
import android.net.Uri
import app.reader404.storage.DocRef
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class PortableEditsTest {
    private lateinit var context: Context
    private lateinit var scratch: File
    private lateinit var repository: LibraryRepository

    @Before fun start() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        context.deleteDatabase("portable-index.db")
        context.getSharedPreferences("preferences", 0).edit().clear().commit()
        scratch = File(context.cacheDir, "portable-edits-${System.nanoTime()}").apply { mkdirs() }
        repository = LibraryRepository(LibraryStore(context))
    }

    @After fun stop() = runBlocking {
        repository.close(); repository.awaitClosed()
        scratch.deleteRecursively()
        Unit
    }

    private fun doc(name: String = "reader.epub", folder: String = "one"): DocRef {
        val fixture = when (name.substringAfterLast('.')) {
            "png" -> "images/1.png"
            "pdf" -> "pdf/reader.pdf"
            else -> "books/reader2.epub"
        }
        val file = File(File(scratch, folder).apply { mkdirs() }, name)
        File("../testdata/$fixture").copyTo(file, overwrite = true)
        return DocRef(Uri.fromFile(file).toString()).apply {
            this.name = name
            mime = app.reader404.reader.DocumentKind.mime(name)
            if (name.endsWith(".epub")) {
                chmPath = "/OPS/chapters/two.xhtml"; bookAnchor = "paragraph"; bookProgress = .6f
            }
        }
    }

    private fun snapshot(ref: DocRef) = DocumentSnapshot.capture(ref)
    private fun input(ref: DocRef) = File(Uri.parse(ref.uri).path!!)
    private fun file(ref: DocRef) = File(input(ref).parentFile, PortableJson.NAME)
    private fun saved(ref: DocRef) = JSONObject(file(ref).readText())
    private suspend fun current(ref: DocRef) = repository.document(ref.id())!!.restore()
    private suspend fun mark(ref: DocRef) = repository.addBookmark(LibraryBookmark.capture(
        ReadingBookmark("", ref.copy(), "Saved place", "", BookmarkStore.kind(ref), false, 0, 0, 0)))
    private suspend fun restart() {
        repository.close(); repository.awaitClosed()
        repository = LibraryRepository(LibraryStore(context))
    }
    private suspend fun retry(ref: DocRef) { repository.retryPortable(snapshot(current(ref))) }
    private suspend fun seed(ref: DocRef): LibraryBookmark {
        repository.visit(snapshot(ref))
        val mark = mark(ref)
        repository.flushPortable()
        return mark
    }

    @Test fun deletedBookmarksStayDeletedAcrossRestartAndStorageSwitchWithoutRemovingOtherPlaces() = runBlocking {
        val ref = doc(); val removed = seed(ref)
        val other = mark(ref.copy().apply { bookAnchor = "other"; y = 1000f })
        repository.flushPortable()
        val original = file(ref).readText()
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        repository.removeBookmark(removed.id)
        assertEquals(original, file(ref).readText())
        restart()
        repository.setReaderDataLocation(ReaderDataLocation.FOLDERS)
        assertEquals(listOf(other.id), repository.bookmarkWindow(ref.id(), "", 0, 64).map { it.id })
        assertFalse(saved(ref).toString().contains(removed.id))
    }

    @Test fun anOldCopyCannotReviveADeletedIdButNewBookmarksStillMergeAndCanBeAddedAtTheSamePlace() = runBlocking {
        val ref = doc(); val removed = seed(ref)
        val old = saved(ref)
        repository.removeBookmark(removed.id); repository.flushPortable()
        val marks = old.getJSONObject("documents").getJSONObject(ref.name).getJSONArray("bookmarks")
        marks.getJSONObject(0).put("title", "Edited old place").put("updatedAt", System.currentTimeMillis() + 100_000)
        val incoming = PortablePosition.bookmark(removed.restore().copy(id = "new-external-place",
            ref = ref.copy().apply { bookAnchor = "external"; y = 2000f }))
        marks.put(incoming)
        file(ref).writeText(old.toString())
        restart(); repository.document(snapshot(ref))
        val merged = repository.bookmarkWindow(ref.id(), "", 0, 64)
        assertEquals(1, merged.size)
        assertEquals("external", merged.single().document.restore().bookAnchor)
        val added = mark(ref)
        assertNotEquals(removed.id, added.id)
        assertEquals(2, repository.bookmarkCount(ref.id(), ""))
        repository.flushPortable()
        assertFalse(saved(ref).toString().contains(removed.id))
        assertFalse(saved(ref).toString().contains("Edited old place"))
    }

    @Test fun deletedDataIsNotQueuedOrExportedAgainWhileItsDocumentIsMissing() = runBlocking {
        val ref = doc(); val removed = seed(ref)
        val old = file(ref).readText(); val bytes = input(ref).readBytes()
        repository.removeBookmark(removed.id); repository.clearProgress(ref.id()); repository.flushPortable()
        assertTrue(input(ref).delete())
        file(ref).writeText(old)
        retry(ref)
        assertEquals(0, repository.bookmarkCount(ref.id(), ""))
        val book = saved(ref).getJSONObject("documents").getJSONObject(ref.name)
        assertEquals("", book.getJSONObject("progress").getString("chapter"))
        assertEquals(0, book.getJSONObject("chapterProgress").length())
        input(ref).writeBytes(bytes)
        restart(); repository.document(snapshot(ref))
        assertEquals(0, repository.bookmarkCount(ref.id(), ""))
    }

    @Test fun removingOneHistoryEntryKeepsOtherVisitsAndAcceptsAGenuinelyNewerIncomingVisit() = runBlocking {
        val first = doc(); val second = doc("second.pdf")
        repository.visit(snapshot(first)); repository.visit(snapshot(second)); repository.flushPortable()
        val old = saved(first)
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        repository.removeHistory(first.id())
        restart(); repository.setReaderDataLocation(ReaderDataLocation.FOLDERS)
        assertEquals(listOf(second.id()), repository.window(true, "", 0, 64).map { it.id })
        old.put("history", JSONArray().put(JSONObject().put("file", first.name)
            .put("openedAt", System.currentTimeMillis() + 100_000)))
        file(first).writeText(old.toString()); retry(first)
        assertEquals(setOf(first.id(), second.id()), repository.window(true, "", 0, 64).map { it.id }.toSet())
    }

    @Test fun clearingHistoryAcrossFoldersSurvivesRestartAndDoesNotPreventANewLocalVisit() = runBlocking {
        val first = doc(); val second = doc("second.pdf", "two")
        repository.visit(snapshot(first)); repository.visit(snapshot(second)); repository.flushPortable()
        val oldFirst = file(first).readText(); val oldSecond = file(second).readText()
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        repository.clearHistory()
        restart(); repository.setReaderDataLocation(ReaderDataLocation.FOLDERS)
        assertEquals(0, repository.count(true))
        repository.visit(snapshot(current(first))); repository.flushPortable()
        assertEquals(1, repository.count(true))
        file(first).writeText(oldFirst); file(second).writeText(oldSecond)
        restart(); repository.document(snapshot(first)); repository.document(snapshot(second))
        assertEquals(listOf(first.id()), repository.window(true, "", 0, 64).map { it.id })
    }

    @Test fun progressResetRejectsOlderAndUndatedChaptersButAcceptsNewerOnesAndLeavesImagesAlone() = runBlocking {
        val ref = doc(); seed(ref)
        val otherChapter = ref.copy().apply { chmPath = "/OPS/chapters/глава 1.xhtml"; bookAnchor = "first" }
        repository.save(snapshot(otherChapter)); repository.flushPortable()
        val old = saved(ref)
        val chapters = old.getJSONObject("documents").getJSONObject(ref.name).getJSONObject("chapterProgress")
        val future = System.currentTimeMillis() + 100_000
        chapters.getJSONObject(ref.chmPath).put("updatedAt", future)
        file(ref).writeText(old.toString())
        restart(); repository.document(snapshot(ref))
        val image = doc("1.png", "images").apply { pdfZoom = 4f; pdfX = 2.5f }
        repository.visit(snapshot(image))
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        repository.clearProgress(null)
        restart(); repository.setReaderDataLocation(ReaderDataLocation.FOLDERS)
        assertNull(repository.chapter(snapshot(ref), ref.chmPath))
        assertNull(repository.chapter(snapshot(ref), otherChapter.chmPath))
        assertEquals("", current(ref).chmPath)
        assertEquals(2.5f, current(image).pdfX, .001f)
        val data = saved(ref)
        val incoming = data.getJSONObject("documents").getJSONObject(ref.name).getJSONObject("chapterProgress")
        incoming.put("/old-unseen.xhtml", PortablePosition.write(ref.copy().apply { progressUpdatedAt = 0 }))
        incoming.put("/new.xhtml", PortablePosition.write(ref.copy().apply {
            bookAnchor = "new place"; progressUpdatedAt = future + 1
        }))
        file(ref).writeText(data.toString()); retry(ref)
        assertNull(repository.chapter(snapshot(ref), "/old-unseen.xhtml"))
        assertEquals("new place", repository.chapter(snapshot(ref), "/new.xhtml")!!.restore().bookAnchor)
    }

    private suspend fun saveAfterFailedRead(repair: Boolean, reset: Boolean) {
        val ref = doc().apply { y = 51f }
        seed(ref)
        val original = file(ref).readText()
        val before = saved(ref).getJSONArray("history").getJSONObject(0).getLong("openedAt")
        restart()
        file(ref).writeText("{broken")
        repository.document(snapshot(ref))
        assertEquals("error", repository.portable.status.value.phase)
        if (reset) repository.clearProgress(ref.id()) else {
            ref.y = 978f
            repository.visit(snapshot(ref))
        }
        repository.flushPortable()
        assertEquals("{broken", file(ref).readText())
        if (repair) file(ref).writeText(original)
        else assertTrue(file(ref).renameTo(File(file(ref).parentFile, "broken.bak")))
        repository.savePortableFolder()
        assertEquals("saved", repository.portable.status.value.phase)
        val expected = if (reset) 0 else 978
        val data = saved(ref)
        val book = data.getJSONObject("documents").getJSONObject(ref.name)
        assertEquals(expected, book.getJSONObject("progress").getInt("scrollY"))
        val chapters = book.getJSONObject("chapterProgress")
        if (reset) assertEquals(0, chapters.length()) else {
            assertEquals(expected, chapters.getJSONObject(ref.chmPath).getInt("scrollY"))
            assertTrue(data.getJSONArray("history").getJSONObject(0).getLong("openedAt") > before)
        }
        val copy = doc(folder = "other")
        file(ref).copyTo(file(copy))
        assertEquals(expected.toFloat(), repository.document(snapshot(copy))!!.restore().y, 0f)
    }

    @Test fun folderSaveExportsNewProgressAfterMovingAsideABrokenFile() = runBlocking {
        saveAfterFailedRead(repair = false, reset = false)
    }

    @Test fun folderSaveExportsChapterChangesAfterRepair() = runBlocking {
        saveAfterFailedRead(repair = true, reset = false)
    }

    @Test fun folderSaveExportsAResetAfterMovingAsideABrokenFile() = runBlocking {
        saveAfterFailedRead(repair = false, reset = true)
    }

    @Test fun metadataWithoutProgressDoesNotBlockALaterPosition() = runBlocking {
        val ref = doc()
        val header = JSONObject().put("id", "book").put("metadata", JSONObject().put("title", "Title"))
        val data = JSONObject().put("format", "404reader").put("version", 1)
            .put("documents", JSONObject().put(ref.name, header))
        file(ref).writeText(data.toString())
        val first = repository.document(snapshot(ref))!!.restore()
        assertEquals("Title", first.title)
        assertFalse(first.readingPositionKnown)
        repository.savePortableFolder()
        assertFalse(saved(ref).getJSONObject("documents").getJSONObject(ref.name).has("progress"))
        restart()
        header.put("progress", JSONObject().put("chapter", "two.xhtml").put("scrollY", 333).put("updatedAt", 42))
        file(ref).writeText(data.toString())
        val second = repository.document(snapshot(ref))!!.restore()
        assertTrue(second.readingPositionKnown)
        assertEquals("two.xhtml", second.chmPath)
        assertEquals(333f, second.y, 0f)
    }

    @Test fun clearsMadeWhileTheFolderFileIsBrokenSurviveRetryWithoutReplacingTheBrokenFile() = runBlocking {
        val ref = doc(); val removed = seed(ref); val old = file(ref).readText()
        file(ref).writeText("{broken")
        restart(); repository.document(snapshot(ref))
        assertEquals("error", repository.portable.status.value.phase)
        repository.removeBookmark(removed.id); repository.clearHistory(); repository.clearProgress(ref.id())
        repository.flushPortable()
        assertEquals("{broken", file(ref).readText())
        file(ref).writeText(old)
        retry(ref)
        assertEquals(0, repository.bookmarkCount(ref.id(), ""))
        assertEquals(0, repository.count(true))
        assertNull(repository.chapter(snapshot(ref), ref.chmPath))
        assertEquals("", current(ref).bookAnchor)
    }

    @Test fun aMissingGalleryImageCannotExportOldFutureDatedProgressAfterAResetInAnUnavailableFolder() = runBlocking {
        val ref = doc("1.png").apply { pdfZoom = 4f; pdfX = 2.5f }
        repository.visit(snapshot(ref)); repository.flushPortable()
        val old = saved(ref)
        old.getJSONObject("gallery").getJSONObject("position").put("updatedAt", System.currentTimeMillis() + 100_000)
        file(ref).writeText(old.toString())
        restart(); repository.document(snapshot(ref))
        file(ref).writeText("{broken")
        restart(); repository.document(snapshot(ref))
        repository.clearProgress(ref.id())
        assertEquals(0f, current(ref).pdfX, 0f)
        assertTrue(input(ref).delete())
        file(ref).writeText(old.toString()); retry(ref)
        assertEquals(0.0, saved(ref).getJSONObject("gallery").getJSONObject("position").getDouble("horizontalOffset"), 0.0)
    }

    @Test fun copyAndMoveKeepLocalDeletionAndResetIntentAtTheNewLocation() = runBlocking {
        val ref = doc(); val removed = seed(ref); val old = file(ref).readText()
        repository.removeBookmark(removed.id); repository.clearHistory(); repository.clearProgress(ref.id())
        repository.flushPortable()
        val copied = doc(folder = "copied")
        repository.copyState(snapshot(ref), snapshot(copied)); repository.flushPortable()
        file(copied).writeText(old); retry(copied)
        assertEquals(0, repository.bookmarkCount(copied.id(), ""))
        assertNull(repository.chapter(snapshot(copied), ref.chmPath))
        assertEquals(0, repository.count(true))
        val moved = doc(folder = "moved")
        assertTrue(input(ref).delete())
        repository.relocate(ref.id(), snapshot(moved)); repository.flushPortable()
        file(moved).writeText(old); retry(moved)
        assertEquals(0, repository.bookmarkCount(moved.id(), ""))
        assertNull(repository.chapter(snapshot(moved), ref.chmPath))
        assertEquals(0, repository.count(true))
    }

    @Test fun clearCommandsUseCanonicalIdsAndAllowNewReadingAfterReset() = runBlocking {
        val ref = doc(); seed(ref)
        val alias = ref.uri + "#chapter"
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        repository.removeHistory(alias); repository.clearProgress(alias)
        repository.setReaderDataLocation(ReaderDataLocation.FOLDERS)
        assertEquals(0, repository.count(true))
        assertNull(repository.chapter(snapshot(ref), ref.chmPath))
        val next = current(ref).apply { chmPath = ref.chmPath; bookAnchor = "read again"; bookProgress = .3f }
        repository.visit(snapshot(next)); repository.flushPortable()
        restart(); repository.document(snapshot(ref))
        assertEquals(1, repository.count(true))
        assertEquals("read again", repository.chapter(snapshot(ref), ref.chmPath)!!.restore().bookAnchor)
    }
}
