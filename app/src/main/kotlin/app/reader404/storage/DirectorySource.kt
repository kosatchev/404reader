package app.reader404.storage

import app.reader404.library.WindowedSource

import android.content.Context
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

internal data class DirectoryItem(val row: DirectoryIndex.Row, val selected: Boolean)

internal data class DirectoryStatus(
    val scanned: Int = 0,
    val indexed: Boolean = false,
    val selected: Int = 0,
    val selectedFolders: Int = 0,
)

/**
 * One disk snapshot per location. Typing a filter cancels queries, without restarting enumeration.
 */
internal class DirectorySource(
    scope: CoroutineScope,
    context: Context,
    private val storage: StorageAccess,
    val tree: String,
    val path: String,
    private val cacheReady: Deferred<Unit>,
    private val directoriesOnly: Boolean = false,
) : WindowedSource<DirectoryItem> {
    companion object {
        private val builds = Semaphore(2)
    }

    private val context = context.applicationContext
    private val owner = SupervisorJob(scope.coroutineContext[Job])
    private val lifetime = CoroutineScope(scope.coroutineContext + owner)
    private val selectionLock = Mutex()
    private val closed = AtomicBoolean(false)
    private val status = MutableStateFlow(DirectoryStatus())
    val progress = status.asStateFlow()
    private var allocated: DirectoryIndex? = null
    private val counts =
        object : LinkedHashMap<String, Int>(16, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) =
                size > 16
        }
    private val snapshot =
        lifetime.async(start = CoroutineStart.LAZY) {
            cacheReady.await()
            var next: DirectoryIndex? = null
            try {
                builds.withPermit {
                    readWithCancellation { signal ->
                        val report = DirectoryIndex.Progress { scanned ->
                            status.value = status.value.copy(scanned = scanned)
                        }
                        next =
                            if (directoriesOnly)
                                DirectoryIndex.buildDirectories(
                                    context,
                                    storage,
                                    tree,
                                    path,
                                    signal,
                                    report,
                                )
                            else DirectoryIndex.build(context, storage, tree, path, signal, report)
                    }
                }
                ensureActive()
                val result = requireNotNull(next)
                allocated = result
                next = null
                val selection = withContext(Dispatchers.IO) { result.selectedCount() to result.selectedFolderCount() }
                status.value = DirectoryStatus(result.count, true, selection.first, selection.second)
                result
            } finally {
                next?.let { withContext(NonCancellable + Dispatchers.IO) { it.close() } }
            }
        }

    override suspend fun count(query: String): Int {
        val index = snapshot.await()
        val key = query.lowercase(Locale.ROOT)
        counts[key]?.let {
            return it
        }
        val count = readWithCancellation { signal ->
            if (!directoriesOnly) index.filteredCount(query, signal)
            else
                index.db
                    .rawQuery(
                        "SELECT COUNT(*) FROM entries WHERE dir=1 AND instr(folded,?)>0",
                        arrayOf(key),
                        signal,
                    )
                    .use { if (it.moveToFirst()) it.getInt(0) else 0 }
        }
        counts[key] = count
        return count
    }

    override suspend fun window(query: String, start: Int, limit: Int): List<DirectoryItem> {
        val index = snapshot.await()
        return readWithCancellation { signal ->
            val rows =
                index.window(start, limit, false, query, signal).let {
                    if (directoriesOnly) it.filter { row -> row.directory } else it
                }
            if (rows.isEmpty()) return@readWithCancellation emptyList()
            val selected = HashSet<String>()
            if (!directoriesOnly) {
                val placeholders = rows.joinToString(",") { "?" }
                index.db
                    .rawQuery(
                        "SELECT uri FROM entries JOIN selected USING(id) WHERE uri IN ($placeholders)",
                        rows.map { it.uri }.toTypedArray(),
                        signal,
                    )
                    .use { cursor ->
                        while (cursor.moveToNext()) selected.add(cursor.getString(0))
                    }
            }
            rows.map { DirectoryItem(it, it.uri in selected) }
        }
    }

    suspend fun placement(uri: String, query: String): app.reader404.library.TreePlacement? {
        val index = snapshot.await()
        return readWithCancellation { signal ->
            val needle = query.lowercase(Locale.ROOT)
            index.db.rawQuery(
                "SELECT instr(t.folded,?)>0,(SELECT COUNT(*) FROM entries e WHERE e.position<t.position " +
                    "AND instr(e.folded,?)>0),t.position FROM entries t WHERE t.uri=?",
                arrayOf(needle, needle, uri), signal,
            ).use {
                if (it.moveToFirst()) app.reader404.library.TreePlacement(it.getInt(1), it.getInt(0) != 0, it.getInt(2))
                else null
            }
        }
    }

    private suspend fun <T> command(operation: suspend () -> T): T =
        lifetime.async { selectionLock.withLock { operation() } }.await()

    suspend fun toggle(row: DirectoryIndex.Row): Int = command {
        val index = snapshot.await()
        val count =
            withContext(NonCancellable + Dispatchers.IO) { index.select(row, !index.selected(row)) to index.selectedFolderCount() }
        status.value = status.value.copy(selected = count.first, selectedFolders = count.second)
        count.first
    }

    suspend fun selectAll(query: String): Int = command {
        val index = snapshot.await()
        val count = withContext(NonCancellable + Dispatchers.IO) { index.selectAll(query) to index.selectedFolderCount() }
        status.value = status.value.copy(selected = count.first, selectedFolders = count.second)
        count.first
    }

    suspend fun clearSelection() = command {
        val index = snapshot.await()
        withContext(NonCancellable + Dispatchers.IO) { index.clearSelection() }
        status.value = status.value.copy(selected = 0, selectedFolders = 0)
    }

    suspend fun retainSelection(): DirectoryIndex {
        val index = snapshot.await()
        check(!closed.get())
        while (true) {
            val count = index.owners.get()
            check(count > 0)
            if (index.owners.compareAndSet(count, count + 1)) return index
        }
    }

    override suspend fun close() {
        if (!closed.compareAndSet(false, true)) return
        owner.cancelAndJoin()
        val index = allocated
        allocated = null
        counts.clear()
        if (index != null) withContext(Dispatchers.IO) { index.close() }
    }
}
