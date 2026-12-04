package app.reader404.storage

import app.reader404.R
import app.reader404.library.LibraryRepository
import app.reader404.library.ListScrollMemory
import app.reader404.library.WindowedList
import app.reader404.library.TreeSource
import app.reader404.library.TreePlacement
import app.reader404.library.WindowedTree
import app.reader404.library.WindowedSource

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.SavedStateHandle
import java.io.Closeable
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged

internal enum class FolderRowKind {
    DEVICE,
    ROOT,
    DIRECTORY,
    FILE,
}

internal data class FolderRow(
    val id: String,
    val title: String,
    val detail: String,
    val kind: FolderRowKind,
    val entry: DirectoryItem? = null,
)

internal data class FolderLocation(val tree: String = "", val path: String = "")

internal class ScopedListMemory(
    private val saved: SavedStateHandle,
    private val namespace: String,
) {
    fun root() = ListScrollMemory(saved, "$namespace:root")

    fun forLocation(key: String): ListScrollMemory {
        if (key.isEmpty()) return root()
        val hash =
            MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).take(12).joinToString(
                ""
            ) {
                (it.toInt() and 255).toString(16).padStart(2, '0')
            }
        val prefix = "$namespace:$hash"
        val recent = saved.get<ArrayList<String>>("$namespace:recent") ?: arrayListOf()
        recent.remove(prefix)
        recent.add(prefix)
        while (recent.size > 24) {
            val old = recent.removeAt(0)
            saved.remove<IntArray>("$old:all")
            saved.remove<IntArray>("$old:filter")
            saved.remove<String>("$old:query")
        }
        saved["$namespace:recent"] = recent
        return ListScrollMemory(saved, prefix)
    }
}

/** One active location, with disk-backed directory data and a bounded remembered viewport. */
internal class FolderBrowser(
    private val scope: CoroutineScope,
    context: Context,
    private val library: LibraryRepository,
    saved: SavedStateHandle,
    private val cacheReady: Deferred<Unit>,
    private val directoriesOnly: Boolean = false,
) : Closeable {
    private val context = context.applicationContext
    private val memory = ScopedListMemory(saved, if (directoriesOnly) "destination" else "folders")
    private var invalidated = false
    private val retired = ConcurrentHashMap.newKeySet<Job>()
    var current: Page? = null
        private set

    inner class Page
    internal constructor(val location: FolderLocation, val storage: StorageAccess) : Closeable {
        private val owner = SupervisorJob(scope.coroutineContext[Job])
        private val lifetime = CoroutineScope(scope.coroutineContext + owner)
        val directory =
            if (location.tree.isEmpty() || location.tree == DeviceStorage.ROOT) null
            else
                DirectorySource(
                    lifetime,
                    context,
                    storage,
                    location.tree,
                    location.path,
                    cacheReady,
                    directoriesOnly,
                )
        private val title =
            MutableStateFlow(
                if (location.tree.isEmpty() || location.tree == DeviceStorage.ROOT)
                    context.getString(R.string.folders)
                else Uri.decode(location.path.ifEmpty { location.tree })
            )
        val breadcrumb = title.asStateFlow()
        val scroll =
            memory.forLocation(
                if (location.tree.isEmpty()) "" else location.tree + "\n" + location.path
            )
        val source: WindowedSource<FolderRow> =
            directory?.let { files ->
                object : WindowedSource<FolderRow> {
                    override suspend fun count(query: String) = files.count(query)

                    override suspend fun window(query: String, start: Int, limit: Int) =
                        files.window(query, start, limit).map {
                            FolderRow(
                                it.row.uri,
                                it.row.name,
                                "",
                                if (it.row.directory) FolderRowKind.DIRECTORY
                                else FolderRowKind.FILE,
                                it,
                            )
                        }

                    override suspend fun close() = files.close()
                }
            } ?: RootSource(location.tree == DeviceStorage.ROOT)
        val rows = WindowedList(lifetime, source)

        init {
            if (directory != null)
                lifetime.launch {
                    try {
                        val rootName =
                            library.folderName(location.tree)
                                ?: readWithCancellation {
                                    storage.name(storage.root(location.tree))
                                }
                        title.value =
                            rootName +
                                if (location.path.isEmpty()) ""
                                else " › " + location.path.replace("/", " › ")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        /* The list reports access errors; the breadcrumb is optional metadata. */
                    }
                }
        }

        override fun close() {
            rows.close()
            owner.cancel()
        }

        suspend fun awaitClosed() {
            rows.awaitClosed()
            owner.join()
        }
    }

    private var treeModel: WindowedTree<FolderRow>? = null
    private var treeStorage: StorageAccess? = null
    val treeScroll = memory.forLocation("tree")

    inner class TreeBranch internal constructor(val page: Page) : TreeSource<FolderRow> {
        private val selectionObserver = page.directory?.let { directory -> scope.launch {
            directory.progress.map { it.selected }.distinctUntilChanged().drop(1).collect { treeModel?.refresh() }
        } }
        override fun key(row: FolderRow) = row.id
        override fun childrenType(row: FolderRow) = row.kind != FolderRowKind.FILE
        override suspend fun count(query: String) = page.source.count(query)
        override suspend fun window(query: String, start: Int, limit: Int) = page.source.window(query, start, limit)
        override suspend fun placement(row: FolderRow, query: String): TreePlacement? {
            page.directory?.let { return it.placement(row.id, query) }
            if (page.location.tree == DeviceStorage.ROOT) {
                val all = page.source.window("", 0, 64)
                val index = all.indexOfFirst { it.id == row.id }
                if (index < 0) return null
                return TreePlacement(all.take(index).count { ListMatching.matches(query, it.title, it.detail) },
                    ListMatching.matches(query, row.title, row.detail), index)
            }
            if (row.kind == FolderRowKind.DEVICE)
                return if (!DeviceStorage.granted(context)) null else TreePlacement(0,
                    ListMatching.matches(query, row.title, row.detail))
            val before = library.folderBefore(row.id, query) ?: return null
            val device = if (DeviceStorage.granted(context) && ListMatching.matches(query,
                context.getString(R.string.device_storage), context.getString(R.string.device_storage_desc))) 1 else 0
            return TreePlacement(before + device, ListMatching.matches(query,
                row.title, row.id, Uri.decode(row.id)),
                (library.folderBefore(row.id, "") ?: 0) + if (DeviceStorage.granted(context)) 1 else 0)
        }
        override fun children(row: FolderRow): TreeSource<FolderRow>? {
            val location = when (row.kind) {
                FolderRowKind.FILE -> return null
                FolderRowKind.DEVICE -> FolderLocation(DeviceStorage.ROOT)
                FolderRowKind.ROOT -> FolderLocation(row.id)
                FolderRowKind.DIRECTORY -> FolderLocation(page.location.tree,
                    if (page.location.path.isEmpty()) row.title else page.location.path + "/" + row.title)
            }
            return TreeBranch(Page(location, page.storage))
        }
        override suspend fun close() { selectionObserver?.cancelAndJoin(); page.close(); page.awaitClosed() }
    }

    fun tree(storage: StorageAccess, query: String): WindowedTree<FolderRow> {
        if (treeModel == null || treeStorage !== storage) {
            treeModel?.let { old ->
                current = null
                old.close()
                val job = scope.launch(NonCancellable) { old.awaitClosed() }
                retired.add(job); job.invokeOnCompletion { retired.remove(job) }
            }
            treeStorage = storage
            treeModel = WindowedTree(scope) { TreeBranch(Page(FolderLocation(), storage)) }
        }
        val model = requireNotNull(treeModel)
        model.select(query)
        model.refresh(rebuild = invalidated)
        invalidated = false
        if (current == null || model.sources().none { (it as TreeBranch).page === current })
            current = (model.sources().first() as TreeBranch).page
        return model
    }

    fun focusTree(page: Page) { current = page }

    private inner class RootSource(private val volumes: Boolean) : WindowedSource<FolderRow> {
        private suspend fun device(query: String): FolderRow? {
            if (!DeviceStorage.granted(context)) return null
            val title = context.getString(R.string.device_storage)
            val detail = context.getString(R.string.device_storage_desc)
            return if (ListMatching.matches(query, title, detail))
                FolderRow(DeviceStorage.ROOT, title, detail, FolderRowKind.DEVICE)
            else null
        }

        private suspend fun volumes(query: String): List<FolderRow> =
            withContext(Dispatchers.IO) {
                if (!DeviceStorage.granted(context)) return@withContext emptyList()
                DeviceStorage.volumes(context)
                    .map { volume ->
                        val label =
                            if (volume == Environment.getExternalStorageDirectory())
                                context.getString(R.string.device_internal)
                            else volume.name
                        FolderRow(
                            Uri.fromFile(volume).toString(),
                            label,
                            volume.absolutePath,
                            FolderRowKind.ROOT,
                        )
                    }
                    .filter { ListMatching.matches(query, it.title, it.detail) }
            }

        override suspend fun count(query: String): Int =
            if (volumes) volumes(query).size
            else library.folderCount(query) + if (device(query) == null) 0 else 1

        override suspend fun window(query: String, start: Int, limit: Int): List<FolderRow> {
            if (volumes) return volumes(query).drop(start).take(limit)
            val device = device(query)
            val result = ArrayList<FolderRow>(limit)
            if (start == 0 && device != null) result.add(device)
            val offset = (start - if (device == null) 0 else 1).coerceAtLeast(0)
            val remaining = limit - result.size
            if (remaining > 0)
                result.addAll(
                    library.folderWindow(query, offset, remaining).map {
                        FolderRow(
                            it.uri,
                            it.name,
                            Uri.parse(it.uri).authority.orEmpty() +
                                " · " +
                                Uri.decode(it.uri.substringAfterLast('/')),
                            FolderRowKind.ROOT,
                        )
                    }
                )
            return result
        }
    }

    fun present(location: FolderLocation, storage: StorageAccess, query: String): Page {
        val previous = current
        if (
            previous == null ||
                previous.location != location ||
                previous.storage !== storage ||
                invalidated
        ) {
            retire()
            invalidated = false
            current = Page(location, storage)
        }
        return requireNotNull(current).also {
            it.rows.select(
                query,
                refresh = location.tree.isEmpty() || location.tree == DeviceStorage.ROOT,
            )
        }
    }

    fun invalidate() {
        invalidated = true
    }

    private fun retire() {
        val previous = current ?: return
        current = null
        previous.close()
        val job = scope.launch(NonCancellable) { previous.awaitClosed() }
        retired.add(job)
        job.invokeOnCompletion { retired.remove(job) }
    }

    override fun close() {
        val tree = treeModel
        if (tree != null) {
            current = null
            tree.close()
        } else retire()
    }

    suspend fun awaitClosed() {
        treeModel?.awaitClosed()
        ArrayList(retired).joinAll()
    }
}
