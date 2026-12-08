package app.reader404.library

import android.content.Context
import android.net.Uri
import app.reader404.formats.*
import app.reader404.storage.DocRef
import java.io.File
import java.util.function.Function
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
internal class PortableOcrVersionTest {
    private lateinit var context: Context
    private lateinit var scratch: File
    private lateinit var repository: LibraryRepository
    private val engines = ArrayList<OcrPdfEngine>()
    private val revision = "model-r1"

    @Before fun start() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        context.deleteDatabase("portable-index.db")
        context.getSharedPreferences("preferences", 0).edit().clear().commit()
        OcrCache.clear(context)
        scratch = File(context.cacheDir, "ocr-version-${System.nanoTime()}").apply { mkdirs() }
        repository = LibraryRepository(LibraryStore(context))
    }

    @After fun stop() = runBlocking {
        closeEngines()
        repository.close(); repository.awaitClosed()
        scratch.deleteRecursively()
        Unit
    }

    private fun closeEngines() {
        engines.forEach { it.close(); it.awaitClosed() }
        engines.clear()
    }

    private fun engine(fingerprint: String) = OcrPdfEngine(OcrTest.Native(), OcrCache(context), fingerprint,
        OcrProfile.FAST, Function { revision }, OcrRecognizer.Factory { _, _ -> error("Recognition is not needed for persistence tests") })
        .also(engines::add)

    private fun doc(folder: String = "one"): DocRef {
        val file = File(File(scratch, folder).apply { mkdirs() }, "report.pdf")
        File("../testdata/pdf/reader.pdf").copyTo(file, overwrite = true)
        return DocRef(Uri.fromFile(file).toString()).apply { name = file.name; mime = "application/pdf" }
    }

    private fun input(ref: DocRef) = File(Uri.parse(ref.uri).path!!)
    private fun dataFile(ref: DocRef) = File(input(ref).parentFile, PortableJson.NAME)
    private fun hash(ref: DocRef) = OcrModels.hash(input(ref)) { false }
    private fun replace(ref: DocRef): String {
        File("../testdata/pdf/large.pdf").copyTo(input(ref), overwrite = true)
        return hash(ref)
    }

    private suspend fun write(ref: DocRef, hash: String, page: Int, text: String,
        profile: OcrProfile = OcrProfile.FAST, binding: String? = null, epoch: Long = OcrCache.epoch()) {
        repository.portable.ocrWrite(DocumentSnapshot.capture(ref), hash, profile, revision, page,
            JSONObject().put("text", text).put("words", JSONArray()).toString(), epoch, binding)
        repository.barrier()
    }

    private fun text(ref: DocRef, hash: String, page: Int, profile: OcrProfile = OcrProfile.FAST) =
        repository.portable.ocrRead(ref, hash, profile, revision, page)?.text

    private suspend fun exported(ref: DocRef): JSONObject {
        repository.flushPortable()
        return JSONObject(dataFile(ref).readText()).getJSONObject("ocr").getJSONObject(ref.name)
    }

    @Test fun replacingAPdfExportsOnlyItsSelectedVersionAndKeepsBothProfiles() = runBlocking {
        val ref = doc(); repository.visit(DocumentSnapshot.capture(ref))
        val old = hash(ref)
        write(ref, old, 0, "Old first page")
        write(ref, old, 1, "Old second page", OcrProfile.BEST)
        repository.flushPortable()
        val current = replace(ref); assertNotEquals(old, current)
        // The newest OCR need not be the first row in lexical page order.
        write(ref, current, 4, "New fast")
        write(ref, current, 4, "New best", OcrProfile.BEST)
        assertEquals("Old second page", text(ref, old, 1, OcrProfile.BEST))
        val saved = exported(ref)
        assertEquals(current, saved.getString("fingerprint"))
        assertEquals(setOf("5"), saved.getJSONObject("pages").keys().asSequence().toSet())
        assertEquals(setOf("fast", "best"), saved.getJSONObject("pages").getJSONObject("5").keys().asSequence().toSet())
        repository.close(); repository.awaitClosed()
        context.deleteDatabase(LibraryStore.DATABASE); context.deleteDatabase("portable-index.db")
        repository = LibraryRepository(LibraryStore(context))
        repository.document(DocumentSnapshot.capture(ref))
        assertEquals("New fast", text(ref, current, 4))
        assertEquals("New best", text(ref, current, 4, OcrProfile.BEST))
        assertNull(text(ref, current, 0)); assertNull(text(ref, current, 1, OcrProfile.BEST))
    }

    @Test fun retiredDocumentWritesCannotRevertTheSelectedPdfVersion() = runBlocking {
        val ref = doc(); repository.visit(DocumentSnapshot.capture(ref))
        val old = hash(ref)
        val prior = repository.adoptPortableOcr(DocumentSnapshot.capture(ref), engine(old))
        write(ref, old, 0, "Old", binding = prior)
        val current = replace(ref)
        val active = repository.adoptPortableOcr(DocumentSnapshot.capture(ref), engine(current))
        repository.flushPortable()
        assertFalse(JSONObject(dataFile(ref).readText()).getJSONObject("ocr").has(ref.name))
        assertEquals("Old", text(ref, old, 0))
        write(ref, current, 4, "Current", binding = active)
        write(ref, old, 2, "Late old result", binding = prior)
        assertNull(text(ref, old, 2))
        assertEquals("Current", text(ref, current, 4))
        assertEquals(current, exported(ref).getString("fingerprint"))
    }

    @Test fun reopeningTheSameBytesAlsoRetiresThePreviousWriter() = runBlocking {
        val ref = doc(); repository.visit(DocumentSnapshot.capture(ref))
        val hash = hash(ref)
        val prior = repository.adoptPortableOcr(DocumentSnapshot.capture(ref), engine(hash))
        val active = repository.adoptPortableOcr(DocumentSnapshot.capture(ref), engine(hash))
        assertNotEquals(prior, active)
        write(ref, hash, 0, "Late old owner", binding = prior)
        assertNull(text(ref, hash, 0))
        write(ref, hash, 0, "Active owner", binding = active)
        assertEquals("Active owner", text(ref, hash, 0))
    }

    @Test fun mergingAnotherVersionCannotRelabelItAsCurrentOcr() = runBlocking {
        val ref = doc(); repository.visit(DocumentSnapshot.capture(ref))
        val old = hash(ref); val current = replace(ref)
        write(ref, current, 4, "Current")
        exported(ref)
        val external = JSONObject(dataFile(ref).readText())
        external.getJSONObject("ocr").put(ref.name, JSONObject().put("fingerprint", old).put("pages",
            JSONObject().put("2", JSONObject().put("fast", JSONObject().put("revision", revision)
                .put("result", JSONObject().put("text", "External old").put("words", JSONArray()))))))
        dataFile(ref).writeText(external.toString())
        write(ref, current, 6, "More current")
        val saved = exported(ref)
        assertEquals(current, saved.getString("fingerprint"))
        assertEquals(setOf("5", "7"), saved.getJSONObject("pages").keys().asSequence().toSet())
        assertEquals("External old", text(ref, old, 1))
    }

    @Test fun aCleanIndexAdoptsAnExternallyUpdatedOcrVersionAfterRestart() = runBlocking {
        val ref = doc(); repository.visit(DocumentSnapshot.capture(ref))
        val old = hash(ref)
        write(ref, old, 0, "Old")
        exported(ref)
        repository.close(); repository.awaitClosed()
        val current = replace(ref)
        val external = JSONObject(dataFile(ref).readText())
        external.getJSONObject("ocr").put(ref.name, JSONObject().put("fingerprint", current).put("pages",
            JSONObject().put("1", JSONObject().put("best", JSONObject().put("revision", revision)
                .put("result", JSONObject().put("text", "New external").put("words", JSONArray()))))))
        dataFile(ref).writeText(external.toString())
        repository = LibraryRepository(LibraryStore(context))
        repository.document(DocumentSnapshot.capture(ref))
        assertEquals("New external", text(ref, current, 0, OcrProfile.BEST))
        repository.save(DocumentSnapshot.capture(ref))
        val saved = exported(ref)
        assertEquals(current, saved.getString("fingerprint"))
        assertEquals("New external", saved.getJSONObject("pages").getJSONObject("1")
            .getJSONObject("best").getJSONObject("result").getString("text"))
    }

    @Test fun retryingAFailedFolderImportKeepsTheOpenDocumentsOcrWriter() = runBlocking {
        val ref = doc(); val hash = hash(ref)
        dataFile(ref).writeText("{broken")
        repository.document(DocumentSnapshot.capture(ref))
        assertEquals("error", repository.portable.status.value.phase)
        val binding = repository.adoptPortableOcr(DocumentSnapshot.capture(ref), engine(hash))
        assertTrue(binding.isNotEmpty())
        write(ref, hash, 0, "While unavailable", binding = binding)
        repository.flushPortable()
        assertEquals("{broken", dataFile(ref).readText())
        assertNull(text(ref, hash, 0))
        dataFile(ref).writeText(JSONObject().put("format", "404reader").put("version", 1).put("ocr",
            JSONObject().put(ref.name, JSONObject().put("fingerprint", "external-older-version")
                .put("pages", JSONObject()))).toString())
        repository.retryPortable(DocumentSnapshot.capture(ref))
        write(ref, hash, 1, "After retry", binding = binding)
        assertEquals("After retry", text(ref, hash, 1))
        assertEquals(hash, exported(ref).getString("fingerprint"))
    }

    @Test fun copiesAndMovesKeepTheSelectedOcrVersionWithTheDocument() = runBlocking {
        val source = doc(); repository.visit(DocumentSnapshot.capture(source))
        val old = hash(source)
        write(source, old, 0, "Old source")
        val current = replace(source)
        write(source, current, 4, "Current source")
        val copy = doc("copy"); repository.visit(DocumentSnapshot.capture(copy))
        write(copy, old, 0, "Old destination")
        input(source).copyTo(input(copy), overwrite = true)
        repository.copyState(DocumentSnapshot.capture(source), DocumentSnapshot.capture(copy))
        assertEquals(current, exported(copy).getString("fingerprint"))
        assertEquals(setOf("5"), exported(copy).getJSONObject("pages").keys().asSequence().toSet())
        val moved = doc("moved"); input(source).copyTo(input(moved), overwrite = true); input(source).delete()
        repository.relocate(source.id(), DocumentSnapshot.capture(moved))
        assertEquals(current, exported(moved).getString("fingerprint"))
        assertEquals("Current source", text(moved, current, 4))
    }

    @Test fun confirmedOcrClearKeepsTheCurrentDocumentAbleToSaveNewRecognition() = runBlocking {
        val ref = doc(); repository.visit(DocumentSnapshot.capture(ref))
        val hash = hash(ref)
        val binding = repository.adoptPortableOcr(DocumentSnapshot.capture(ref), engine(hash))
        val oldEpoch = OcrCache.epoch()
        write(ref, hash, 0, "Before clear", binding = binding)
        OcrCache.clear(context)
        assertTrue(repository.clearPortableOcr())
        write(ref, hash, 1, "Late before clear", binding = binding, epoch = oldEpoch)
        assertNull(text(ref, hash, 0)); assertNull(text(ref, hash, 1))
        write(ref, hash, 2, "After clear", binding = binding)
        assertEquals("After clear", text(ref, hash, 2))
    }
    @Test fun retainedEngineReusesPortableTextUntilThePortableIndexChanges() = runBlocking {
        val ref=doc();val fingerprint=hash(ref);val engine=engine(fingerprint)
        repository.adoptPortableOcr(DocumentSnapshot.capture(ref),engine)
        var reads=0
        engine.portable({profile,model,page -> reads++;repository.portable.ocrRead(ref,fingerprint,profile,model,page)},
            {_,_,_,_,_->}, {}, {repository.portable.ocrRevision})
        write(ref,fingerprint,0,"first")
        val first=engine.layer(0)!!
        assertSame(first,engine.layer(0));assertEquals(1,reads)
        repository.save(DocumentSnapshot.capture(ref))
        assertSame(first,engine.layer(0));assertEquals(1,reads)
        write(ref,fingerprint,0,"replacement")
        assertEquals("replacement",engine.layer(0)!!.text);assertEquals(2,reads)
        repository.clearPortableOcr()
        assertNull(engine.layer(0));assertEquals(3,reads)
    }

}
