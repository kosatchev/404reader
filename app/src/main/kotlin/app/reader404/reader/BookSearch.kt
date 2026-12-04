package app.reader404.reader

import app.reader404.formats.BookContent
import app.reader404.formats.ChmSearchIndex

import android.content.Context
import android.os.CancellationSignal
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

internal data class BookSearchState(
    val visible: Boolean = false,
    val indexing: Boolean = false,
    val index: ChmSearchIndex.State = ChmSearchIndex.State(0, 0, 0, false, false),
    val query: String = "",
    val results: List<ChmSearchIndex.Result> = emptyList(),
    val error: Boolean = false,
    val inline: Boolean = false,
    val searching: Boolean = false,
    val matches: List<ChmSearchIndex.Occurrence> = emptyList(),
)

/**
 * Full-book work belongs to the loaded document, independently of its current WebView or dialog.
 */
internal class BookSearch(context: Context, private val book: BookContent) : Closeable {
    private val index = ChmSearchIndex(context.applicationContext, book.searchIdentity())
    private val chapterOrder = book.searchChapters().withIndex().associate { it.value to it.index }
    private val lock = ReentrantLock()
    private val state =
        MutableStateFlow(
            BookSearchState(
                index = ChmSearchIndex.State(0, book.searchChapters().size, 0, false, false)
            )
        )
    val changes = state.asStateFlow()
    private val indexWorker = Executors.newFixedThreadPool(1) as ThreadPoolExecutor
    private val queryWorker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    @Volatile private var closed = false
    @Volatile private var indexEpoch = 0
    private var queryEpoch = 0
    private var queryPath: String? = null
    private var indexTask: Future<*>? = null
    private var queryTask: Future<*>? = null
    private var querySignal: CancellationSignal? = null
    private val indexClosed = AtomicBoolean()

    fun show(inline: Boolean = false) = lock.withLock {
        if (closed || state.value.visible) return@withLock
        state.value =
            state.value.copy(visible = true, query = "", results = emptyList(), error = false,
                inline = inline, searching = false, matches = emptyList())
        startIndexLocked(false)
    }

    fun dismiss() = lock.withLock {
        if (closed) return@withLock
        cancelIndexLocked()
        cancelQueryLocked()
        state.value = state.value.copy(visible = false)
    }

    fun query(value: String, path: String? = null) = lock.withLock {
        if (closed || !state.value.visible) return@withLock
        queryPath = path
        state.value = state.value.copy(query = value, results = emptyList(), error = false,
            searching = value.isNotBlank(), matches = emptyList())
        queryLocked(250)
    }

    fun stop() = lock.withLock {
        if (closed || !state.value.visible) return@withLock
        cancelIndexLocked()
        queryLocked(0)
    }

    fun rebuild() = lock.withLock {
        if (closed || !state.value.visible) return@withLock
        cancelQueryLocked()
        state.value = state.value.copy(results = emptyList())
        startIndexLocked(true)
    }

    private fun staleIndex(token: Int) =
        closed || token != indexEpoch || Thread.currentThread().isInterrupted

    private fun startIndexLocked(rebuild: Boolean) {
        cancelIndexLocked()
        val token = indexEpoch
        state.value = state.value.copy(indexing = true, error = false)
        indexTask = indexWorker.submit {
            try {
                // Serial cache writers also protect cancellation/reopening of the same fingerprint.
                builds.lockInterruptibly()
                val complete =
                    try {
                        if (staleIndex(token)) return@submit
                        if (rebuild) index.clearBook()
                        val previous = index.state()
                        if (previous.complete) previous
                        else
                            index.build(
                                book,
                                { staleIndex(token) },
                                { progress ->
                                    lock.withLock {
                                        if (!staleIndex(token)) {
                                            state.value = state.value.copy(index = progress)
                                            if (state.value.visible && state.value.query.isNotBlank()) queryLocked(150)
                                        }
                                    }
                                },
                            )
                    } finally {
                        builds.unlock()
                    }
                lock.withLock {
                    if (!staleIndex(token)) {
                        state.value = state.value.copy(index = complete, indexing = false)
                        if (state.value.visible) queryLocked(0)
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: RuntimeException) {
                failedIndex(token)
            } catch (_: OutOfMemoryError) {
                failedIndex(token)
            }
        }
    }

    private fun failedIndex(token: Int) = lock.withLock {
        if (!staleIndex(token)) state.value = state.value.copy(indexing = false, error = true)
    }

    private fun cancelIndexLocked() {
        indexEpoch++
        indexTask?.cancel(true)
        indexWorker.purge()
        state.value = state.value.copy(indexing = false)
    }

    private fun cancelQueryLocked() {
        queryEpoch++
        querySignal?.cancel()
        queryTask?.cancel(true)
        querySignal = null
    }

    private fun queryLocked(delay: Long) {
        cancelQueryLocked()
        if (closed || !state.value.visible) return
        val token = queryEpoch
        val query = state.value.query
        val path = queryPath
        val inline = state.value.inline
        state.value = state.value.copy(searching = query.isNotBlank())
        val signal = CancellationSignal()
        querySignal = signal
        queryTask =
            queryWorker.schedule(
                {
                    try {
                        val matches = if (inline) index.occurrences(query, signal, path)
                            .sortedWith(compareBy({ chapterOrder[it.path] ?: Int.MAX_VALUE }, { it.ordinal }))
                            else emptyList()
                        val results = if (inline) emptyList() else index.search(query, signal).toList()
                        lock.withLock {
                            if (!closed && token == queryEpoch && state.value.visible)
                                state.value = state.value.copy(results = results, matches = matches, searching = false)
                        }
                    } catch (_: RuntimeException) {
                        lock.withLock {
                            if (
                                !closed &&
                                    !signal.isCanceled &&
                                    token == queryEpoch &&
                                    state.value.visible
                            )
                                state.value = state.value.copy(error = true, searching = false)
                        }
                    }
                },
                delay,
                TimeUnit.MILLISECONDS,
            )
    }

    override fun close() = lock.withLock {
        if (closed) return@withLock
        closed = true
        cancelIndexLocked()
        cancelQueryLocked()
        state.value = state.value.copy(visible = false)
        indexWorker.shutdownNow()
        queryWorker.shutdownNow()
    }

    /** Called by ReadingDocument before closing the book or deleting its input container. */
    suspend fun awaitClosed() =
        withContext(Dispatchers.IO) {
            check(closed)
            indexWorker.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)
            queryWorker.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)
            if (indexClosed.compareAndSet(false, true)) index.close()
        }

    companion object {
        private val builds = ReentrantLock()
    }
}
