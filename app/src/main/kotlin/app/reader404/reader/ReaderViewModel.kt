package app.reader404.reader

import app.reader404.formats.OcrPdfEngine
import app.reader404.formats.SiteServer
import app.reader404.library.CoverRepository
import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryDocument
import app.reader404.library.LibraryRepository
import app.reader404.library.LibraryStore
import app.reader404.library.ListScrollMemory
import app.reader404.library.WindowedList
import app.reader404.library.WindowedSource
import app.reader404.library.launchCleanup
import app.reader404.media.PlaybackState
import app.reader404.storage.CacheMaintenance
import app.reader404.storage.DocRef
import app.reader404.storage.FileTasks
import app.reader404.storage.FileWorkflow
import app.reader404.storage.FolderBrowser
import app.reader404.storage.FolderGrant
import app.reader404.storage.StorageAccess

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*

/** Application-context dependencies and serializable reading state, with no Activity or View. */
internal class ReaderViewModel(application: Application, private val saved: SavedStateHandle) :
    AndroidViewModel(application) {
    val cacheReady = CacheMaintenance.start(application)
    val store = LibraryStore(application)
    val library = LibraryRepository(store)
    val navigation = DocumentRoute { library.locations.attach(DocumentSnapshot.capture(it)) }
    val playback = android.util.LruCache<String, PlaybackState>(64)

    /** A configuration change may happen before the URI reaches DocumentOpening. */
    class PositionLookup(
        val document: DocumentSnapshot,
        val fragment: String?,
        val external: Boolean,
        val result: Deferred<DocumentSnapshot?>,
    )

    var positionLookup: PositionLookup? = null
        private set

    fun lookupPosition(
        document: DocumentSnapshot,
        fragment: String? = null,
        external: Boolean = false,
        after: Deferred<Unit>? = null,
    ): PositionLookup {
        cancelPositionLookup()
        val result = viewModelScope.async {
            after?.await()
            library.document(document)
        }
        return PositionLookup(document, fragment, external, result).also { positionLookup = it }
    }

    fun cancelPositionLookup(): Boolean {
        val lookup = positionLookup ?: return false
        positionLookup = null
        lookup.result.cancel()
        return true
    }

    fun clearPlaybackProgress(id: String) {
        for((uri,state) in playback.snapshot()) if(DocRef(uri).id()==id)
            playback.put(uri,state.copy(position=0,ended=false))
    }
    val covers = CoverRepository(application)
    val documentPreviews by lazy { app.reader404.library.DocumentPreviews(application, storage, library, cacheReady) }
    val bookmarkBrowser = BookmarkBrowser(viewModelScope, library, saved)
    val folders = FolderBrowser(viewModelScope, application, library, saved, cacheReady)
    val bookmarkNavigation = BookmarkNavigation(viewModelScope, library)
    val files = FileTasks(viewModelScope, library)
    val fileWorkflow = FileWorkflow(viewModelScope, application, library, saved, cacheReady, files)
    val historyScroll = ListScrollMemory(saved, "history")
    val historyDocuments =
        WindowedList(
            viewModelScope,
            object : WindowedSource<LibraryDocument> {
                override suspend fun count(query: String) = library.count(true, query)

                override suspend fun window(query: String, start: Int, limit: Int) =
                    library.window(true, query, start, limit)
            },
        )
    private val resourceJobs = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()
    var reading: ReadingDocument? = null
        private set

    private fun trackResource(job: Job) {
        resourceJobs.add(job)
        job.invokeOnCompletion { resourceJobs.remove(job) }
    }

    fun clearReading() {
        val previous = reading ?: return
        reading = null
        previous.close()
        trackResource(
            viewModelScope.launchCleanup(Dispatchers.IO) {
                try {
                    previous.awaitClosed()
                } catch (failure: Throwable) {
                    android.util.Log.e("404reader", "Closing document resources failed", failure)
                }
            }
        )
    }

    fun install(opened: OpenedDocument): ReadingDocument.Lease {
        val prepared = opened.prepared
        clearReading()
        val next =
            ReadingDocument(
                prepared,
                viewModelScope,
                opened.location,
                bookSearch = prepared.chm?.let { BookSearch(getApplication(), it) },
                contentVersion = opened.contentVersion,
            )
        reading = next
        return next.attach()
    }

    fun releaseUi(lease: ReadingDocument.Lease, fence: Deferred<Unit>?) {
        trackResource(
            viewModelScope.launchCleanup(Dispatchers.IO) {
                try {
                    fence?.await()
                } finally {
                    lease.close()
                }
            }
        )
    }

    val storage = StorageAccess(application)
    val folderGrant = FolderGrant(storage, library)
    val server = SiteServer(storage)
    val source = SourceLoading(viewModelScope, SourceRenderer(storage))
    var pdfFactory = DocumentLoader.PdfFactory { file, password ->
        OcrPdfEngine.open(application, file, password)
    }
    val opening =
        DocumentOpening(
            viewModelScope,
            { request, token ->
                runBlocking { library.preparePortable(request.document) }
                val prepared=DocumentLoader(application, storage, store, pdfFactory) { ref,logical,key ->
                    runBlocking { library.portablePreference(DocumentSnapshot.capture(ref),logical,key) }
                }.prepare(request.document.restore(), token, request.password, request.external)
                try {
                (prepared.pdf as? OcrPdfEngine)?.let { engine ->
                    val snapshot=DocumentSnapshot.capture(prepared.ref)
                    val binding=runBlocking {library.adoptPortableOcr(snapshot,engine)}
                    engine.portable({ profile,revision,page -> library.portable.ocrRead(snapshot.restore(),engine.fingerprint(),profile,revision,page) },
                        { profile,revision,page,result,epoch -> library.portable.ocrWrite(snapshot,engine.fingerprint(),profile,revision,page,result,epoch,binding) },
                        {library.portable.finishOcr()}, {library.portable.ocrRevision})
                }
                prepared
                } catch(failure: Throwable) {
                    val interrupted=Thread.interrupted()
                    try {prepared.discard()} catch(closing: Throwable) {failure.addSuppressed(closing)}
                    finally {if(interrupted) Thread.currentThread().interrupt()}
                    throw failure
                }
            },
            beforePrepare = { cacheReady.await() },
            locations = library.locations,
        )

    init {
        viewModelScope.launch {
            files.changes.collect {
                val previous = document() ?: return@collect
                val canonical = reading?.canonical(previous) ?: previous
                if (canonical.restore().id() != previous.restore().id()) {
                    saved["document"] = canonical.json
                    val prefs =
                        getApplication<Application>()
                            .getSharedPreferences(
                                "preferences",
                                android.content.Context.MODE_PRIVATE,
                            )
                    if (prefs.getString("last", "") == previous.restore().id())
                        prefs.edit().putString("last", canonical.restore().id()).apply()
                }
            }
        }
    }

    fun remember(ref: DocRef) {
        reading?.select(DocumentSnapshot.capture(ref), library.locations)
        val snapshot =
            reading?.canonical(DocumentSnapshot.capture(ref)) ?: DocumentSnapshot.capture(ref)
        saved["document"] = snapshot.json
        reading?.remember(snapshot)
    }

    fun persist(ref: DocRef, visit: Boolean = false) {
        ref.readingPositionKnown = true
        remember(ref)
        val snapshot = DocumentSnapshot.capture(ref)
        val command = library.persist(snapshot, visit, reading?.location(snapshot))
        viewModelScope.launch {
            try {
                command.await()
            } catch (failure: Exception) {
                android.util.Log.e("404reader", "Saving reading progress failed", failure)
            }
        }
    }

    /** The reset and any replacement preparation survive the Activity that requested them. */
    fun resetProgress(id: String?): Deferred<Unit> {
        val cleared = viewModelScope.async(start = CoroutineStart.LAZY) { library.clearProgress(id) }
        opening.resetProgress(id, cleared)
        cleared.start()
        return cleared
    }

    fun document(): DocumentSnapshot? = saved.get<String>("document")?.let(::DocumentSnapshot)

    override fun onCleared() {
        folderGrant.close()
        opening.close()
        source.close()
        clearReading()
        historyDocuments.close()
        bookmarkBrowser.close()
        folders.close()
        bookmarkNavigation.close()
        files.close()
        fileWorkflow.close()
        playback.evictAll()
        covers.clear()
        documentPreviews.clear()
        viewModelScope.launchCleanup {
            opening.awaitClosed()
            source.awaitClosed()
            historyDocuments.awaitClosed()
            bookmarkBrowser.awaitClosed()
            folders.awaitClosed()
            bookmarkNavigation.awaitClosed()
            files.awaitClosed()
            fileWorkflow.awaitClosed()
            ArrayList(resourceJobs).joinAll()
            navigation.close()
            folderGrant.awaitClosed()
            library.close()
            library.awaitClosed()
        }
    }
}
