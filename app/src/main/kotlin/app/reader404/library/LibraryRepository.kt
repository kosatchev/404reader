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
                    if (visit) visited(ref) else save(ref)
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
                LibraryBookmark.capture(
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
            }
        } finally {
            location.close()
        }
    }

    suspend fun removeBookmark(id: String) = write { places.remove(id) }

    suspend fun renameBookmark(id: String, title: String) = write { places.rename(id, title) }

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

    suspend fun addFolder(uri: String, name: String) = write { folder(uri, name) }

    suspend fun removeFolder(uri: String) = write { remove("folders", uri) }

    suspend fun forgetFolder(uri: String): Boolean = write {
        remove("folders", uri)
        !folderReferenced(uri)
    }

    suspend fun removeHistory(id: String) = write { remove("history", id) }

    suspend fun clearHistory() = write { clearHistory() }

    suspend fun clearProgress(id: String?) = write { clearProgress(id) }

    suspend fun relocate(old: String, destination: DocumentSnapshot) = write {
        relocate(old, destination.restore())
        locations.relocate(old, destination)
    }

    override fun close() =
        synchronized(lifetimeLock) {
            if (!closed.compareAndSet(false, true)) return@synchronized
            dispatcher.executor.execute {
                try {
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
