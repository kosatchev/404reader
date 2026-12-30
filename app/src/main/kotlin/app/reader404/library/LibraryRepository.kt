package app.reader404.library

import app.reader404.reader.BookmarkNavigationState
import app.reader404.reader.DocumentLocations
import app.reader404.storage.DocRef
import app.reader404.storage.readWithCancellation

import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/** Immutable boundary: a worker never observes a mutable reading position owned by the UI. */
internal data class DocumentSnapshot(val json: String) {
    fun restore(): DocRef = DocRef.fromJson(JSONObject(json))

    companion object {
        fun capture(ref: DocRef): DocumentSnapshot = DocumentSnapshot(ref.json().toString())
    }
}

internal data class LibraryDocument(
    val id: String,
    val title: String,
    val author: String,
    val name: String,
    val location: String,
    val cover: String,
    val bookmarks: Int,
    val snapshot: DocumentSnapshot,
)

internal data class LibraryBookmark(
    val id: String,
    val document: DocumentSnapshot,
    val title: String,
    val detail: String,
    val kind: String,
    val source: Boolean,
    val line: Int,
    val sequence: Int,
    val created: Long,
) {
    fun restore() =
        ReadingBookmark(
            id,
            document.restore(),
            title,
            detail,
            kind,
            source,
            line,
            sequence,
            created,
        )

    companion object {
        fun capture(mark: ReadingBookmark) =
            LibraryBookmark(
                mark.id,
                DocumentSnapshot.capture(mark.ref),
                mark.title,
                mark.detail,
                mark.kind,
                mark.source,
                mark.line,
                mark.sequence,
                mark.created,
            )
    }
}

/** All database operations are serialized away from the UI, with bounded result windows. */
internal class LibraryWrite<T> internal constructor(private val task: Deferred<T>) {
    suspend fun await(): T = task.await()
}

internal class LibraryRepository(private val store: LibraryStore) : Closeable {
    val locations = DocumentLocations()
    private val dispatcher =
        Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "reader-library").apply { isDaemon = true }
            }
            .asCoroutineDispatcher()
    private val closed = AtomicBoolean(false)
    private val commands = CoroutineScope(SupervisorJob() + dispatcher)
    private val pending = java.util.concurrent.ConcurrentHashMap.newKeySet<Deferred<*>>()
    private val lifetimeLock = Any()
    private val closeSignal = CompletableDeferred<Unit>()
    private val revision = MutableStateFlow(0L)
    val changes: StateFlow<Long> = revision.asStateFlow()
    val portable by lazy { PortableLibrary(store.appContext, store, commands) { revision.value += 1 } }

    private suspend fun <T> read(operation: LibraryStore.() -> T): T =
        withContext(dispatcher) {
            ensureActive()
            store.operation()
        }

    private suspend fun <T> readCancellable(
        operation: LibraryStore.(android.os.CancellationSignal) -> T
    ): T = readWithCancellation(dispatcher) { signal -> store.operation(signal) }

    // Accepted commands are owned by this repository, not by the caller's Activity/job.
    private fun <T> accept(operation: LibraryStore.() -> T): LibraryWrite<T> =
        synchronized(lifetimeLock) {
            check(!closed.get()) { "The library is closed" }
            val task =
                commands.async(start = CoroutineStart.LAZY) {
                    val result = store.operation()
                    revision.value += 1
                    result
                }
            pending.add(task)
            task.invokeOnCompletion { pending.remove(task) }
            task.start()
            LibraryWrite(task)
        }

    private suspend fun <T> write(operation: LibraryStore.() -> T): T {
        val accepted = accept(operation)
        return withContext(NonCancellable) { accepted.await() }
    }

    fun persist(
        snapshot: DocumentSnapshot,
        visit: Boolean = false,
        identity: DocumentLocations.Lease? = null,
    ): LibraryWrite<Unit> {
        val lease = identity?.retain() ?: locations.attach(snapshot)
        try {
            return accept {
                lease.use {
                    val ref = lease.apply(snapshot).restore()
                    val previous=get(ref.id())
                    portable.ensureDocument(ref)
                    ref.progressUpdatedAt=System.currentTimeMillis()
                    ref.readingPositionKnown=true
                    if (visit) visited(ref) else save(ref)
                    portable.saved(previous,ref,visit)
                }
            }
        } catch (failure: Throwable) {
            lease.close()
            throw failure
        }
    }

    suspend fun awaitWrites() {
        ArrayList(pending).awaitAll()
    }

    suspend fun barrier() = read { Unit }

    suspend fun document(id: String): DocumentSnapshot? = read {
        get(id)?.let(DocumentSnapshot::capture)
    }

    suspend fun document(snapshot: DocumentSnapshot): DocumentSnapshot? = read {
        val ref=snapshot.restore()
        portable.prepare(ref)
        get(ref.id())?.let(DocumentSnapshot::capture)
    }

    suspend fun prepareFolder(tree: String,path: String) = read { portable.prepareFolder(tree,path) }
    suspend fun preparePortable(snapshot: DocumentSnapshot) = read { portable.prepare(snapshot.restore()) }
    suspend fun prepareFileState(snapshot: DocumentSnapshot) = read { portable.ensureDocument(snapshot.restore()) }

    suspend fun prepareFolderState(source: DocumentSnapshot) = read {
        val ref = source.restore()
        portable.prepareFolderRelocation(app.reader404.storage.FolderRelocation(ref, ref))
    }

    suspend fun relocateFolder(source: DocumentSnapshot, destination: DocumentSnapshot,
        storage: app.reader404.storage.StorageAccess, tracked: Set<String>): Map<String, DocumentSnapshot> = write {
        val change = app.reader404.storage.FolderRelocation(source.restore(), destination.restore())
        storage.invalidate()
        portable.folderRelocated(change)
        val relocated = LinkedHashMap<String, DocumentSnapshot>()
        readableDatabase.rawQuery("SELECT uri,data FROM docs ORDER BY uri", null).use { cursor ->
            while (cursor.moveToNext()) {
                val old = cursor.getString(0)
                val ref = DocRef.fromJson(JSONObject(cursor.getString(1)))
                if (!change.contains(ref)) continue
                val next = change.apply(ref, storage)
                val snapshot = DocumentSnapshot.capture(next)
                relocate(old, next)
                locations.relocate(old, snapshot)
                portable.folderDocumentRelocated(old, next)
                if (old in tracked) relocated[old] = snapshot
            }
        }
        // A connected local root may itself be inside the renamed/moved directory.
        readableDatabase.rawQuery("SELECT uri,name FROM folders ORDER BY uri", null).use { cursor ->
            while (cursor.moveToNext()) {
                val uri = cursor.getString(0)
                val ref = DocRef(uri)
                if (!change.contains(ref)) continue
                val next = change.apply(ref, storage)
                remove("folders", uri)
                folder(next.uri, if (uri == source.restore().uri) destination.restore().name else cursor.getString(1))
            }
        }
        relocated
    }
    suspend fun portablePreference(snapshot: DocumentSnapshot,logical: String,key: String): String? = read {
        portable.preference(snapshot.restore(),logical,key)
    }
    suspend fun flushPortable() = read { portable.flush() }
    suspend fun retryPortable(snapshot: DocumentSnapshot) = read { portable.retry(snapshot.restore()) }
    suspend fun portableFolderInfo() = read { portable.folderInfo() }
    suspend fun savePortableFolder() = write { portable.saveSelected() }
    suspend fun applyPortableProfile(profile: String) = write { portable.applyProfile(JSONObject(profile)) }
    suspend fun setReaderDataLocation(value: ReaderDataLocation) = write {portable.setLocation(value)}
    suspend fun adoptPortableOcr(snapshot: DocumentSnapshot,engine: app.reader404.formats.OcrPdfEngine): String = read {
        portable.adoptOcr(snapshot.restore(),engine)
    }
    suspend fun clearPortableOcr(): Boolean = write {portable.clearOcr();portable.flush();!portable.pending()}

    suspend fun save(snapshot: DocumentSnapshot) {
        val accepted = persist(snapshot)
        withContext(NonCancellable) { accepted.await() }
    }

    suspend fun visit(snapshot: DocumentSnapshot) {
        val accepted = persist(snapshot, visit = true)
        withContext(NonCancellable) { accepted.await() }
    }

    suspend fun chapter(snapshot: DocumentSnapshot, path: String): DocumentSnapshot? = read {
        chapter(snapshot.restore(), path)?.let(DocumentSnapshot::capture)
    }

    suspend fun count(history: Boolean, query: String = ""): Int = readCancellable { signal ->
        documentCount(history, query, signal)
    }

    suspend fun window(
        history: Boolean,
        query: String,
        start: Int,
        limit: Int,
    ): List<LibraryDocument> = readCancellable { signal ->
        documentWindow(history, query, start, limit, signal).map { row ->
            val ref = row.ref
            LibraryDocument(
                ref.id(),
                ref.label(),
                ref.author,
                ref.name,
                ref.path.ifEmpty { ref.uri },
                ref.cover,
                row.bookmarkCount,
                DocumentSnapshot.capture(ref),
            )
        }
    }

    suspend fun bookmarkCount(id: String, query: String): Int = readCancellable { signal ->
        places.count(DocRef(id), query, signal)
    }

    suspend fun bookmarkWindow(
        id: String,
        query: String,
        start: Int,
        limit: Int,
    ): List<LibraryBookmark> = readCancellable { signal ->
        val document = get(id) ?: return@readCancellable emptyList()
        places.window(document, query, start, limit, signal).map(LibraryBookmark::capture)
    }

    suspend fun bookmarkNavigation(position: LibraryBookmark): BookmarkNavigationState =
        readCancellable { signal ->
            val result = places.navigation(position.restore(), signal)
            BookmarkNavigationState(
                position.document.restore().id(),
                result.previous?.let(LibraryBookmark::capture),
                result.next?.let(LibraryBookmark::capture),
                result.current?.let(LibraryBookmark::capture),
                result.rank,
                result.total,
            )
        }

    suspend fun addBookmark(
        position: LibraryBookmark,
        identity: DocumentLocations.Lease? = null,
    ): LibraryBookmark {
        val location = identity?.retain() ?: locations.attach(position.document)
        try {
            return write {
                val mark = position.copy(document = location.apply(position.document)).restore()
                val result=LibraryBookmark.capture(
                    places.add(
                        mark.ref,
                        mark.title,
                        mark.detail,
                        mark.kind,
                        mark.source,
                        mark.line,
                        mark.sequence,
                    )
                )
                portable.annotationsChanged(get(mark.ref.id()) ?: mark.ref)
                result
            }
        } finally {
            location.close()
        }
    }

    suspend fun removeBookmark(id: String) = write {
        val ref=bookmarkDocument(id)
        ref?.let {portable.bookmarkRemoving(it,id)}
        places.remove(id);ref?.let {portable.annotationsChanged(it)}
    }

    suspend fun renameBookmark(id: String, title: String) = write {
        val ref=bookmarkDocument(id);places.rename(id,title);ref?.let {portable.bookmarkChanged(it,id)}
    }

    suspend fun folderBefore(uri: String, query: String): Int? = readCancellable { signal ->
        folderBefore(uri, query, signal)
    }

    suspend fun bookmarkDocumentBefore(uri: String, query: String): Int? = readCancellable { signal ->
        bookmarkDocumentBefore(uri, query, signal)
    }

    suspend fun folderCount(query: String): Int = readCancellable { signal ->
        folderCount(query, signal)
    }

    suspend fun folderWindow(query: String, start: Int, limit: Int): List<LibraryStore.Folder> =
        readCancellable { signal ->
            folderWindow(query, start, limit, signal)
        }

    suspend fun folderName(uri: String): String? = read { folderName(uri) }

    suspend fun folders(): List<LibraryStore.Folder> = read { folders() }

    suspend fun addFolder(uri: String, name: String) = write { folder(uri, name);portable.favorite(uri,name) }

    suspend fun removeFolder(uri: String) = write { portable.unfavorite(uri);remove("folders", uri) }

    suspend fun forgetFolder(uri: String): Boolean = write {
        portable.unfavorite(uri)
        remove("folders", uri)
        !folderReferenced(uri)
    }

    suspend fun removeHistory(id: String) = write {
        val canonical=DocRef(id).id()
        portable.prepareKnownDocuments(canonical);portable.historyClearing(canonical)
        remove("history",canonical);portable.historyCleared(canonical)
    }

    suspend fun clearHistory() = write {
        portable.prepareKnownDocuments();portable.historyClearing(null)
        clearHistory();portable.historyCleared(null)
    }

    suspend fun clearProgress(id: String?) = write {
        val canonical=id?.let {DocRef(it).id()}
        portable.prepareKnownDocuments(canonical);portable.progressClearing(canonical)
        clearProgress(canonical);portable.progressCleared(canonical)
    }

    /** A verified replacement may keep the path but change the book, or even its SAF ID. */
    suspend fun fileReplaced(source: String, previous: String, destination: DocumentSnapshot, identical: Boolean) = write {
        val target = destination.restore()
        portable.ensureDocument(target)
        if (DocRef(previous).id() != target.id() && get(previous) != null)
            relocate(previous, target)
        if (identical || get(source) != null || get(target.id()) == null) return@write

        // The unread source has no state to transfer. Keep the destination's annotations
        // and history, but do not resume a different document at the old chapter.
        portable.progressClearing(target.id())
        clearProgress(target.id())
        save(DocRef(target.uri).apply {
            tree = target.tree
            path = target.path
            name = target.name
            mime = target.mime
            progressUpdatedAt = System.currentTimeMillis()
        })
        portable.progressCleared(target.id())
    }

    suspend fun relocate(old: String, destination: DocumentSnapshot) = write {
        val source=get(old)
        relocate(old, destination.restore())
        locations.relocate(old, destination)
        source?.let {portable.transferred(it,destination.restore(),true)}
    }

    suspend fun copyState(source: DocumentSnapshot,destination: DocumentSnapshot) = write {
        val prior=get(source.restore().id()) ?: return@write
        val target=destination.restore()
        portable.ensureDocument(target)
        val copied=prior.copy().apply {uri=target.uri;tree=target.tree;path=target.path;name=target.name}
        save(copied)
        readableDatabase.rawQuery("SELECT data FROM chapter_progress WHERE uri=?",arrayOf(prior.id())).use {cursor ->
            while(cursor.moveToNext()) saveChapter(DocRef.fromJson(JSONObject(cursor.getString(0))).apply {
                uri=target.uri;tree=target.tree;path=target.path;name=target.name
            })
        }
        var offset=0
        while(true) {
            val marks=places.window(prior,"",offset,64)
            for(mark in marks) {
                val position=mark.ref.copy().apply {uri=target.uri;tree=target.tree;path=target.path;name=target.name}
                // Keep the destination's identity and annotations when this place was copied before.
                val existing = places.find(position,mark.kind,mark.source,mark.line)
                val copiedId = existing?.id ?: java.util.UUID.randomUUID().toString()
                if (existing == null) {
                    BookmarkStore.write(writableDatabase,mark.copy(id=copiedId,ref=position))
                    places.revision++
                }
                portable.copiedBookmark(prior,copied,mark.id,copiedId,mark.created)
            }
            if(marks.size<64) break
            offset+=marks.size
        }
        portable.transferred(prior,copied,false)
    }

    override fun close() =
        synchronized(lifetimeLock) {
            if (!closed.compareAndSet(false, true)) return@synchronized
            dispatcher.executor.execute {
                try {
                    portable.close()
                    store.close()
                    closeSignal.complete(Unit)
                } catch (failure: Throwable) {
                    closeSignal.completeExceptionally(failure)
                } finally {
                    commands.cancel()
                    dispatcher.close()
                }
            }
        }

    suspend fun awaitClosed() = closeSignal.await()
}
