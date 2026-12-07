package app.reader404.library

import java.io.Closeable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class TreePlacement(val before: Int, val included: Boolean, val order: Int = before)

/** A branch returns only requested rows; placement keeps expanded ancestors visible during filtering. */
internal interface TreeSource<T> : WindowedSource<T> {
    fun key(row: T): String
    suspend fun placement(row: T, query: String): TreePlacement?
    fun childrenType(row: T): Boolean
    fun children(row: T): TreeSource<T>?
}

internal data class TreeRow<T>(val key: String, val owner: String, val depth: Int, val value: T,
    internal val branchIdentity: Any)

/** The flattened tree retains four row windows in total, independently of directory size. */
internal class WindowedTree<T>(scope: CoroutineScope, private val rootFactory: () -> TreeSource<T>) : Closeable {
    companion object { const val MAX_BRANCHES = 64 }
    private inner class Branch(val id: String, val parent: String, var row: T?, val depth: Int,
        val source: TreeSource<T>) {
        val identity = Any()
    }
    private inner class Segment(val branch: Branch, val start: Int, val count: Int, val fixed: T? = null)
    private val lifetime = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    private var root = Branch("", "", null, 0, rootFactory())
    private val branches = LinkedHashMap<String, Branch>()
    private val open = MutableStateFlow(emptySet<String>())
    val expanded = open.asStateFlow()
    private var segments = emptyList<Segment>()
    private val retired = mutableSetOf<Job>()
    private var query = ""
    private var closed = false
    val rows = WindowedList(lifetime, object : WindowedSource<TreeRow<T>> {
        override suspend fun count(query: String): Int {
            val next = mutableListOf<Segment>()
            val missing = mutableSetOf<String>()
            suspend fun append(branch: Branch) {
                val count = branch.source.count(query)
                val children = branches.values.filter { it.parent == branch.id }.mapNotNull { child ->
                    val placement = branch.source.placement(requireNotNull(child.row), query)
                    if (placement == null) { missing.add(child.id); null } else child to placement
                }.sortedWith(compareBy({ it.second.before }, { it.second.order }))
                var cursor = 0
                for ((child, position) in children) {
                    currentCoroutineContext().ensureActive()
                    val before = position.before.coerceIn(cursor, count)
                    val fresh = branch.source.window("", position.order, 1).firstOrNull()
                    if (fresh == null || branch.source.key(fresh) != branch.source.key(requireNotNull(child.row))) {
                        missing.add(child.id); continue
                    }
                    if (before > cursor) next.add(Segment(branch, cursor, before - cursor))
                    child.row = fresh
                    next.add(Segment(branch, before, 1, fresh))
                    append(child)
                    cursor = before + if (position.included) 1 else 0
                }
                if (cursor < count) next.add(Segment(branch, cursor, count - cursor))
            }
            append(root)
            currentCoroutineContext().ensureActive()
            if (missing.isNotEmpty()) {
                val removed = branches.values.filter { branch ->
                    missing.any { branch.id == it || branch.id.startsWith(it + "/") }
                }
                removed.forEach { branches.remove(it.id) }
                open.value = branches.keys.toSet()
                retire(removed.map { it.source })
            }
            segments = next.toList()
            return next.sumOf { it.count.toLong() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

        override suspend fun window(query: String, start: Int, limit: Int): List<TreeRow<T>> {
            val result = ArrayList<TreeRow<T>>(limit)
            var offset = start
            for (segment in segments) {
                if (offset >= segment.count) { offset -= segment.count; continue }
                val take = minOf(segment.count - offset, limit - result.size)
                val values = if (segment.fixed != null) listOf(segment.fixed)
                    else segment.branch.source.window(query, segment.start + offset, take)
                values.forEach { value ->
                    result.add(TreeRow(key(segment.branch, value), segment.branch.id, segment.branch.depth,
                        value, segment.branch.identity))
                }
                if (result.size >= limit) break
                offset = 0
            }
            return result
        }

        override suspend fun close() {
            retired.toList().joinAll()
            (branches.values.map { it.source } + root.source).forEach { it.close() }
            branches.clear()
        }
    })

    private fun key(branch: Branch, row: T) = branch.id + "/" + branch.source.key(row).length + ":" + branch.source.key(row)
    /** A path can be reused after collapse/rebuild; only the branch that issued a row may accept it. */
    fun source(row: TreeRow<T>): TreeSource<T>? {
        if (closed) return null
        val branch = if (row.owner.isEmpty()) root else branches[row.owner] ?: return null
        return branch.source.takeIf { row.branchIdentity === branch.identity }
    }
    fun sources(): List<TreeSource<T>> = listOf(root.source) + branches.values.map { it.source }
    fun childSource(key: String): TreeSource<T>? = branches[key]?.source
    fun expandable(row: TreeRow<T>): Boolean = source(row)?.childrenType(row.value) == true

    fun toggle(row: TreeRow<T>): Boolean {
        val owner = source(row) ?: return false
        if (row.key in branches) { collapse(row.key); return true }
        if (branches.size >= MAX_BRANCHES) return false
        val source = owner.children(row.value) ?: return false
        branches[row.key] = Branch(row.key, row.owner, row.value, row.depth + 1, source)
        open.value = branches.keys.toSet()
        refresh(keepRows = true)
        return true
    }

    fun collapse(key: String) {
        val removed = branches.values.filter { it.id == key || it.id.startsWith(key + "/") }
        removed.forEach { branches.remove(it.id) }
        open.value = branches.keys.toSet()
        refresh()
        retire(removed.map { it.source })
    }

    fun collapseLast(): Boolean {
        val key = branches.keys.lastOrNull() ?: return false
        collapse(key)
        return true
    }

    fun select(value: String) { query = value; rows.select(value) }
    fun refresh(rebuild: Boolean = false, keepRows: Boolean = false) {
        if (closed) return
        if (rebuild) {
            val old = branches.values.map { it.source } + root.source
            root = Branch("", "", null, 0, rootFactory())
            val next = LinkedHashMap<String, Branch>()
            for (branch in branches.values) {
                val parent = if (branch.parent.isEmpty()) root else next[branch.parent] ?: continue
                val source = parent.source.children(requireNotNull(branch.row)) ?: continue
                next[branch.id] = Branch(branch.id, branch.parent, branch.row, branch.depth, source)
            }
            branches.clear(); branches.putAll(next)
            open.value = branches.keys.toSet()
            rows.select(query, refresh = true, keepRows = false)
            retire(old)
        } else rows.select(query, refresh = true, keepRows = keepRows)
    }

    private fun retire(sources: List<TreeSource<T>>) {
        if (sources.isEmpty()) return
        val job = lifetime.launch(NonCancellable, start = CoroutineStart.LAZY) {
            rows.awaitRequests()
            sources.forEach { it.close() }
        }
        retired.add(job)
        job.invokeOnCompletion { retired.remove(job) }
        job.start()
    }

    override fun close() { if (!closed) { closed = true; rows.close(); lifetime.cancel() } }
    suspend fun awaitClosed() = rows.awaitClosed()
}
