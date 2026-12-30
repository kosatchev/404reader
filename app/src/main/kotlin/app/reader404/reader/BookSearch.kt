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
    val selected: ChmSearchIndex.Occurrence? = null,
)

/**
 * Full-book work belongs to the loaded document, independently of its current WebView or dialog.
 */
internal class BookSearch(context: Context, private val book: BookContent) : Closeable {
    private val context = context.applicationContext
    private class Index(val cache: ChmSearchIndex, val source: BookTextSource)
    private var current: Index? = null
    private var foreground = true
    private val retirements = ArrayList<java.util.concurrent.CompletableFuture<Void>>()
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
    // Keep a signed displacement, not a queue of taps, while the match list is unavailable.
    private var pendingSteps = 0L
    private val liveCounts = HashMap<String, Int>()
    private var indexTask: Future<*>? = null
    private var queryTask: Future<*>? = null
    private var querySignal: CancellationSignal? = null
    /** A profile covers the viewport, layout, typography and WebView implementation. */
    fun configure(source: BookTextSource) = lock.withLock {
        if (closed) { source.close(); return@withLock }
        cancelIndexLocked(); cancelQueryLocked()
        current?.let(::retireLocked)
        liveCounts.clear()
        current = Index(ChmSearchIndex(context, book.searchIdentity() + ":" + source.profile), source)
        state.value = state.value.copy(index = ChmSearchIndex.State(0, book.searchChapters().size, 0, false, false),
            matches = emptyList(), results = emptyList(), error = false)
        if (state.value.visible && foreground) startIndexLocked(false)
    }

    fun detach(source: BookTextSource) = lock.withLock {
        if (current?.source !== source) return@withLock
        cancelIndexLocked(); cancelQueryLocked()
        current?.let(::retireLocked); current = null
    }

    fun foreground(active: Boolean) = lock.withLock {
        if (closed || foreground == active) return@withLock
        foreground = active
        if (active) { if (state.value.visible) startIndexLocked(false) }
        else { cancelIndexLocked(); cancelQueryLocked(); current?.source?.cancel() }
    }

    private fun retireLocked(index: Index) {
        index.source.close()
        val done = java.util.concurrent.CompletableFuture<Void>()
        retirements.removeAll { it.isDone && !it.isCompletedExceptionally }
        retirements.add(done)
        // Two barriers fence even cancelled, uninterruptible work before closing SQLite.
        indexWorker.execute {
            queryWorker.execute {
                try {
                    index.cache.close()
                    index.source.released.whenComplete { _, error ->
                        if (error == null) done.complete(null) else done.completeExceptionally(error)
                    }
                } catch (failure: Throwable) { done.completeExceptionally(failure) }
            }
        }
    }

    @JvmOverloads
    fun show(inline: Boolean = false, path: String? = null) = lock.withLock {
        if (closed || state.value.visible) return@withLock
        queryPath = path
        pendingSteps = 0
        state.value =
            state.value.copy(visible = true, query = "", results = emptyList(), error = false,
                inline = inline, searching = false, matches = emptyList(), selected = null)
        startIndexLocked(false)
    }

    fun dismiss() = lock.withLock {
        if (closed) return@withLock
        pendingSteps = 0
        cancelIndexLocked()
        cancelQueryLocked()
        current?.source?.cancel()
        state.value = state.value.copy(visible = false)
    }

    fun query(value: String, path: String? = null, livePath: String? = null, liveCount: Int = 0,
        initialSteps: Long = 0) = lock.withLock {
        if (closed || !state.value.visible) return@withLock
        val changed = state.value.query != value || queryPath != path
        val scopeChanged = queryPath != path
        pendingSteps = if (changed) initialSteps else pendingSteps + initialSteps
        if (changed) liveCounts.clear()
        if (livePath != null) liveCounts[livePath] = liveCount.coerceIn(0, 100000)
        queryPath = path
        state.value = state.value.copy(query = value, results = emptyList(), error = false,
            searching = value.isNotBlank(), matches = emptyList(), selected = if (changed) null else state.value.selected)
        if (scopeChanged) {
            current?.source?.cancel()
            startIndexLocked(false)
        }
        queryLocked(if (state.value.inline) 0 else 250)
    }

    fun step(forward: Boolean) = lock.withLock {
        val value = state.value
        if (closed || !value.visible || !value.inline || value.query.isBlank()) return@withLock
        val delta = if (forward) 1L else -1L
        val at = value.selected?.let(value.matches::indexOf) ?: -1
        if (value.indexing || pendingSteps != 0L || at < 0 && value.searching) {
            pendingSteps += delta
        } else if (at >= 0) {
            state.value = value.copy(selected = value.matches[wrapped(at, delta, value.matches.size)])
        }
    }

    private fun wrapped(at: Int, delta: Long, size: Int) =
        Math.floorMod(at + delta, size.toLong()).toInt()

    /** Live DOM wins when an authored interactive page changes after its cached snapshot. */
    fun reconcile(path: String, query: String, count: Int) = lock.withLock {
        if (closed || !state.value.visible || state.value.query != query) return@withLock
        val total = count.coerceIn(0, 100000)
        if (liveCounts[path] == total) return@withLock
        liveCounts[path] = total
        queryLocked(0)
    }

    fun stop() = lock.withLock {
        if (closed || !state.value.visible) return@withLock
        cancelIndexLocked()
        current?.source?.cancel()
        queryLocked(0)
    }

    fun rebuild() = lock.withLock {
        if (closed || !state.value.visible) return@withLock
        cancelQueryLocked()
        state.value = state.value.copy(results = emptyList())
        startIndexLocked(true)
    }

    private fun staleIndex(token: Int) =
        closed || !foreground || token != indexEpoch || Thread.currentThread().isInterrupted

    private fun startIndexLocked(rebuild: Boolean) {
        val selected = current ?: return
        if (!foreground) return
        val index = selected.cache
        cancelIndexLocked()
        val token = indexEpoch
        val scope = queryPath
        val paths = scope?.let(::listOf) ?: book.searchChapters()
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
                        // A completed pass can still have missed chapters. build() reuses
                        // the stored pages and reads only those that failed last time.
                        if (previous.complete && previous.failed == 0 && scope == null) previous
                        else
                            index.build(
                                book,
                                ChmSearchIndex.TextReader { path -> selected.source.read(path) },
                                { staleIndex(token) },
                                { progress ->
                                    lock.withLock {
                                        if (!staleIndex(token)) {
                                            state.value = state.value.copy(index = progress)
                                            if (state.value.visible && state.value.query.isNotBlank()) queryLocked(150)
                                        }
                                    }
                                },
                                paths,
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
        if (!staleIndex(token)) {
            pendingSteps = 0
            state.value = state.value.copy(indexing = false, error = true)
        }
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
        if (closed || !foreground || !state.value.visible) return
        val index = current?.cache ?: return
        val token = queryEpoch
        val query = state.value.query
        val path = queryPath
        val inline = state.value.inline
        val live = liveCounts.toMap()
        state.value = state.value.copy(searching = query.isNotBlank())
        val signal = CancellationSignal()
        querySignal = signal
        queryTask =
            queryWorker.schedule(
                {
                    try {
                        val matches = if (inline) {
                            val counts = index.occurrences(query, signal, path).groupingBy { it.path }.eachCount().toMutableMap()
                            for ((chapter, total) in live) if (path == null || path == chapter) counts[chapter] = total
                            val result = ArrayList<ChmSearchIndex.Occurrence>()
                            for ((chapter, total) in counts.entries.sortedBy { chapterOrder[it.key] ?: Int.MAX_VALUE }) {
                                signal.throwIfCanceled()
                                repeat(minOf(total, 100000 - result.size)) { result.add(ChmSearchIndex.Occurrence(chapter, it)) }
                                if (result.size == 100000) break
                            }
                            result
                        } else emptyList()
                        val results = if (inline) emptyList() else index.search(query, signal).toList()
                        lock.withLock {
                            if (!closed && token == queryEpoch && state.value.visible) {
                                val preferred = state.value.selected
                                val selected = if (state.value.indexing) preferred else {
                                    val steps = pendingSteps
                                    pendingSteps = 0
                                    if (matches.isEmpty()) null else {
                                        val at = preferred?.let(matches::indexOf)?.coerceAtLeast(0) ?: 0
                                        matches[wrapped(at, steps, matches.size)]
                                    }
                                }
                                state.value = state.value.copy(results = results, matches = matches, selected = selected, searching = false)
                            }
                        }
                    } catch (_: RuntimeException) {
                        lock.withLock {
                            if (
                                !closed &&
                                    !signal.isCanceled &&
                                    token == queryEpoch &&
                                    state.value.visible
                            ) {
                                pendingSteps = 0
                                state.value = state.value.copy(error = true, searching = false)
                            }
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
        current?.let(::retireLocked); current = null
        indexWorker.shutdown()
    }

    /** Called by ReadingDocument before closing the book or deleting its input container. */
    suspend fun awaitClosed() =
        withContext(Dispatchers.IO) {
            check(closed)
            indexWorker.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)
            queryWorker.shutdown()
            queryWorker.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS)
            val pending = lock.withLock { retirements.toList() }
            pending.forEach { it.get() }
        }

    companion object {
        private val builds = ReentrantLock()
    }
}
