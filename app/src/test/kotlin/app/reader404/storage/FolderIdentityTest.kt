package app.reader404.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import app.reader404.library.*
import app.reader404.reader.SpreadSettings
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class FolderIdentityTest {
    private lateinit var context: Context
    private lateinit var repository: LibraryRepository
    private lateinit var root: File
    private val prefs get()=context.getSharedPreferences("preferences",0)
    @Before fun start() {
        context=RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE);context.deleteDatabase("portable-index.db")
        prefs.edit().clear().commit();DirectoryIndex.invalidate()
        root=File(context.cacheDir,"identity-audit-${System.nanoTime()}").apply {mkdirs()}
        repository=LibraryRepository(LibraryStore(context))
    }
    @After fun stop()=runBlocking {
        repository.close();repository.awaitClosed();DirectoryIndex.invalidate();root.deleteRecursively();Unit
    }
    private fun snapshot(ref: DocRef)=DocumentSnapshot.capture(ref)

    private suspend fun attachment(stable: Boolean, pathOnly: Boolean=false, progressOnly: Boolean=false) {
        repository.setReaderDataLocation(ReaderDataLocation.INTERNAL)
        val original=DocRef(if(stable) "content://identity.audit/document/book" else Uri.fromFile(File(root,"before.pdf")).toString()).apply {
            name="before.pdf";path=name;tree=Uri.fromFile(root).toString();mime="application/pdf";pdfPage=1
        }
        repository.visit(snapshot(original))
        val owner=repository.locations.attach(snapshot(original))
        val entered=CountDownLatch(1);val release=CountDownLatch(1);val calls=AtomicInteger()
        val grant=FolderGrant(StorageAccess(context),repository) { _, document ->
            if(calls.incrementAndGet()==1) {entered.countDown();check(release.await(10,TimeUnit.SECONDS))}
            "Reader shelf" to document!!.path
        }
        try {
            grant.accept(original.tree,snapshot(original),owner)
            check(entered.await(5,TimeUnit.SECONDS))
            val renamed=original.copy().apply {
                if(progressOnly) pdfPage=7
                else {
                    if(!pathOnly) name="after.pdf"
                    path=if(pathOnly) "moved/before.pdf" else name
                    if(!stable) uri=Uri.fromFile(File(root,path)).toString()
                }
            }
            if(progressOnly) repository.save(snapshot(renamed)) else repository.relocate(original.id(),snapshot(renamed))
            release.countDown()
            withTimeout(5000) {while(grant.changes.value==null) delay(5)}
            val result=grant.changes.value!!
            assertNull(result.failure)
            val canonical=grant.canonical(result)!!.restore()
            println("FOLDER_LOCATION stable=$stable pathOnly=$pathOnly progressOnly=$progressOnly expected=${renamed.path} result=${result.path} canonical=${canonical.path} calls=${calls.get()}")
            assertEquals("Resolved folder path must describe the latest location, even if its provider ID is unchanged",renamed.path,result.path)
            assertEquals(renamed.path,canonical.path)
            assertEquals(if(progressOnly) 1 else 2,calls.get())
        } finally {
            release.countDown();grant.close();grant.awaitClosed();owner.close()
        }
    }
    @Test fun stableProviderIdRenameMustResolveTheNewName()=runBlocking {attachment(true)}
    @Test fun stableProviderIdMoveMustResolveTheNewPath()=runBlocking {attachment(true,pathOnly=true)}
    @Test fun changedProviderIdAlreadyRetriesTheResolver()=runBlocking {attachment(false)}
    @Test fun readingProgressAloneDoesNotNeedAnotherPathResolution()=runBlocking {attachment(true,progressOnly=true)}

    private fun gallery(saf: Boolean, pageRule: String?): DocRef {
        File("../testdata/images/1.png").copyTo(File(root,"present.png"))
        val spreads=JSONObject().put("useGlobal",true).put("pageRules",JSONObject().apply {
            if(pageRule!=null) put(pageRule,"whole")
        })
        File(root,PortableJson.NAME).writeText(JSONObject().put("format","404reader").put("version",1)
            .put("documents",JSONObject())
            .put("gallery",JSONObject().put("file","present.png").put("settings",JSONObject().put("spreads",spreads))).toString())
        val tree=if(saf) TestFolderProvider.install(context,root) else Uri.fromFile(root)
        val uri=if(saf) DocumentsContract.buildDocumentUriUsingTree(tree,"root/present.png") else Uri.fromFile(File(root,"present.png"))
        return DocRef(uri.toString()).apply {name="present.png";mime="image/png";this.tree=tree.toString();path=name}
    }
    private suspend fun restoredGallery(saf: Boolean,pageRule: String?) {
        val ref=gallery(saf,pageRule)
        assertTrue(File(root,ref.name).isFile())
        repository.prepareFolder(ref.tree,"")
        assertEquals("ready",repository.portable.status.value.phase)
        val failure=runCatching {repository.preparePortable(snapshot(ref))}.exceptionOrNull()
        println("MISSING_GALLERY_RULE saf=$saf rule=$pageRule error=${failure?.javaClass?.simpleName}:${failure?.message}")
        assertNull("A removed image's spread exception must not prevent opening another existing image in the folder",failure)
        if(pageRule=="present.png") {
            val identity="folder\n${ref.tree}\n"
            assertEquals(setOf(ref.uri),SpreadSettings.exceptions(prefs,identity))
        }
    }
    @Test fun aMissingSafImageRuleMustNotBlockAnotherExistingImage()=runBlocking {restoredGallery(true,"gone.png")}
    @Test fun existingSafImageRulesRestoreNormally()=runBlocking {restoredGallery(true,"present.png")}
    @Test fun aMissingLocalImageRuleDoesNotBlockTheOtherImage()=runBlocking {restoredGallery(false,"gone.png")}
    @Test fun safGalleryWithoutPerImageRulesOpensNormally()=runBlocking {restoredGallery(true,null)}
    @Test fun missingGalleryRulesSurviveExportAndApplyWhenTheirImageReturns() = runBlocking {
        val ref = gallery(true, "gone.png")
        repository.prepareFolder(ref.tree, "")
        repository.preparePortable(snapshot(ref))
        repository.visit(snapshot(ref)); repository.flushPortable()
        val file = File(root, PortableJson.NAME)
        val rules = JSONObject(file.readText()).getJSONObject("gallery").getJSONObject("settings")
            .getJSONObject("spreads").getJSONObject("pageRules")
        assertEquals("whole", rules.getString("gone.png"))
        repository.close(); repository.awaitClosed()
        File("../testdata/images/1.png").copyTo(File(root, "gone.png"))
        DirectoryIndex.invalidate()
        repository = LibraryRepository(LibraryStore(context))
        repository.preparePortable(snapshot(ref))
        val expected = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(ref.tree), "root/gone.png").toString()
        assertTrue(expected in SpreadSettings.exceptions(prefs, "folder\n${ref.tree}\n"))
    }

}
