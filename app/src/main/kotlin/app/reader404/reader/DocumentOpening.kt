package app.reader404.reader

import app.reader404.library.DocumentSnapshot

import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class OpenRequest(
    val document: DocumentSnapshot,
    val append: Boolean,
    val visit: Boolean,
    val restoring: Boolean,
    val password: String? = null,
)

internal data class OpenedDocument(
    val prepared: DocumentLoader.Prepared,
    val location: DocumentLocations.Lease,
)

internal sealed interface OpeningState {
    data object Idle : OpeningState

    data class Loading(val token: Int, val request: OpenRequest) : OpeningState

    data class Available(val token: Int, val request: OpenRequest) : OpeningState

    data class Failed(val token: Int, val request: OpenRequest, val failure: Exception) :
        OpeningState
}

/** Preparation survives UI recreation. Only an explicit claim transfers resources to a reader. */
internal class DocumentOpening(
    private val scope: CoroutineScope,
    private val prepare: (OpenRequest, Int) -> DocumentLoader.Prepared,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val beforePrepare: suspend () -> Unit = {},
    private val locations: DocumentLocations = DocumentLocations(),
) : Closeable {
    private val state = MutableStateFlow<OpeningState>(OpeningState.Idle)
    val changes = state.asStateFlow()
    private val jobs = ConcurrentHashMap.newKeySet<Job>()
    private val preparations = Semaphore(2)
    private var serial = 0
    private var task: Job? = null
    private var pending: DocumentLoader.Prepared? = null
    private var location: DocumentLocations.Lease? = null
    private val closed = AtomicBoolean(false)

    fun open(request: OpenRequest, afterToken: Int = 0): Int {
        check(!closed.get())
        serial = maxOf(serial, afterToken) + 1
        val token = serial
        task?.cancel()
        pending?.let(::retire)
        pending = null
        location?.close()
        location = locations.attach(request.document)
        val workLocation = requireNotNull(location).retain()
        state.value = OpeningState.Loading(token, request)
        task = scope.launch {
            var result: DocumentLoader.Prepared? = null
            try {
                beforePrepare()
                var resolved = request.copy(document = workLocation.apply(request.document))
                preparations.withPermit {
                    while (true) {
                        try {
                            runInterruptible(dispatcher) { result = prepare(resolved, token) }
                        } catch (failure: Exception) {
                            val updated = workLocation.apply(resolved.document)
                            if (updated.restore().id() == resolved.document.restore().id())
                                throw failure
                            resolved = resolved.copy(document = updated)
                            ensureActive()
                            continue
                        }
                        workLocation.resolve(DocumentSnapshot.capture(requireNotNull(result).ref))
                        val updated =
                            workLocation.apply(DocumentSnapshot.capture(requireNotNull(result).ref))
                        if (updated.restore().id() == requireNotNull(result).ref.id()) break
                        withContext(NonCancellable + dispatcher) { result?.discard() }
                        result = null
                        resolved = resolved.copy(document = updated)
                        ensureActive()
                    }
                }
                ensureActive()
                if (token != serial || closed.get()) return@launch
                pending = result
                result = null
                state.value =
                    OpeningState.Available(
                        token,
                        request.copy(
                            document = DocumentSnapshot.capture(requireNotNull(pending).ref)
                        ),
                    )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (token == serial && !closed.get())
                    state.value = OpeningState.Failed(token, request, failure)
            } finally {
                try {
                    result?.let { withContext(NonCancellable + dispatcher) { it.discard() } }
                } finally {
                    workLocation.close()
                }
            }
        }
        track(requireNotNull(task))
        return token
    }

    fun claim(token: Int): OpenedDocument? {
        val available = state.value as? OpeningState.Available ?: return null
        if (available.token != token) return null
        val result = pending ?: return null
        val identity = requireNotNull(location)
        val canonical = identity.apply(DocumentSnapshot.capture(result.ref))
        if (canonical.restore().id() != result.ref.id()) {
            open(available.request.copy(document = canonical))
            return null
        }
        pending = null
        location = null
        state.value = OpeningState.Idle
        return OpenedDocument(result, identity)
    }

    fun acknowledge(token: Int) {
        val failed = state.value as? OpeningState.Failed ?: return
        if (failed.token == token) {
            location?.close()
            location = null
            state.value = OpeningState.Idle
        }
    }

    private fun track(job: Job) {
        jobs.add(job)
        job.invokeOnCompletion { jobs.remove(job) }
    }

    private fun retire(prepared: DocumentLoader.Prepared) {
        track(scope.launch(NonCancellable + dispatcher) { prepared.discard() })
    }

    fun cancel(afterToken: Int = 0): Int {
        serial = maxOf(serial, afterToken) + 1
        task?.cancel()
        pending?.let(::retire)
        pending = null
        location?.close()
        location = null
        state.value = OpeningState.Idle
        return serial
    }

    suspend fun awaitClosed() {
        ArrayList(jobs).joinAll()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancel()
    }
}
