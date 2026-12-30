package app.reader404.library

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import app.reader404.storage.TestFolderProvider
import app.reader404.fixtures.ZimFixture
import app.reader404.formats.OcrCache
import app.reader404.formats.OcrPage
import app.reader404.formats.OcrProfile
import app.reader404.reader.SpreadSettings
import app.reader404.reader.DocumentLoader
import app.reader404.storage.DocRef
import app.reader404.storage.StorageAccess
import app.reader404.storage.FileOperations
import android.os.CancellationSignal
import java.io.File
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29])
internal class PortableLibraryTest {
    private lateinit var context: Context
    private lateinit var scratch: File
    private lateinit var store: LibraryStore
    private lateinit var repository: LibraryRepository
    private val prefs get()=context.getSharedPreferences("preferences",Context.MODE_PRIVATE)
    @Before fun start() {
        context=RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE);context.deleteDatabase("portable-index.db")
        prefs.edit().clear().commit()
        scratch=File(context.cacheDir,"portable-test-${System.nanoTime()}").apply {mkdirs()}
        store=LibraryStore(context);repository=LibraryRepository(store)
    }
    @After fun stop()=runBlocking {
        repository.close();repository.awaitClosed();scratch.deleteRecursively();Unit
    }
    private fun doc(folder: String="one",name: String="book.pdf"): DocRef {
        val dir=File(scratch,folder).apply {mkdirs()}
        val file=File(dir,name).apply {if(!exists()) writeText("Document content")}
        return DocRef(Uri.fromFile(file).toString()).apply {this.name=name;mime="application/pdf"}
    }
    private fun file(ref: DocRef)=File(File(Uri.parse(ref.uri).path!!).parentFile,PortableJson.NAME)
    private fun position(page: Int,time: Long)=JSONObject().put("page",page).put("updatedAt",time)
    private fun root(ref: DocRef,page: Int=7,time: Long=200)=JSONObject().put("format","404reader").put("version",1)
        .put("documents",JSONObject().put(ref.name,JSONObject().put("id","stable-book").put("progress",position(page,time))))
    private fun mark(ref: DocRef,title: String="Local")=LibraryBookmark.capture(
        ReadingBookmark("",ref.copy(),title,"Page 3","page",false,0,3,0))
    private suspend fun restart() {
        repository.close();repository.awaitClosed();store=LibraryStore(context);repository=LibraryRepository(store)
    }
    @Test fun internalStorageCreatesNoFolderFilesAndSurvivesRestartAndCacheCleanup()=runBlocking {
        val ref=doc().apply {pdfPage=8;chmPath="/chapter.html";bookAnchor="paragraph"}
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        repository.visit(DocumentSnapshot.capture(ref));repository.addBookmark(mark(ref))
        val ocr="{\"text\":\"Saved inside the app\",\"words\":[]}"
        repository.portable.ocrWrite(DocumentSnapshot.capture(ref),"hash",OcrProfile.BEST,"revision",8,ocr,OcrCache.epoch())
        repository.barrier();repository.flushPortable()
        assertFalse(file(ref).exists());assertEquals("internal",repository.portable.status.value.phase)
        restart();OcrCache.clear(context)
        assertEquals(8,repository.document(DocumentSnapshot.capture(ref))!!.restore().pdfPage)
        assertEquals(1,repository.bookmarkCount(ref.id(),""));assertEquals(1,repository.count(true))
        assertEquals("paragraph",repository.chapter(DocumentSnapshot.capture(ref),"/chapter.html")!!.restore().bookAnchor)
        assertEquals("Saved inside the app",repository.portable.ocrRead(ref,"hash",OcrProfile.BEST,"revision",8)?.text)
        assertFalse(file(ref).exists())
    }
    @Test fun switchingBackToFoldersKeepsNewProgressSettingsOcrAndAllBookmarks()=runBlocking {
        val ref=doc().apply {pdfPage=1}
        repository.document(DocumentSnapshot.capture(ref));repository.visit(DocumentSnapshot.capture(ref));repository.addBookmark(mark(ref))
        val oldOcr="{\"text\":\"Old OCR\",\"words\":[]}"
        repository.portable.ocrWrite(DocumentSnapshot.capture(ref),"hash",OcrProfile.FAST,"r",0,oldOcr,OcrCache.epoch())
        repository.barrier();repository.flushPortable()
        val original=file(ref).readBytes()
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        ref.pdfPage=9;repository.save(DocumentSnapshot.capture(ref));repository.addBookmark(mark(ref,"New"))
        SpreadSettings.choose(prefs,ref.id(),SpreadSettings.Configuration(SpreadSettings.Method.AUTO,SpreadSettings.Order.RIGHT))
        repository.save(DocumentSnapshot.capture(ref))
        repository.portable.ocrWrite(DocumentSnapshot.capture(ref),"hash",OcrProfile.FAST,"r",0,
            "{\"text\":\"New OCR\",\"words\":[]}",OcrCache.epoch())
        repository.barrier();repository.flushPortable();assertArrayEquals(original,file(ref).readBytes())
        restart()
        assertEquals(9,repository.document(DocumentSnapshot.capture(ref))!!.restore().pdfPage)
        repository.setReaderDataLocation(ReaderDataLocation.FOLDERS)
        val book=JSONObject(file(ref).readText()).getJSONObject("documents").getJSONObject(ref.name)
        assertEquals(10,book.getJSONObject("progress").getInt("page"));assertEquals(2,book.getJSONArray("bookmarks").length())
        assertEquals("auto",book.getJSONObject("settings").getJSONObject("spreads").getString("method"))
        assertEquals("New OCR",repository.portable.ocrRead(ref,"hash",OcrProfile.FAST,"r",0)?.text)
        assertEquals(SpreadSettings.Method.AUTO,SpreadSettings.configuration(prefs,SpreadSettings.DOCUMENTS,ref.id()).method)
    }
    @Test fun internalStorageDoesNotReadAnExistingBrokenFolderFile()=runBlocking {
        val ref=doc().apply {pdfPage=5}
        file(ref).writeText("{not a library file")
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        repository.document(DocumentSnapshot.capture(ref));repository.visit(DocumentSnapshot.capture(ref));repository.flushPortable()
        assertEquals("internal",repository.portable.status.value.phase)
        assertEquals("{not a library file",file(ref).readText())
        repository.setReaderDataLocation(ReaderDataLocation.FOLDERS)
        assertEquals("error",repository.portable.status.value.phase)
        assertEquals(5,repository.document(ref.id())!!.restore().pdfPage)
        assertEquals("{not a library file",file(ref).readText())
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        ref.pdfPage=6;repository.save(DocumentSnapshot.capture(ref));repository.flushPortable()
        assertEquals("internal",repository.portable.status.value.phase)
        assertEquals(6,repository.document(ref.id())!!.restore().pdfPage)
    }
    @Test fun internalStorageWorksWithReadOnlyFolders()=runBlocking {
        val ref=doc();val parent=file(ref).parentFile!!
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        assertTrue(parent.setWritable(false,false))
        try {
            repository.visit(DocumentSnapshot.capture(ref));repository.addBookmark(mark(ref));repository.flushPortable()
            assertEquals("internal",repository.portable.status.value.phase)
            assertFalse(file(ref).exists());assertEquals(1,repository.bookmarkCount(ref.id(),""))
        } finally {parent.setWritable(true,true)}
    }
    @Test fun singleDocumentUrisKeepOcrWithoutAccessToTheirParent()=runBlocking {
        val ref=DocRef("content://opaque.documents/document/one").apply {name="report.pdf";mime="application/pdf";pdfPage=3}
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        repository.document(DocumentSnapshot.capture(ref));repository.visit(DocumentSnapshot.capture(ref));repository.addBookmark(mark(ref))
        repository.portable.ocrWrite(DocumentSnapshot.capture(ref),"hash",OcrProfile.FAST,"r",3,
            "{\"text\":\"Opaque PDF text\",\"words\":[]}",OcrCache.epoch())
        repository.barrier();repository.flushPortable();restart();OcrCache.clear(context)
        assertEquals(3,repository.document(DocumentSnapshot.capture(ref))!!.restore().pdfPage)
        assertEquals("report.pdf",repository.portableFolderInfo()!!.label)
        assertEquals("Opaque PDF text",repository.portable.ocrRead(ref,"hash",OcrProfile.FAST,"r",3)?.text)
        repository.setReaderDataLocation(ReaderDataLocation.FOLDERS)
        assertEquals("unavailable",repository.portable.status.value.phase)
        assertEquals(1,repository.bookmarkCount(ref.id(),""))
        assertEquals("Opaque PDF text",repository.portable.ocrRead(ref,"hash",OcrProfile.FAST,"r",3)?.text)
    }
    @Test fun dataLocationIsDeviceSpecificAndNeverAppliedFromProfiles()=runBlocking {
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        val profile=PortableSettings.profile(prefs)
        assertFalse(profile.toString().contains(ReaderDataLocation.KEY))
        profile.getJSONObject("application").put(ReaderDataLocation.KEY,ReaderDataLocation.FOLDERS.id)
        repository.applyPortableProfile(profile.toString())
        assertEquals(ReaderDataLocation.INTERNAL,ReaderDataLocation.selected(prefs))
    }
    @Test fun switchingBeforeAQueuedSavePreventsExternalFlushOnClose()=runBlocking {
        val ref=doc()
        val write=repository.persist(DocumentSnapshot.capture(ref),visit=true)
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL);write.await()
        restart()
        assertFalse(file(ref).exists());assertNotNull(repository.document(ref.id()))
        repository.setReaderDataLocation(ReaderDataLocation.FOLDERS)
        assertTrue(file(ref).exists())
    }
    @Test fun internalCopiesAndMovesKeepStateWithoutCreatingFolderFiles()=runBlocking {
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        val ref=doc().apply {pdfPage=4}
        repository.visit(DocumentSnapshot.capture(ref));repository.addBookmark(mark(ref))
        val copy=doc("internal-copy")
        repository.copyState(DocumentSnapshot.capture(ref),DocumentSnapshot.capture(copy))
        val moved=doc("internal-move")
        repository.relocate(ref.id(),DocumentSnapshot.capture(moved));repository.flushPortable()
        assertFalse(file(ref).exists());assertFalse(file(copy).exists());assertFalse(file(moved).exists())
        assertEquals(4,repository.document(copy.id())!!.restore().pdfPage)
        assertEquals(1,repository.bookmarkCount(moved.id(),""));assertEquals(1,repository.bookmarkCount(copy.id(),""))
        repository.setReaderDataLocation(ReaderDataLocation.FOLDERS)
        assertTrue(file(copy).exists());assertTrue(file(moved).exists())
        assertEquals(1,JSONObject(file(moved).readText()).getJSONObject("documents").getJSONObject(moved.name).getJSONArray("bookmarks").length())
    }
    @Test fun openingTheSameSafDocumentDirectlyKeepsTheFolderAndItsPendingBookmarks()=runBlocking {
        val local = doc()
        val sidecar = file(local)
        val root = TestFolderProvider.install(context, sidecar.parentFile!!)
        val id = "root/" + local.name
        val inFolder = DocRef(DocumentsContract.buildDocumentUriUsingTree(root, id).toString()).apply {
            tree = root.toString(); name = local.name; path = name; mime = local.mime; pdfPage = 6
        }
        val direct = DocRef(DocumentsContract.buildDocumentUri(root.authority, id).toString()).apply {
            name = local.name; mime = local.mime; pdfPage = 8
        }
        assertEquals(inFolder.id(), direct.id())
        repository.document(DocumentSnapshot.capture(inFolder))
        repository.visit(DocumentSnapshot.capture(inFolder))
        repository.flushPortable()
        fun entry() = JSONObject(sidecar.readText()).getJSONObject("documents").getJSONObject(local.name)
        val originalId = entry().getString("id")
        repository.addBookmark(mark(inFolder))
        repository.document(DocumentSnapshot.capture(direct))
        repository.visit(DocumentSnapshot.capture(direct))
        repository.flushPortable()
        assertEquals(1, entry().getJSONArray("bookmarks").length())
        assertEquals(1, JSONObject(sidecar.readText()).getJSONArray("history").length())
        assertEquals(originalId, entry().getString("id"))
        assertEquals(7, entry().getJSONObject("progress").getInt("page"))
        assertEquals(8, repository.document(direct.id())!!.restore().pdfPage)
        val saved = repository.document(DocumentSnapshot.capture(inFolder))!!.restore()
        inFolder.copyProgress(saved)
        repository.visit(DocumentSnapshot.capture(inFolder))
        repository.flushPortable()
        assertEquals(originalId, entry().getString("id"))
        assertEquals(9, entry().getJSONObject("progress").getInt("page"))
        assertEquals(1, entry().getJSONArray("bookmarks").length())
    }

    @Test fun attachingAParentFolderTransfersSingleDocumentOcrAndBookmarks()=runBlocking {
        val ref=DocRef("content://opaque.documents/document/two").apply {name="report.pdf";mime="application/pdf";pdfPage=2}
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        repository.document(DocumentSnapshot.capture(ref));repository.visit(DocumentSnapshot.capture(ref));repository.addBookmark(mark(ref))
        repository.portable.ocrWrite(DocumentSnapshot.capture(ref),"hash",OcrProfile.BEST,"r",2,
            "{\"text\":\"Retained OCR\",\"words\":[]}",OcrCache.epoch())
        repository.barrier()
        val physical=doc("attached",ref.name)
        val attached=ref.copy().apply {tree=Uri.fromFile(file(physical).parentFile).toString();path=name}
        repository.save(DocumentSnapshot.capture(attached))
        assertEquals("Retained OCR",repository.portable.ocrRead(attached,"hash",OcrProfile.BEST,"r",2)?.text)
        repository.setReaderDataLocation(ReaderDataLocation.FOLDERS)
        assertEquals(1,JSONObject(file(physical).readText()).getJSONObject("documents").getJSONObject(ref.name).getJSONArray("bookmarks").length())
        assertEquals(1,repository.bookmarkCount(ref.id(),""))
    }
    @Test fun zimHistoryAndBookmarksSurviveRestartFolderTransferAndArchiveReplacement() = runBlocking {
        fun archive(folder: String) = doc(folder, "dictionary.zim").apply { mime = "application/x-zim" }
        fun path(ref: DocRef) = File(Uri.parse(ref.uri).path!!)
        fun prepare(ref: DocRef) = DocumentLoader(context, StorageAccess(context), store, { _, _ -> error("PDF") })
            .prepare(ref, 1, null)
        val source = archive("original").apply {
            chmPath = "C/" + ZimFixture.SECOND
            fragment = "part"
            x = 7f
            y = 321f
            bookProgress = .25f
            overallProgress = .25f
        }
        ZimFixture.write(path(source), true, true)
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        repository.visit(DocumentSnapshot.capture(source))
        repository.addBookmark(LibraryBookmark.capture(
            ReadingBookmark("", source.copy(), "ZIM second", "25%", "text", false, 0, 0, 0)))
        repository.flushPortable()
        assertFalse(file(source).exists())
        restart()
        suspend fun checkSaved(ref: DocRef) {
            val stored = repository.document(DocumentSnapshot.capture(ref))!!.restore()
            val mark = repository.bookmarkWindow(ref.id(), "", 0, 2).single().restore()
            assertEquals("ZIM second", mark.title)
            for (saved in listOf(stored, mark.ref)) {
                assertEquals(ref.id(), saved.id())
                val prepared = prepare(saved)
                try {
                    assertFalse(prepared.missingZimPosition)
                    assertEquals(source.chmPath, prepared.ref.chmPath)
                    assertEquals("part", prepared.ref.fragment)
                    assertEquals(321f, prepared.ref.y)
                    assertEquals(7f, prepared.ref.x)
                    assertEquals(.25f, prepared.ref.overallProgress)
                } finally { prepared.discard() }
            }
        }
        checkSaved(source)
        repository.setReaderDataLocation(ReaderDataLocation.FOLDERS)
        repository.flushPortable()
        assertFalse(file(source).readText().contains(scratch.path))
        val moved = archive("another")
        path(source).copyTo(path(moved), overwrite = true)
        file(source).copyTo(file(moved))
        restart()
        checkSaved(moved)
        ZimFixture.write(path(moved), false, true)
        val before = repository.bookmarkWindow(moved.id(), "", 0, 2).single().restore()
        val replacement = prepare(before.ref)
        try {
            assertTrue(replacement.missingZimPosition)
            assertEquals("A/dir/home.html", replacement.ref.chmPath)
            assertEquals("", replacement.ref.fragment)
            assertEquals(0f, replacement.ref.y)
            repository.visit(DocumentSnapshot.capture(replacement.ref))
        } finally { replacement.discard() }
        repository.flushPortable()
        restart()
        val after = repository.bookmarkWindow(moved.id(), "", 0, 2).single().restore()
        assertEquals(before.id, after.id)
        assertEquals(source.chmPath, after.ref.chmPath)
        assertEquals("part", after.ref.fragment)
    }

    @Test fun copiedFolderRestoresLogicalPagesBookmarksChaptersHistoryAndSettings()=runBlocking {
        val ref=doc().apply {pdfPage=11;pageHalf=1;chmPath="/chapter2.html";bookAnchor="paragraph42"}
        SpreadSettings.choose(prefs,ref.id(),SpreadSettings.Configuration(SpreadSettings.Method.AUTO,SpreadSettings.Order.RIGHT))
        repository.visit(DocumentSnapshot.capture(ref))
        repository.addBookmark(mark(ref))
        repository.flushPortable()
        val original=JSONObject(file(ref).readText())
        val text=original.toString()
        assertFalse(text.contains("file://"));assertFalse(text.contains("content://"));assertFalse(text.contains(scratch.path))
        assertEquals(12,original.getJSONObject("documents").getJSONObject(ref.name).getJSONObject("progress").getInt("page"))
        val next=doc("two")
        file(ref).copyTo(file(next))
        val restored=repository.document(DocumentSnapshot.capture(next))!!.restore()
        assertEquals(11,restored.pdfPage);assertEquals(1,restored.pageHalf)
        assertEquals("paragraph42",restored.bookAnchor)
        assertEquals(1,repository.bookmarkCount(next.id(),""))
        assertEquals(2,repository.count(true))
        assertEquals("paragraph42",repository.chapter(DocumentSnapshot.capture(next),"/chapter2.html")!!.restore().bookAnchor)
        assertEquals(SpreadSettings.Method.AUTO,SpreadSettings.configuration(prefs,SpreadSettings.DOCUMENTS,next.id()).method)
    }
    @Test fun reopeningAndMergingNeverDuplicatesBookmarks()=runBlocking {
        val ref=doc()
        repository.visit(DocumentSnapshot.capture(ref));repository.addBookmark(mark(ref));repository.flushPortable()
        val publicId=JSONObject(file(ref).readText()).getJSONObject("documents").getJSONObject(ref.name).getJSONArray("bookmarks").getJSONObject(0).getString("id")
        restart()
        repository.document(DocumentSnapshot.capture(ref));repository.flushPortable()
        assertEquals(1,repository.bookmarkCount(ref.id(),""))
        repository.addBookmark(mark(ref.copy().apply {pdfPage=5},"Another"));repository.flushPortable();restart()
        repository.document(DocumentSnapshot.capture(ref));repository.flushPortable()
        assertEquals(2,repository.bookmarkCount(ref.id(),""))
        val ids=JSONObject(file(ref).readText()).getJSONObject("documents").getJSONObject(ref.name).getJSONArray("bookmarks")
        assertTrue((0 until ids.length()).map {ids.getJSONObject(it).getString("id")}.contains(publicId))
    }
    @Test fun mergeChoosesNewerProgressAndUnionsLocalAndImportedBookmarks()=runBlocking {
        val ref=doc().apply {pdfPage=2;progressUpdatedAt=100}
        store.save(ref);store.places.addPage(ref,2)
        val data=root(ref)
        data.getJSONObject("documents").getJSONObject(ref.name).put("bookmarks",JSONArray().put(JSONObject()
            .put("id","remote-mark").put("title","Remote").put("createdAt",150).put("position",position(8,150))))
        file(ref).writeText(data.toString())
        assertEquals(6,repository.document(DocumentSnapshot.capture(ref))!!.restore().pdfPage)
        assertEquals(2,repository.bookmarkCount(ref.id(),""))
        repository.flushPortable()
    }
    @Test fun olderOrUndatedImportDoesNotResetExistingLocalProgress()=runBlocking {
        for((folder,localTime) in listOf("newer" to 500L,"undated" to 0L)) {
            val ref=doc(folder).apply {pdfPage=30;progressUpdatedAt=localTime}
            store.save(ref);file(ref).writeText(root(ref).toString())
            assertEquals(30,repository.document(DocumentSnapshot.capture(ref))!!.restore().pdfPage)
        }
    }
    @Test fun malformedOrFutureFilesLeaveBothExistingDataAndFileUntouched()=runBlocking {
        for((folder,content) in listOf("bad" to "{broken","future" to "{\"format\":\"404reader\",\"version\":99,\"documents\":{}}")) {
            val ref=doc(folder).apply {pdfPage=14}
            store.save(ref);store.places.addPage(ref,3);file(ref).writeText(content)
            repository.document(DocumentSnapshot.capture(ref));repository.save(DocumentSnapshot.capture(ref));repository.flushPortable()
            assertEquals(content,file(ref).readText());assertEquals(1,repository.bookmarkCount(ref.id(),""))
            assertEquals(14,repository.document(ref.id())!!.restore().pdfPage)
            assertEquals("error",repository.portable.status.value.phase)
        }
    }
    @Test fun jsonPropertyOrderIsIrrelevantAndUnknownAnnotationsSurvive()=runBlocking {
        val ref=doc();val data=root(ref)
        val reordered=JSONObject().put("documents",data.get("documents")).put("annotations",JSONObject().put("future",true))
            .put("version",1).put("format","404reader")
        file(ref).writeText(reordered.toString())
        assertEquals(6,repository.document(DocumentSnapshot.capture(ref))!!.restore().pdfPage)
        repository.save(DocumentSnapshot.capture(ref));repository.flushPortable()
        assertTrue(JSONObject(file(ref).readText()).getJSONObject("annotations").getBoolean("future"))
    }
    @Test fun maliciousRelativeNamesRollBackTheWholeImport()=runBlocking {
        val ref=doc();val data=root(ref)
        data.getJSONObject("documents").put("../outside.pdf",JSONObject().put("progress",position(2,5)))
        val text=data.toString();file(ref).writeText(text)
        assertNull(repository.document(DocumentSnapshot.capture(ref)))
        assertEquals("error",repository.portable.status.value.phase);assertEquals(text,file(ref).readText())
    }
    @Test fun profileIsManualAndIgnoresUnknownKeysAndIncorrectTypes()=runBlocking {
        val ref=doc();prefs.edit().putInt("theme",1).commit()
        val profile=JSONObject().put("application",JSONObject().put("theme",2).put("last","file:///foreign").put("autohide","broken"))
            .put("formats",JSONObject().put("image_preload_screens",3))
        file(ref).writeText(root(ref).put("profile",profile).toString())
        repository.document(DocumentSnapshot.capture(ref))
        assertEquals(1,prefs.getInt("theme",0))
        repository.visit(DocumentSnapshot.capture(ref));repository.flushPortable()
        assertEquals(2,JSONObject(file(ref).readText()).getJSONObject("profile").getJSONObject("application").getInt("theme"))
        repository.applyPortableProfile(profile.toString())
        assertEquals(2,prefs.getInt("theme",0));assertEquals(3,prefs.getInt("image_preload_screens",0))
        assertFalse(prefs.contains("last"));assertFalse(prefs.getBoolean("autohide",false))
    }
    @Test fun savedOcrForBothProfilesSurvivesFolderCopyAndCacheEviction()=runBlocking {
        val ref=doc();repository.visit(DocumentSnapshot.capture(ref))
        val page="{\"text\":\"Useful text\",\"words\":[]}"
        for(profile in OcrProfile.entries) repository.portable.ocrWrite(DocumentSnapshot.capture(ref),"fingerprint",profile,"revision",11,page,OcrCache.epoch())
        repository.barrier();repository.flushPortable()
        val next=doc("ocr-copy");file(ref).copyTo(file(next))
        repository.document(DocumentSnapshot.capture(next))
        OcrCache.clear(context)
        for(profile in OcrProfile.entries) assertEquals("Useful text",repository.portable.ocrRead(next,"fingerprint",profile,"revision",11)?.text)
        assertNull(repository.portable.ocrRead(next,"different",OcrProfile.FAST,"revision",11))
    }
    @Test fun galleryMetadataDoesNotGrowWithEveryImageInAHugeFolder()=runBlocking {
        val ref=doc(name="1.jpg").apply {mime="image/jpeg"}
        val dir=File(Uri.parse(ref.uri).path!!).parentFile!!
        repeat(3000) {File(dir,"${it+2}.jpg").writeBytes(byteArrayOf())}
        repeat(80) {n ->
            val next=DocRef(Uri.fromFile(File(dir,"${n+1}.jpg")).toString()).apply {name="${n+1}.jpg";mime="image/jpeg"}
            repository.save(DocumentSnapshot.capture(next))
        }
        repository.flushPortable()
        val data=JSONObject(file(ref).readText())
        assertEquals(0,data.getJSONObject("documents").length());assertTrue(file(ref).length()<16000)
        assertEquals("80.jpg",data.getJSONObject("gallery").getString("file"))
    }
    @Test fun explicitProgressAndHistoryClearingAreWrittenWithoutDeletingBookmarks()=runBlocking {
        val ref=doc().apply {pdfPage=23;chmPath="/chapter.html"}
        repository.visit(DocumentSnapshot.capture(ref));repository.addBookmark(mark(ref));repository.flushPortable()
        repository.clearProgress(ref.id());repository.clearHistory();repository.flushPortable()
        val data=JSONObject(file(ref).readText());val book=data.getJSONObject("documents").getJSONObject(ref.name)
        assertEquals(1,book.getJSONObject("progress").getInt("page"));assertEquals(0,book.getJSONObject("chapterProgress").length())
        assertEquals(1,book.getJSONArray("bookmarks").length());assertEquals(0,data.getJSONArray("history").length())
    }
    @Test fun copyingStateGivesIndependentBookmarksAndMovingKeepsTheOriginalIds()=runBlocking {
        val source=doc().apply {pdfPage=17}
        repository.visit(DocumentSnapshot.capture(source));val mark=repository.addBookmark(mark(source));repository.flushPortable()
        val copy=doc("copy")
        repository.copyState(DocumentSnapshot.capture(source),DocumentSnapshot.capture(copy));repository.flushPortable()
        val copied=repository.bookmarkWindow(copy.id(),"",0,64).single()
        assertNotEquals(mark.id,copied.id);assertEquals(17,repository.document(copy.id())!!.restore().pdfPage)
        val moved=doc("moved")
        repository.relocate(source.id(),DocumentSnapshot.capture(moved));repository.flushPortable()
        assertEquals(mark.id,repository.bookmarkWindow(moved.id(),"",0,64).single().id)
        assertFalse(JSONObject(file(source).readText()).getJSONObject("documents").has(source.name))
        assertEquals(1,JSONObject(file(moved).readText()).getJSONObject("documents").getJSONObject(moved.name).getJSONArray("bookmarks").length())
    }
    @Test fun replacingACopiedFileKeepsOneIndependentBookmarkInBothStorageModes()=runBlocking {
        for(location in ReaderDataLocation.entries) {
            repository.setReaderDataLocation(location)
            val source=doc("copy-source-${location.id}").apply {pdfPage=17}
            val target=doc("copy-target-${location.id}")
            repository.visit(DocumentSnapshot.capture(source))
            val original=repository.addBookmark(mark(source))
            val operations=FileOperations(StorageAccess(context))
            var copiedId=""
            repeat(2) {pass ->
                operations.copy(Uri.parse(source.uri),Uri.fromFile(file(target).parentFile),source.name,source.mime,
                    false,FileOperations.Collision.REPLACE,CancellationSignal()) {}
                repository.copyState(DocumentSnapshot.capture(source),DocumentSnapshot.capture(target))
                repository.flushPortable()
                val copied=repository.bookmarkWindow(target.id(),"",0,64).single()
                if(pass==0) copiedId=copied.id else assertEquals(copiedId,copied.id)
                assertNotEquals(original.id,copied.id)
                assertEquals(original.created,copied.created)
                assertEquals(17,copied.restore().ref.pdfPage)
            }
            assertEquals(File(Uri.parse(source.uri).path!!).readText(),File(Uri.parse(target.uri).path!!).readText())
        }
    }
    @Test fun repeatedCopiesKeepDestinationAnnotationsAndAddNewSourceBookmarks()=runBlocking {
        val source=doc("annotation-source").apply {pdfPage=17}
        val target=doc("annotation-target")
        repository.visit(DocumentSnapshot.capture(source))
        repository.addBookmark(mark(source,"Source"))
        val local=repository.addBookmark(mark(target.copy().apply {pdfPage=42},"Local"))
        repository.copyState(DocumentSnapshot.capture(source),DocumentSnapshot.capture(target))
        val copied=repository.bookmarkWindow(target.id(),"",0,64).single {it.id!=local.id}
        repository.renameBookmark(copied.id,"My annotation")
        repository.addBookmark(mark(source.copy().apply {pdfPage=5},"New source bookmark"))
        repository.copyState(DocumentSnapshot.capture(source),DocumentSnapshot.capture(target))
        repository.copyState(DocumentSnapshot.capture(source),DocumentSnapshot.capture(target))
        repository.flushPortable()
        val marks=repository.bookmarkWindow(target.id(),"",0,64)
        assertEquals(3,marks.size)
        assertEquals("Local",marks.single {it.id==local.id}.title)
        assertEquals("My annotation",marks.single {it.id==copied.id}.title)
        assertEquals("New source bookmark",marks.single {it.document.restore().pdfPage==5}.title)
        assertEquals(3,JSONObject(file(target).readText()).getJSONObject("documents")
            .getJSONObject(target.name).getJSONArray("bookmarks").length())
    }
    @Test fun repeatedCopiesKeepDistinctSpreadHalves()=runBlocking {
        val source=doc("spread-copy-source").apply {pdfPage=12}
        val target=doc("spread-copy-target")
        repository.visit(DocumentSnapshot.capture(source))
        for(half in 1..2) repository.addBookmark(mark(source.copy().apply {
            pageHalf=half;pageHalfOrder=half-1
        },"Half $half"))
        repeat(2) {repository.copyState(DocumentSnapshot.capture(source),DocumentSnapshot.capture(target))}
        val marks=repository.bookmarkWindow(target.id(),"",0,64)
        assertEquals(2,marks.size)
        assertEquals(setOf(1,2),marks.map {it.document.restore().pageHalf}.toSet())
    }
    @Test fun readOnlyFolderKeepsOriginalFileAndPendingChangesUntilRetry()=runBlocking {
        val ref=doc();repository.visit(DocumentSnapshot.capture(ref));repository.flushPortable()
        val original=file(ref).readText();val dir=file(ref).parentFile!!
        assertTrue(dir.setWritable(false,false))
        try {
            ref.pdfPage=9;repository.save(DocumentSnapshot.capture(ref));repository.flushPortable()
            assertEquals("error",repository.portable.status.value.phase)
            assertEquals(original,file(ref).readText());assertEquals(9,repository.document(ref.id())!!.restore().pdfPage)
        } finally {assertTrue(dir.setWritable(true,true))}
        repository.flushPortable()
        assertEquals(10,JSONObject(file(ref).readText()).getJSONObject("documents").getJSONObject(ref.name).getJSONObject("progress").getInt("page"))
    }
    @Test fun externallyUpdatedFileIsMergedBeforePendingLocalChangesAreSaved()=runBlocking {
        val ref=doc();repository.visit(DocumentSnapshot.capture(ref));repository.addBookmark(mark(ref));repository.flushPortable()
        val data=JSONObject(file(ref).readText());val book=data.getJSONObject("documents").getJSONObject(ref.name)
        book.getJSONArray("bookmarks").put(JSONObject().put("id","new-remote").put("title","Remote")
            .put("createdAt",System.currentTimeMillis()+1000).put("position",position(42,1)))
        file(ref).writeText(data.toString())
        ref.pdfPage=4;repository.save(DocumentSnapshot.capture(ref));repository.flushPortable()
        assertEquals(2,repository.bookmarkCount(ref.id(),""))
        assertEquals(5,JSONObject(file(ref).readText()).getJSONObject("documents").getJSONObject(ref.name).getJSONObject("progress").getInt("page"))
    }
    @Test fun documentsCopiedAfterMetadataCanBeRestoredWithoutRestartingTheApp()=runBlocking {
        val first=doc(name="first.pdf");val missing=doc(name="later.pdf")
        val data=root(missing)
        data.getJSONObject("documents").getJSONObject(missing.name).put("bookmarks",JSONArray().put(JSONObject()
            .put("id","later-mark").put("title","Later").put("position",position(3,20))))
        File(Uri.parse(missing.uri).path!!).delete();file(first).writeText(data.toString())
        repository.document(DocumentSnapshot.capture(first))
        File(Uri.parse(missing.uri).path!!).writeText("Arrived later")
        assertEquals(6,repository.document(DocumentSnapshot.capture(DocRef(missing.uri)))!!.restore().pdfPage)
        assertEquals(1,repository.bookmarkCount(missing.id(),""))
        repository.save(DocumentSnapshot.capture(missing));repository.flushPortable()
        assertEquals(1,JSONObject(file(first).readText()).getJSONObject("documents").getJSONObject(missing.name).getJSONArray("bookmarks").length())
    }
    @Test fun multipleLargeOcrPagesStreamIndependentlyAndAllowReorderedFingerprint()=runBlocking {
        val ref=doc();val pages=JSONObject();val text="Useful recognized paragraph. ".repeat(2500)
        repeat(40) {page ->pages.put((page+1).toString(),JSONObject().put("best",JSONObject().put("revision","r1")
            .put("result",JSONObject().put("text",text).put("words",JSONArray()))))}
        val data=root(ref).put("ocr",JSONObject().put(ref.name,JSONObject().put("pages",pages).put("fingerprint","hash")))
        file(ref).writeText(data.toString());assertTrue(file(ref).length()>PortableJson.MAX_RECORD)
        repository.document(DocumentSnapshot.capture(ref))
        assertEquals(text,repository.portable.ocrRead(ref,"hash",OcrProfile.BEST,"r1",39)?.text)
        repository.save(DocumentSnapshot.capture(ref));repository.flushPortable()
        val saved=JSONObject(file(ref).readText()).getJSONObject("ocr").getJSONObject(ref.name).getJSONObject("pages")
        assertEquals(40,saved.length());assertEquals(text,saved.getJSONObject("40").getJSONObject("best").getJSONObject("result").getString("text"))
    }
    @Test fun chapterProgressIsMergedIndependentlyOfTheLastOpenedPosition()=runBlocking {
        val ref=doc(name="book.epub")
        val book=root(ref).getJSONObject("documents").getJSONObject(ref.name)
        book.put("progress",position(1,100).put("chapter","/one.html").put("anchor","old"))
            .put("chapterProgress",JSONObject().put("/one.html",position(1,500).put("anchor","new")))
        file(ref).writeText(JSONObject().put("format","404reader").put("version",1)
            .put("documents",JSONObject().put(ref.name,book)).toString())
        repository.document(DocumentSnapshot.capture(ref))
        assertEquals("old",repository.document(ref.id())!!.restore().bookAnchor)
        assertEquals("new",repository.chapter(DocumentSnapshot.capture(ref),"/one.html")!!.restore().bookAnchor)
    }
    @Test fun providerChangingMetadataNameRollsBackBeforeRemovingTheOriginal() {
        val ref=doc();val metadata=file(ref).apply {writeText("original metadata")}
        val source=File(scratch,"replacement.json").apply {writeText("replacement metadata")}
        val operations=object:FileOperations(StorageAccess(context)) {
            override fun rename(source: Uri,name: String): Uri = super.rename(source,
                if(name==PortableJson.NAME && File(source.path!!).name.endsWith(".part")) "$name.json" else name)
        }
        assertThrows(java.io.IOException::class.java) {
            operations.copy(Uri.fromFile(source),Uri.fromFile(metadata.parentFile),PortableJson.NAME,"application/octet-stream",false,
                FileOperations.Collision.REPLACE,CancellationSignal()) { }
        }
        assertEquals("original metadata",metadata.readText())
        assertFalse(File(metadata.parentFile,".404reader.json").exists())
    }
    @Test fun malformedUtf8IsReportedWithoutReplacingTheOriginalBytes()=runBlocking {
        val ref=doc()
        val bytes="{\"format\":\"404reader\",\"version\":1,\"folder\":{\"title\":\"".toByteArray()+
            byteArrayOf(0xc3.toByte(),0x28)+"\"}}".toByteArray()
        file(ref).writeBytes(bytes)
        repository.document(DocumentSnapshot.capture(ref));repository.save(DocumentSnapshot.capture(ref));repository.flushPortable()
        assertEquals("error",repository.portable.status.value.phase);assertArrayEquals(bytes,file(ref).readBytes())
    }
    @Test fun importingThroughASymlinkKeepsTheUriUsedToOpenTheDocument()=runBlocking {
        val physical=doc("physical")
        val alias=File(scratch,"alias")
        java.nio.file.Files.createSymbolicLink(alias.toPath(),File(Uri.parse(physical.uri).path!!).parentFile!!.toPath())
        val ref=DocRef(Uri.fromFile(File(alias,physical.name)).toString()).apply {name=physical.name;mime=physical.mime}
        val data=root(ref)
        data.getJSONObject("documents").getJSONObject(ref.name).put("bookmarks",JSONArray().put(JSONObject()
            .put("id","alias-mark").put("title","Useful page").put("kind","page").put("position",position(7,200))))
        file(ref).writeText(data.toString())
        assertEquals(6,repository.document(DocumentSnapshot.capture(DocRef(ref.uri)))!!.restore().pdfPage)
        assertEquals(1,repository.bookmarkCount(ref.id(),""))
        assertNull(repository.document(physical.id()))
        repository.save(DocumentSnapshot.capture(ref));repository.flushPortable()
        assertEquals(1,JSONObject(file(ref).readText()).getJSONObject("documents").getJSONObject(ref.name).getJSONArray("bookmarks").length())
    }
    @Test fun addingABookmarkDoesNotReplaceCurrentProgressOrItsTimestampWithAUiSnapshot()=runBlocking {
        val ref=doc().apply {pdfPage=2}
        repository.visit(DocumentSnapshot.capture(ref))
        val current=repository.document(ref.id())!!.restore()
        assertTrue(current.progressUpdatedAt>0)
        repository.addBookmark(mark(ref.copy().apply {pdfPage=0;progressUpdatedAt=0}))
        repository.flushPortable()
        val data=JSONObject(file(ref).readText()).getJSONObject("documents").getJSONObject(ref.name)
        assertEquals(3,data.getJSONObject("progress").getInt("page"))
        assertEquals(current.progressUpdatedAt,data.getJSONObject("progress").getLong("updatedAt"))
        assertEquals(1,data.getJSONArray("bookmarks").getJSONObject(0).getJSONObject("position").getInt("page"))
    }
    @Test fun profilePreservesUnsetValuesSoFormatDependentDefaultsRemainDefaults() {
        prefs.edit().putString("page_pinch_layouts","grid4").commit()
        val profile=PortableSettings.profile(prefs)
        assertTrue(profile.getJSONObject("formats").isNull("book_font"))
        assertTrue(profile.getJSONObject("zoom").isNull("page_thumbnail_columns"))
        prefs.edit().putInt("book_font",3).putInt("page_thumbnail_columns",5).commit()
        PortableSettings.apply(prefs,profile)
        assertFalse(prefs.contains("book_font"))
        assertEquals(4,app.reader404.reader.PageLayouts.initialColumns(prefs))
    }
}
