package app.reader404.storage

import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryRepository
import app.reader404.reader.DocumentLocations

import android.net.Uri
import java.io.Closeable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class FolderGrantResult(
    val token: Long,
    val uri: String,
    val document: DocumentSnapshot?,
    val path: String?,
    val failure: String? = null,
)

/** Accepted SAF folder additions outlive the picker Activity and are committed before delivery. */
internal class FolderGrant(
    private val storage: StorageAccess,
    private val library: LibraryRepository,
    private val resolve: (String, DocRef?) -> Pair<String, String?> = { uri, document ->
        storage.name(storage.root(uri)) to
            document?.let { storage.relative(uri, Uri.parse(it.uri)) }
    },
) : Closeable {
    private val lifetime = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val jobs = java.util.concurrent.ConcurrentHashMap.newKeySet<Job>()
    private val state = MutableStateFlow<FolderGrantResult?>(null)
    val changes = state.asStateFlow()
    private var resultLocation: DocumentLocations.Lease? = null
    private var serial = 0L
    private var closed = false

    @Synchronized
    fun accept(uri: String, document: DocumentSnapshot?, identity: DocumentLocations.Lease?) {
        check(!closed)
        resultLocation?.close()
        resultLocation = null
        state.value = null
        val token = ++serial
        val location = identity?.retain()
        val job =
            lifetime.launch(start = CoroutineStart.LAZY) {
                try {
                    var snapshot = document?.let { location?.apply(it) ?: it }
                    var resolved: Pair<String, String?>
                    while (true) {
                        resolved = resolve(uri, snapshot?.restore())
                        val canonical = snapshot?.let { location?.apply(it) ?: it }
                        if (sameLocation(canonical, snapshot)) break
                        snapshot = canonical
                    }
                    library.addFolder(uri, resolved.first)
                    synchronized(this@FolderGrant) {
                        if (!closed && token == serial) {
                            resultLocation = location?.retain()
                            state.value = FolderGrantResult(token, uri, snapshot, resolved.second)
                        }
                    }
                } catch (failure: Exception) {
                    synchronized(this@FolderGrant) {
                        if (!closed && token == serial)
                            state.value =
                                FolderGrantResult(
                                    token,
                                    uri,
                                    document,
                                    null,
                                    failure.message.orEmpty(),
                                )
                    }
                } finally {
                    location?.close()
                }
            }
        jobs.add(job)
        job.invokeOnCompletion { jobs.remove(job) }
        job.start()
    }

    private fun sameLocation(first: DocumentSnapshot?, second: DocumentSnapshot?): Boolean {
        val a = first?.restore()
        val b = second?.restore()
        return a?.uri == b?.uri && a?.tree == b?.tree && a?.path == b?.path && a?.name == b?.name
    }

    @Synchronized
    fun canonical(result: FolderGrantResult): DocumentSnapshot? =
        result.document?.let {
            if (state.value?.token == result.token) resultLocation?.apply(it) ?: it else it
        }

    @Synchronized
    fun acknowledge(token: Long) {
        if (state.value?.token == token) {
            state.value = null
            resultLocation?.close()
            resultLocation = null
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        state.value = null
        resultLocation?.close()
        resultLocation = null
    }

    suspend fun awaitClosed() {
        ArrayList(jobs).joinAll()
        lifetime.cancel()
    }
}
