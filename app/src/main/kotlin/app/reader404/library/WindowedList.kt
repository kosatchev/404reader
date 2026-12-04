package app.reader404.library

import androidx.annotation.MainThread
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Sources perform their I/O off the UI and return immutable rows, never the entire collection. */
internal interface WindowedSource<T> {
    suspend fun count(query: String): Int

    suspend fun window(query: String, start: Int, limit: Int): List<T>

    suspend fun close() {}
}

internal data class WindowedState<T>(
    val generation: Int = 0,
    val query: String = "",
    val count: Int = 0,
    val windows: Map<Int, List<T>> = emptyMap(),
    val loading: Boolean = false,
    val failure: Exception? = null,
) {
    fun row(index: Int): T? =
        windows[index / WindowedList.WINDOW * WindowedList.WINDOW]?.getOrNull(
            index % WindowedList.WINDOW
        )
}

/** Shared by directory, history and bookmark lists: at most four 64-row windows in memory. */
@MainThread
internal class WindowedList<T>(
    private val scope: CoroutineScope,
    private val source: WindowedSource<T>,
) : Closeable {
    companion object {
        const val WINDOW = 64
        const val MAX_WINDOWS = 4
    }

    private val state = MutableStateFlow(WindowedState<T>())
    val changes = state.asStateFlow()
    private val jobs = ConcurrentHashMap.newKeySet<Job>()
    private val windowJobs = HashMap<Int, Job>()
    private var countJob: Job? = null
    private var closeJob: Job? = null
    private var generation = 0
    private var first = 0
    private var last = 0
    private var selected = false
    private var closed = false
    private var counting = false
    private var wanted = emptySet<Int>()

    fun select(query: String, refresh: Boolean = false, keepRows: Boolean = true) {
        if (closed || selected && state.value.query == query && !refresh) return
        val same = selected && state.value.query == query
        selected = true
        val token = ++generation
        countJob?.cancel()
        windowJobs.values.forEach { it.cancel() }
        windowJobs.clear()
        wanted = emptySet()
        if (!same) {
            first = 0
            last = 0
        }
        counting = true
        state.value =
            if (same) state.value.copy(generation = token, loading = true, failure = null,
                windows = if (keepRows) state.value.windows else emptyMap())
            else WindowedState(generation = token, query = query, loading = true)
        countJob =
            tracked(
                scope.launch {
                    try {
                        val count = source.count(query).coerceAtLeast(0)
                        ensureActive()
                        if (token != generation || closed) return@launch
                        counting = false
                        state.value =
                            state.value.copy(count = count, windows = emptyMap(), loading = false)
                        schedule()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        if (token == generation && !closed) {
                            counting = false
                            state.value = state.value.copy(loading = false, failure = failure)
                        }
                    }
                }
            )
    }

    fun viewport(first: Int, last: Int) {
        this.first = first.coerceAtLeast(0)
        this.last = last.coerceAtLeast(this.first)
        if (!closed && !counting) schedule()
    }

    private fun schedule() {
        val current = state.value
        if (closed || !selected || current.count == 0) return
        val a = first.coerceAtMost(current.count - 1) / WINDOW
        val b = last.coerceAtMost(current.count - 1) / WINDOW
        val maxPage = (current.count - 1) / WINDOW
        val pages = LinkedHashSet<Int>()
        for (page in a..minOf(b, a + MAX_WINDOWS - 1)) pages.add(page)
        var distance = 1
        while (pages.size < MAX_WINDOWS && pages.size <= maxPage) {
            if (a - distance >= 0) pages.add(a - distance)
            if (pages.size < MAX_WINDOWS && b + distance <= maxPage) pages.add(b + distance)
            distance++
        }
        wanted = pages.map { it * WINDOW }.toSet()
        for (start in windowJobs.keys.toList()) if (start !in wanted)
            windowJobs.remove(start)?.cancel()
        state.value = current.copy(windows = current.windows.filterKeys { it in wanted })
        for (start in wanted) {
            if (start in state.value.windows || start in windowJobs) continue
            val token = generation
            val query = state.value.query
            val job =
                scope.launch(start = CoroutineStart.LAZY) {
                    val ownJob = currentCoroutineContext().job
                    try {
                        val rows = source.window(query, start, WINDOW).take(WINDOW).toList()
                        ensureActive()
                        if (token == generation && !closed && start in wanted) {
                            state.value =
                                state.value.copy(windows = state.value.windows + (start to rows))
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        if (token == generation && !closed && start in wanted)
                            state.value = state.value.copy(failure = failure)
                    } finally {
                        if (windowJobs[start] === ownJob) {
                            windowJobs.remove(start)
                            if (!closed && token == generation)
                                state.value =
                                    state.value.copy(loading = counting || windowJobs.isNotEmpty())
                        }
                    }
                }
            windowJobs[start] = job
            tracked(job)
            job.start()
        }
        state.value = state.value.copy(loading = counting || windowJobs.isNotEmpty())
    }

    private fun tracked(job: Job): Job {
        jobs.add(job)
        job.invokeOnCompletion { jobs.remove(job) }
        return job
    }

    override fun close() {
        if (closed) return
        closed = true
        ++generation
        jobs.forEach { it.cancel() }
        windowJobs.clear()
        state.value = WindowedState(generation = generation)
        closeJob =
            scope.launch(NonCancellable) {
                ArrayList(jobs).joinAll()
                source.close()
            }
    }

    suspend fun awaitRequests() { ArrayList(jobs).joinAll() }

    suspend fun awaitClosed() {
        closeJob?.join()
    }
}
