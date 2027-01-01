package app.reader404.storage

import app.reader404.R
import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryRepository

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import app.reader404.library.TreeRow
import app.reader404.library.WindowedTree
import app.reader404.library.launchCleanup

internal data class FileTransferPlan(
    val indexes: List<DirectoryIndex>,
    val document: DocumentSnapshot?,
    val move: Boolean,
    val tracked: Set<String>,
)

internal sealed interface FileDialog {
    data class FolderMenu(val page: FolderBrowser.Page, val sources: List<DirectorySource>) : FileDialog

    data class DocumentMenu(val document: DocumentSnapshot, val anchor: String? = null) : FileDialog

    data class Input(
        val title: Int,
        val location: FolderLocation? = null,
        val document: DocumentSnapshot? = null,
        val value: String = document?.restore()?.name.orEmpty(),
        val submitting: Boolean = false,
        val failure: Int? = null,
        val failureName: String = "",
        val tracked: Set<String> = emptySet(),
    ) : FileDialog

    data class Collision(val plan: FileTransferPlan) : FileDialog

    data class Destination(
        val plan: FileTransferPlan,
        val policy: FileOperations.Collision,
        val location: FolderLocation = FolderLocation(),
        val retry: Int = 0,
        val label: String = "",
        val failure: Int? = null,
    ) : FileDialog

    data class Error(val message: Int) : FileDialog
}

/** Modal workflow owns temporary selection leases and destination browsing across recreation. */
internal class FileWorkflow(
    scope: CoroutineScope,
    context: Context,
    library: LibraryRepository,
    saved: SavedStateHandle,
    cacheReady: Deferred<Unit>,
    private val tasks: FileTasks,
) : Closeable {
    private val owner = SupervisorJob(scope.coroutineContext[Job])
    private val lifetime = CoroutineScope(scope.coroutineContext + owner)
    val destinations = FolderBrowser(lifetime, context, library, saved, cacheReady, true)
    private val state = MutableStateFlow<FileDialog?>(null)
    val changes = state.asStateFlow()
    private var selection: FileTransferPlan? = null
    private val cleanups = ConcurrentHashMap.newKeySet<Job>()
    private var epoch = 0
    private var closed = false

    private fun retireSelection() {
        val old = selection
        selection = null
        val indexes = old?.indexes ?: return
        val job = lifetime.launchCleanup(Dispatchers.IO) { indexes.forEach { it.close() } }
        cleanups.add(job)
        job.invokeOnCompletion { cleanups.remove(job) }
    }

    fun dismiss() {
        ++epoch
        state.value = null
        destinations.close()
        destinationTree = null
        retireSelection()
    }

    fun menu(page: FolderBrowser.Page, sources: List<DirectorySource>) {
        if (closed || tasks.busy) return
        dismiss()
        state.value = FileDialog.FolderMenu(page, sources)
    }

    @JvmOverloads
    fun menu(document: DocumentSnapshot, anchor: String? = null) {
        if (closed || tasks.busy) return
        dismiss()
        state.value = FileDialog.DocumentMenu(document, anchor)
    }

    fun transferSelection(sources: List<DirectorySource>, move: Boolean, tracked: Set<String>) {
        if (closed || tasks.busy || sources.isEmpty()) return
        if (!move && sources.any { it.progress.value.selectedFolders > 0 }) return
        dismiss()
        val token = epoch
        launch {
            val indexes = ArrayList<DirectoryIndex>()
            try {
                for (source in sources) indexes.add(source.retainSelection())
                if (token != epoch || closed) return@launch
                val plan = FileTransferPlan(indexes.toList(), null, move, tracked)
                indexes.clear()
                selection = plan
                state.value = FileDialog.Collision(plan)
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { indexes.forEach { it.close() } }
            }
        }
    }

    private fun launch(operation: suspend () -> Unit) {
        val token = epoch
        val expected = state.value
        lifetime.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (!closed && token == epoch && state.value === expected)
                    state.value = FileDialog.Error(FileTasks.message(error))
            }
        }
    }

    fun action(id: String, tracked: Set<String>) {
        val dialog = state.value ?: return
        when (dialog) {
            is FileDialog.FolderMenu -> {
                if (id == "copy" && dialog.sources.any { it.progress.value.selectedFolders > 0 }) return
                val page = dialog.page
                val source = page.directory ?: return
                if (id == "copy" || id == "move") {
                    transferSelection(dialog.sources, id == "move", tracked)
                    return
                }
                dismiss()
                when (id) {
                    "create" -> state.value = FileDialog.Input(R.string.file_create_folder, page.location)
                    "all", "clear" -> launch {
                        if (id == "all") source.selectAll(page.rows.changes.value.query)
                        else dialog.sources.forEach { it.clearSelection() }
                        page.rows.select(page.rows.changes.value.query, refresh = true)
                    }
                    "rename" -> {
                        val selected = dialog.sources.singleOrNull { it.progress.value.selected > 0 } ?: return
                        val token = epoch
                        launch {
                            val lease = selected.retainSelection()
                            try {
                                val snapshot = withContext(Dispatchers.IO) {
                                    lease.selectedRows().use { cursor ->
                                        if (cursor.moveToFirst()) DocumentSnapshot.capture(FileTasks.rowRef(lease, DirectoryIndex.row(cursor))) else null
                                    }
                                }
                                if (token == epoch && snapshot != null)
                                    state.value = FileDialog.Input(R.string.file_rename, document = snapshot, tracked = tracked)
                            } finally { withContext(NonCancellable + Dispatchers.IO) { lease.close() } }
                        }
                    }
                }
            }
            is FileDialog.DocumentMenu -> {
                if (dialog.document.restore().mime == android.provider.DocumentsContract.Document.MIME_TYPE_DIR && id !in setOf("move", "rename")) return
                dismiss()
                if (id == "rename")
                    state.value = FileDialog.Input(R.string.file_rename, document = dialog.document, tracked = tracked)
                else {
                    val plan = FileTransferPlan(emptyList(), dialog.document, id == "move", tracked)
                    selection = plan
                    state.value = FileDialog.Collision(plan)
                }
            }
            else -> Unit
        }
    }

    fun collision(policy: FileOperations.Collision) {
        val current = state.value as? FileDialog.Collision ?: return
        state.value = FileDialog.Destination(current.plan, policy)
    }

    fun selectDestination(node: TreeRow<FolderRow>) {
        val current = state.value as? FileDialog.Destination ?: return
        val tree = destinationTree ?: return
        val branch = tree.source(node) as? FolderBrowser.TreeBranch ?: return
        val owner = branch.page
        val row = node.value
        val location = when (row.kind) {
            FolderRowKind.ROOT -> FolderLocation(row.id)
            FolderRowKind.DIRECTORY -> FolderLocation(owner.location.tree,
                if (owner.location.path.isEmpty()) row.title else owner.location.path + "/" + row.title)
            else -> return
        }
        state.value = current.copy(location = location,
            label = if (row.kind == FolderRowKind.ROOT) row.title else owner.breadcrumb.value + " › " + row.title,
            failure = null)
    }

    var destinationTree: WindowedTree<FolderRow>? = null
        private set

    fun destinationTree(storage: StorageAccess): WindowedTree<FolderRow> =
        destinations.tree(storage, "").also { destinationTree = it }

    fun expandDestination(node: TreeRow<FolderRow>) {
        val current = state.value as? FileDialog.Destination ?: return
        val tree = destinationTree ?: return
        if (tree.source(node) == null) return
        if (!tree.toggle(node))
            state.value = current.copy(failure = R.string.tree_branch_limit)
    }

    fun retry() {
        val current = state.value as? FileDialog.Destination ?: return
        destinations.invalidate()
        state.value = current.copy(retry = current.retry + 1, failure = null)
    }

    fun inputName(value: String) {
        val current = state.value as? FileDialog.Input ?: return
        if (!current.submitting) state.value = current.copy(value = value, failure = null, failureName = "")
    }

    fun input(storage: StorageAccess, name: String) {
        val current = state.value as? FileDialog.Input ?: return
        if (current.submitting || tasks.busy) return
        val token = epoch
        state.value = current.copy(value = name, submitting = true, failure = null)
        val accepted = if (current.document != null) tasks.rename(storage, current.document, name, current.tracked)
            else tasks.create(storage, requireNotNull(current.location), name)
        if (!accepted) { state.value = current; return }
        val id = tasks.changes.value.id
        lifetime.launch {
            val result = tasks.changes.first { it.id == id && !it.running }
            if (token != epoch || closed) return@launch
            tasks.acknowledge(id)
            state.value = if (result.failure == null) null else current.copy(value = name,
                failure = result.failure, failureName = result.failureName)
        }
    }

    fun choose(storage: StorageAccess) {
        val current = state.value as? FileDialog.Destination ?: return
        if (current.location.tree.isEmpty() || current.location.tree == DeviceStorage.ROOT) return
        val token = epoch
        launch {
            val location = current.location
            val destination = readWithCancellation {
                FileDestination(
                    location.tree,
                    location.path,
                    storage.resolve(location.tree, location.path),
                )
            }
            if (token != epoch || state.value != current) return@launch
            selection = null // Ownership passes to FileTasks before the modal is removed.
            state.value = null
            destinations.close()
            tasks.transfer(
                storage,
                current.plan.indexes,
                current.plan.document,
                destination,
                current.plan.move,
                current.policy,
                current.plan.tracked,
            )
        }
    }

    override fun close() {
        closed = true
        dismiss()
        owner.cancel()
    }

    suspend fun awaitClosed() {
        owner.join()
        ArrayList(cleanups).joinAll()
        destinations.awaitClosed()
    }
}
