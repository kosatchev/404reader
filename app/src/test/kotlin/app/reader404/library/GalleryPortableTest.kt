package app.reader404.library

import android.content.Context
import android.net.Uri
import app.reader404.formats.ComicFixtures
import app.reader404.reader.DocumentKind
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

/** Regression: actual repository, SQLite, folder files and a clean-device import. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class GalleryPortableTest {
    private lateinit var context: Context
    private lateinit var scratch: File
    private lateinit var repository: LibraryRepository
    @Before fun start() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE); context.deleteDatabase("portable-index.db")
        context.getSharedPreferences("preferences", 0).edit().clear().commit()
        scratch = File(context.cacheDir, "gallery-portable-${System.nanoTime()}").apply { mkdirs() }
        repository = LibraryRepository(LibraryStore(context))
    }
    @After fun stop() = runBlocking {
        repository.close(); repository.awaitClosed(); scratch.deleteRecursively(); Unit
    }
    private fun doc(name: String, folder: File = scratch): DocRef {
        folder.mkdirs()
        val file = File(folder, name)
        File(if (name.endsWith(".png")) "../testdata/images/1.png" else "../testdata/pdf/reader.pdf").copyTo(file)
        return DocRef(Uri.fromFile(file).toString()).apply {
            this.name = name; mime = DocumentKind.mime(name)
            tree = Uri.fromFile(folder).toString(); path = name
        }
    }
    private fun snapshot(ref: DocRef) = DocumentSnapshot.capture(ref)
    private fun reference(ref: DocRef) = DocRef(ref.uri).apply {
        name = ref.name; mime = ref.mime; tree = ref.tree; path = ref.path
    }
    private fun exported() = JSONObject(File(scratch, PortableJson.NAME).readText())
    private suspend fun mark(ref: DocRef) = repository.addBookmark(LibraryBookmark.capture(
        ReadingBookmark("", ref.copy(), "Saved image", "", BookmarkStore.kind(ref), false, 0, 0, 0)))
    private suspend fun freshDevice() {
        repository.close(); repository.awaitClosed()
        assertTrue(context.deleteDatabase(LibraryStore.DATABASE))
        assertTrue(context.deleteDatabase("portable-index.db"))
        repository = LibraryRepository(LibraryStore(context))
    }
    private suspend fun seedBookmarkedOlderImage(): Pair<DocRef, LibraryBookmark> {
        val previous = doc("01.png").apply { pdfZoom = 1.25f }
        repository.visit(snapshot(previous)); val saved = mark(previous)
        val current = doc("02.png").apply {
            pdfZoom = 2f; pageZoomMode = "width2"; pdfOffset = .35f; pdfX = .5f
        }
        repository.visit(snapshot(current)); repository.flushPortable()
        assertEquals(current.name, exported().getJSONObject("gallery").getString("file"))
        assertFalse(exported().getJSONObject("documents").has(current.name))
        // The user is now reading another folder: later saves of that PDF cannot repair this gallery.
        val other = doc("manual.pdf", File(scratch, "another-library"))
        repository.document(snapshot(other)); repository.visit(snapshot(other)); repository.flushPortable()
        return current to saved
    }
    private fun trace(action: String, current: DocRef) {
        val data = exported()
        println("GALLERY_ANNOTATION action=$action expected=${current.name} actual=${data.getJSONObject("gallery").getString("file")} documents=${data.getJSONObject("documents").keys().asSequence().toList()}")
    }

    @Test fun renamingAnOlderImagesBookmarkMustNotReplaceTheCurrentGalleryPosition() = runBlocking {
        val (current, saved) = seedBookmarkedOlderImage()
        repository.renameBookmark(saved.id, "A better bookmark title"); repository.flushPortable()
        trace("rename", current)
        assertEquals("Changing a bookmark title must not select its old image as the last viewed image", current.name,
            exported().getJSONObject("gallery").getString("file"))
    }
    @Test fun removingAnOlderImagesBookmarkMustNotReplaceTheCurrentGalleryPosition() = runBlocking {
        val (current, saved) = seedBookmarkedOlderImage()
        repository.removeBookmark(saved.id); repository.flushPortable()
        trace("remove", current)
        assertEquals("Removing a saved place must not change the gallery reading position", current.name,
            exported().getJSONObject("gallery").getString("file"))
    }
    @Test fun editingAnOlderBookmarkMustNotLoseTheLatestImageZoomOnAnotherDevice() = runBlocking {
        val (current, saved) = seedBookmarkedOlderImage()
        repository.renameBookmark(saved.id, "A better bookmark title"); repository.flushPortable()
        freshDevice()
        val restored = repository.document(snapshot(reference(current)))?.restore()
        println("GALLERY_IMPORTED_ZOOM expected=${current.pdfZoom} restored=${restored?.pdfZoom} documentPresent=${restored != null}")
        assertNotNull("The current gallery position must remain available after transferring the folder", restored)
        assertEquals(current.pdfZoom, restored!!.pdfZoom, 0f)
    }
    @Test fun historyOfUnbookmarkedImagesMustSurviveTheFolderTransfer() = runBlocking {
        val images = (1..3).map { doc("0$it.png") }
        images.forEach { repository.visit(snapshot(it)) }; repository.flushPortable()
        assertEquals(3, repository.count(true))
        val data = exported(); assertEquals(3, data.getJSONArray("history").length())
        assertEquals(0, data.getJSONObject("documents").length())
        freshDevice(); repository.prepareFolder(images.first().tree, "")
        val restored = repository.window(true, "", 0, 64).map { it.id }.toSet()
        println("GALLERY_IMPORTED_HISTORY exported=${data.getJSONArray("history").length()} restored=${restored.size} names=${repository.window(true, "", 0, 64).map { it.name }}")
        assertEquals("Every exported visit must appear in the imported history", images.map { it.id() }.toSet(), restored)
    }

    @Test fun withoutBookmarkEditsTheLatestImagePositionRestoresOnACleanDevice() = runBlocking {
        val (current, _) = seedBookmarkedOlderImage(); freshDevice()
        val restored = repository.document(snapshot(reference(current)))!!.restore()
        assertEquals(2f, restored.pdfZoom, 0f); assertEquals(.35f, restored.pdfOffset, 0f)
        assertEquals(.5f, restored.pdfX, 0f)
    }
    @Test fun regularDocumentHistorySurvivesACleanImport() = runBlocking {
        val documents = (1..3).map { doc("0$it.pdf") }
        documents.forEach { repository.visit(snapshot(it)) }; repository.flushPortable()
        freshDevice(); repository.prepareFolder(documents.first().tree, "")
        assertEquals(documents.map { it.id() }.toSet(), repository.window(true, "", 0, 64).map { it.id }.toSet())
    }

    @Test fun realSolidComicsKeepIndependentPageProgressAndBookmarksAcrossFolderTransfer() = runBlocking {
        val comics = ComicFixtures.SOLID_ARCHIVES.mapIndexed { index, name ->
            val source = File(scratch, name).apply { writeBytes(File("../testdata/comics/$name").readBytes()) }
            DocRef(Uri.fromFile(source).toString()).apply {
                this.name = name; mime = DocumentKind.mime(name)
                tree = Uri.fromFile(scratch).toString(); path = name
                pdfPage = 1 + index % 2; pdfZoom = 1.5f + index; readingPositionKnown = true
            }
        }
        for (comic in comics) {
            repository.visit(snapshot(comic))
            mark(comic)
        }
        repository.flushPortable()
        val data = exported()
        for (comic in comics) assertTrue(data.getJSONObject("documents").has(comic.name))
        freshDevice()
        for (comic in comics) {
            val restored = repository.document(snapshot(reference(comic)))!!.restore()
            assertEquals(comic.id(), restored.id())
            assertEquals(comic.pdfPage, restored.pdfPage)
            assertEquals(comic.pdfZoom, restored.pdfZoom, 0f)
            assertEquals(1, repository.bookmarkCount(restored.id(), ""))
            app.reader404.formats.ComicArchive.open(context, app.reader404.storage.StorageAccess(context),
                Uri.parse(restored.uri)).use { archive ->
                assertArrayEquals(File("../testdata/comics/${archive.pages[restored.pdfPage].name}").readBytes(),
                    File(archive.extract(restored.pdfPage).path!!).readBytes())
            }
        }
        assertTrue(scratch.listFiles()!!.none { it.name.startsWith("comic-") })
    }
    @Test fun internalGalleryHistorySurvivesARepositoryRestart() = runBlocking {
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        val images = (1..3).map { doc("0$it.png") }
        images.forEach { repository.visit(snapshot(it)) }; repository.flushPortable()
        assertFalse(File(scratch, PortableJson.NAME).exists())
        repository.close(); repository.awaitClosed(); repository = LibraryRepository(LibraryStore(context))
        assertEquals(3, repository.count(true))
    }
    @Test fun editingTheCurrentImagesBookmarkKeepsItsCurrentGalleryPosition() = runBlocking {
        val current = doc("01.png").apply { pdfZoom = 2f; pdfX = .5f }
        repository.visit(snapshot(current)); val saved = mark(current)
        repository.renameBookmark(saved.id, "Changed current place"); repository.flushPortable()
        assertEquals(current.name, exported().getJSONObject("gallery").getString("file"))
        assertEquals(2.0, exported().getJSONObject("gallery").getJSONObject("position").getDouble("zoom"), 0.0)
    }
    @Test fun imagesWithIndividualBookmarkRecordsCanRestoreTheirHistory() = runBlocking {
        val images = (1..3).map { doc("0$it.png") }
        images.forEach { repository.visit(snapshot(it)); mark(it) }; repository.flushPortable()
        freshDevice(); repository.prepareFolder(images.first().tree, "")
        assertEquals(images.map { it.id() }.toSet(), repository.window(true, "", 0, 64).map { it.id }.toSet())
    }

    @Test fun importedHistoryMetadataDoesNotBlockALaterReadingPosition() = runBlocking {
        val images = (1..2).map { doc("0$it.png") }
        images.forEach { repository.visit(snapshot(it)) }; repository.flushPortable()
        freshDevice(); repository.prepareFolder(images.first().tree, "")
        val metadata = repository.document(images.first().id())!!.restore()
        assertFalse(metadata.readingPositionKnown)
        repository.close(); repository.awaitClosed()
        val data = exported()
        val progress = PortablePosition.write(images.first().copy().apply { pdfZoom = 3f; progressUpdatedAt = 0 })
        data.getJSONObject("documents").put(images.first().name, JSONObject().put("progress", progress))
        File(scratch, PortableJson.NAME).writeText(data.toString())
        repository = LibraryRepository(LibraryStore(context))
        val restored = repository.document(snapshot(reference(images.first())))!!.restore()
        assertTrue(restored.readingPositionKnown)
        assertEquals(3f, restored.pdfZoom, 0f)
        repository.save(snapshot(restored)); repository.flushPortable()
        assertEquals(2, repository.count(true))
    }
}
