package app.reader404.storage

import app.reader404.DeviceStorage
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

internal data class FileTransferPlan(
    val index: DirectoryIndex?,
    val document: DocumentSnapshot?,
    val move: Boolean,
    val tracked: Set<String>,
)

internal sealed interface FileDialog {
    data class FolderMenu(val page: FolderBrowser.Page) : FileDialog

    data class DocumentMenu(val document: DocumentSnapshot) : FileDialog

    data class Input(
        val title: Int,
        val location: FolderLocation? = null,
        val document: DocumentSnapshot? = null,
    ) : FileDialog

    data class Collision(val plan: FileTransferPlan) : FileDialog

    data class Destination(
        val plan: FileTransferPlan,
        val policy: FileOperations.Collision,
        val location: FolderLocation = FolderLocation(),
        val retry: Int = 0,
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
        val index = old?.index ?: return
        val job = lifetime.launch(NonCancellable + Dispatchers.IO) { index.close() }
        cleanups.add(job)
        job.invokeOnCompletion { cleanups.remove(job) }
    }

    fun dismiss() {
        ++epoch
        state.value = null
        destinations.close()
        retireSelection()
    }

    fun menu(page: FolderBrowser.Page) {
        if (closed || tasks.busy) return
        dismiss()
        state.value = FileDialog.FolderMenu(page)
    }

    fun menu(document: DocumentSnapshot) {
        if (closed || tasks.busy) return
        dismiss()
        state.value = FileDialog.DocumentMenu(document)
    }

    private fun launch(operation: suspend () -> Unit) {
        lifetime.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state.value = FileDialog.Error(FileTasks.message(error))
            }
        }
    }

    fun action(id: String, tracked: Set<String>) {
        val dialog = state.value ?: return
        when (dialog) {
            is FileDialog.FolderMenu -> {
                val page = dialog.page
                val source = page.directory ?: return
                dismiss()
                when (id) {
                    "create" ->
                        state.value = FileDialog.Input(R.string.file_create_folder, page.location)
                    "all",
                    "clear" ->
                        launch {
                            if (id == "all") source.selectAll(page.rows.changes.value.query)
                            else source.clearSelection()
                            page.rows.select(page.rows.changes.value.query, refresh = true)
                        }
                    "copy",
                    "move",
                    "rename" -> {
                        val token = epoch
                        launch {
                            var lease: DirectoryIndex? = null
                            try {
                                lease = source.retainSelection()
                                if (token != epoch || closed) return@launch
                                if (id == "rename") {
                                    val snapshot =
                                        withContext(Dispatchers.IO) {
                                            lease.selectedRows().use { cursor ->
                                                if (cursor.moveToFirst())
                                                    DocumentSnapshot.capture(
                                                        FileTasks.rowRef(
                                                            lease,
                                                            DirectoryIndex.row(cursor),
                                                        )
                                                    )
                                                else null
                                            }
                                        }
                                    if (token == epoch && snapshot != null)
                                        state.value =
                                            FileDialog.Input(
                                                R.string.file_rename,
                                                document = snapshot,
                                            )
                                } else {
                                    val plan = FileTransferPlan(lease, null, id == "move", tracked)
                                    selection = plan
                                    lease = null
                                    state.value = FileDialog.Collision(plan)
                                }
                            } finally {
                                lease?.let { index ->
                                    withContext(NonCancellable + Dispatchers.IO) { index.close() }
                                }
                            }
                        }
                    }
                }
            }
            is FileDialog.DocumentMenu -> {
                dismiss()
                if (id == "rename")
                    state.value = FileDialog.Input(R.string.file_rename, document = dialog.document)
                else {
                    val plan = FileTransferPlan(null, dialog.document, id == "move", tracked)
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

    fun browse(row: FolderRow) {
        val current = state.value as? FileDialog.Destination ?: return
        val location =
            when (row.kind) {
                FolderRowKind.DEVICE -> FolderLocation(DeviceStorage.ROOT)
                FolderRowKind.ROOT -> FolderLocation(row.id)
                FolderRowKind.DIRECTORY ->
                    FolderLocation(
                        current.location.tree,
                        if (current.location.path.isEmpty()) row.title
                        else current.location.path + "/" + row.title,
                    )
                else -> return
            }
        state.value = current.copy(location = location)
    }

    fun retry() {
        val current = state.value as? FileDialog.Destination ?: return
        destinations.invalidate()
        state.value = current.copy(retry = current.retry + 1)
    }

    fun up() {
        val current = state.value as? FileDialog.Destination ?: return
        val location = current.location
        state.value =
            current.copy(
                location =
                    when {
                        location.path.isNotEmpty() ->
                            location.copy(path = SafePaths.parent(location.path))
                        location.tree.startsWith("file:") -> FolderLocation(DeviceStorage.ROOT)
                        else -> FolderLocation()
                    }
            )
    }

    fun input(storage: StorageAccess, name: String) {
        val current = state.value as? FileDialog.Input ?: return
        state.value = null
        if (current.document != null) tasks.rename(storage, current.document, name)
        else tasks.create(storage, requireNotNull(current.location), name)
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
                current.plan.index,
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
