package app.reader404.reader

import app.reader404.formats.OcrPdfEngine
import app.reader404.library.DocumentSnapshot
import app.reader404.library.launchCleanup
import app.reader404.storage.DocRef

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

/**
 * The application owns a loaded document independently of a WebView, Canvas or Activity. A UI lease
 * is released after its renderer's queued work has drained. Retiring the application reference
 * cannot close an engine that is still being used by an outgoing renderer.
 */
internal class ReadingDocument(
    val prepared: DocumentLoader.Prepared,
    private val scope: CoroutineScope,
    location: DocumentLocations.Lease,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    val bookSearch: BookSearch? = null,
    contentVersion: Long = location.contentVersion,
) : Closeable {
    val ocr = (prepared.pdf as? OcrPdfEngine)?.let(::DocumentOcr)
    private var identity = location
    private var loadedVersion = contentVersion
    val needsReload: Boolean
        get() = synchronized(lock) { identity.contentVersion != loadedVersion }
    private var displayedId = prepared.ref.id()
    val route = DocumentRoute { identity.retain() }.apply { accept(prepared.ref, false) }

    fun location(snapshot: DocumentSnapshot): DocumentLocations.Lease =
        synchronized(lock) {
            val id = snapshot.restore().id()
            val canonical = identity.apply(snapshot).restore().id()
            check(id == displayedId || id == canonical) {
                "A gallery focus must select its location first"
            }
            identity
        }

    fun select(snapshot: DocumentSnapshot, locations: DocumentLocations) =
        synchronized(lock) {
            val id = snapshot.restore().id()
            val canonical = identity.apply(snapshot).restore().id()
            if (id != displayedId && id != canonical) {
                identity.close()
                identity = locations.attach(snapshot)
                loadedVersion = identity.contentVersion
            }
            displayedId = id
        }

    fun canonical(snapshot: DocumentSnapshot) = synchronized(lock) { identity.apply(snapshot) }

    private val lock = Any()
    private var retired = false
    private var leases = 0
    private var releasing = false
    private val released = CompletableDeferred<Unit>()
    @Volatile private var position = DocumentSnapshot.capture(prepared.ref)

    fun remember(snapshot: DocumentSnapshot) {
        synchronized(lock) { if (!retired) position = snapshot }
    }

    fun attach(): Lease =
        synchronized(lock) {
            check(!retired) { "The document has been retired" }
            leases++
            Lease(this, identity.apply(position).restore())
        }

    private fun release() =
        synchronized(lock) {
            check(leases > 0)
            leases--
            releaseIfUnused()
        }

    private fun releaseIfUnused() {
        if (!retired || leases != 0 || releasing) return
        releasing = true
        scope.launchCleanup(dispatcher) {
            try {
                var failure: Throwable? = null
                try {
                    bookSearch?.awaitClosed()
                } catch (problem: Throwable) {
                    failure = problem
                }
                try {
                    prepared.discard()
                } catch (problem: Throwable) {
                    if (failure == null) failure = problem else failure.addSuppressed(problem)
                }
                failure?.let { throw it }
                route.close()
                identity.close()
                released.complete(Unit)
            } catch (failure: Throwable) {
                route.close()
                identity.close()
                released.completeExceptionally(failure)
            }
        }
    }

    override fun close() =
        synchronized(lock) {
            if (retired) return@synchronized
            retired = true
            try {
                try {
                    ocr?.close()
                } finally {
                    bookSearch?.close()
                }
            } finally {
                releaseIfUnused()
            }
        }

    suspend fun awaitClosed() = released.await()

    class Lease internal constructor(private val owner: ReadingDocument, val ref: DocRef) :
        Closeable {
        private val released = AtomicBoolean(false)
        val location
            get() = owner.identity

        val prepared
            get() = owner.prepared

        val ocr
            get() = owner.ocr

        val route
            get() = owner.route

        val bookSearch
            get() = owner.bookSearch

        override fun close() {
            if (released.compareAndSet(false, true)) owner.release()
        }
    }
}
