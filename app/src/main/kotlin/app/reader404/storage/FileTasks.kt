package app.reader404.storage

import app.reader404.R
import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryRepository

import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.SystemClock
import android.provider.DocumentsContract
import java.io.Closeable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class FileDestination(val tree: String, val path: String, val uri: Uri)

internal data class FileTaskState(
    val id: Long = 0,
    val title: Int = R.string.file_actions,
    val running: Boolean = false,
    val completed: Int = 0,
    val skipped: Int = 0,
    val name: String = "",
    val bytes: Long = 0,
    val cancelled: Boolean = false,
    val failure: Int? = null,
    val failureName: String = "",
    val relocated: Map<String, DocumentSnapshot> = emptyMap(),
)

/**
 * Accepted file commands belong to the ViewModel. No Activity, dialog or UI callback enters a job.
 */
internal class FileTasks(
    scope: CoroutineScope,
    private val library: LibraryRepository,
) : Closeable {
    private val owner = SupervisorJob(scope.coroutineContext[Job])
    private val lifetime = CoroutineScope(scope.coroutineContext + owner)
    private val state = MutableStateFlow(FileTaskState())
    val changes = state.asStateFlow()
    private var task: Job? = null
    private var signal: CancellationSignal? = null
    private var closed = false
    private var serial = 0L
    val busy
        get() = state.value.running

    private fun start(title: Int, operation: suspend (CancellationSignal) -> Unit): Boolean {
        if (closed || busy) return false
        val cancel = CancellationSignal()
        signal = cancel
        state.value = FileTaskState(id = ++serial, title = title, running = true)
        task =
            lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
                // Cancellation is explicit, and copy/verify/delete must finish its safe boundary
                // first.
                withContext(NonCancellable) {
                    var failure: Int? = null
                    var failureName = ""
                    try {
                        withContext(Dispatchers.IO) { operation(cancel) }
                    } catch (_: OperationCanceledException) {
                        cancel.cancel()
                    } catch (error: Exception) {
                        failure = message(error)
                        failureName = (error as? FileNameConflict)?.fileName.orEmpty()
                    } finally {
                        state.update {
                            it.copy(
                                running = false,
                                cancelled = cancel.isCanceled,
                                failure = failure,
                                failureName = failureName,
                            )
                        }
                    }
                }
            }
        return true
    }

    fun create(storage: StorageAccess, location: FolderLocation, name: String): Boolean =
        start(R.string.file_create_folder) { cancel ->
            cancel.throwIfCanceled()
            FileOperations(storage)
                .create(
                    storage.resolve(location.tree, location.path),
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    name,
                )
            state.update { it.copy(completed = 1) }
        }

    fun rename(storage: StorageAccess, source: DocumentSnapshot, name: String): Boolean =
        start(R.string.file_rename) { cancel ->
            cancel.throwIfCanceled()
            val ref = source.restore()
            library.prepareFileState(source)
            val sourceUri = Uri.parse(ref.uri)
            val parent = if (ref.tree.isNotEmpty()) storage.resolve(ref.tree, SafePaths.parent(ref.path))
                else if (sourceUri.scheme == "file") java.io.File(sourceUri.path!!).parentFile?.let(Uri::fromFile) else null
            val target = FileOperations(storage).renameChecked(sourceUri, parent, name)
            val next =
                ref.copy().apply {
                    uri = target.toString()
                    this.name = storage.name(target)
                    val parent = SafePaths.parent(ref.path)
                    path = if (parent.isEmpty()) this.name else "$parent/${this.name}"
                }
            val snapshot = DocumentSnapshot.capture(next)
            library.relocate(ref.uri, snapshot)
            state.update { it.copy(completed = 1, relocated = mapOf(ref.id() to snapshot)) }
        }

    /** Ownership of the retained index is transferred, including when a command is refused. */
    fun transfer(
        storage: StorageAccess,
        indexes: List<DirectoryIndex>,
        single: DocumentSnapshot?,
        destination: FileDestination,
        move: Boolean,
        collision: FileOperations.Collision,
        tracked: Set<String>,
    ): Boolean {
        val accepted =
            start(if (move) R.string.file_move else R.string.file_copy) { cancel ->
                try {
                    val operations = FileOperations(storage) { previous, target ->
                        library.locations.contentChanged((previous ?: target).toString(), target.toString())
                    }
                    var lastProgress = 0L
                    suspend fun copy(ref: DocRef) {
                        cancel.throwIfCanceled()
                        library.prepareFileState(DocumentSnapshot.capture(ref))
                        state.update { it.copy(name = ref.name, bytes = 0) }
                        val result =
                            operations.copy(
                                Uri.parse(ref.uri),
                                destination.uri,
                                ref.name,
                                ref.mime,
                                move,
                                collision,
                                cancel,
                            ) { bytes ->
                                val now = SystemClock.uptimeMillis()
                                if (now - lastProgress >= 150) {
                                    lastProgress = now
                                    state.update { it.copy(name = ref.name, bytes = bytes) }
                                }
                            }
                        if (!result.skipped && result.target!=null) {
                            val next =
                                ref.copy().apply {
                                    uri = requireNotNull(result.target).toString()
                                    name = result.name
                                    tree = destination.tree
                                    path =
                                        if (destination.path.isEmpty()) name
                                        else "${destination.path}/$name"
                                }
                            val snapshot = DocumentSnapshot.capture(next)
                            if(result.moved) library.relocate(ref.uri, snapshot)
                            else library.copyState(DocumentSnapshot.capture(ref),snapshot)
                            if (result.moved && ref.id() in tracked)
                                state.update {
                                    it.copy(relocated = it.relocated + (ref.id() to snapshot))
                                }
                        }
                        state.update {
                            if (result.skipped) it.copy(skipped = it.skipped + 1)
                            else it.copy(completed = it.completed + 1)
                        }
                    }
                    if (single != null) copy(single.restore())
                    else for (index in indexes)
                        index.selectedRows().use { cursor ->
                            while (cursor.moveToNext()) {
                                val row = DirectoryIndex.row(cursor)
                                copy(rowRef(index, row))
                            }
                        }
                } finally {
                    indexes.forEach { it.close() }
                }
            }
        if (!accepted) indexes.forEach { it.close() }
        return accepted
    }

    fun cancel() {
        signal?.cancel()
    }

    fun acknowledge(id: Long) {
        if (state.value.id == id && !busy) state.value = FileTaskState()
    }

    override fun close() {
        closed = true
        cancel()
        owner.cancel()
    }

    suspend fun awaitClosed() {
        task?.join()
        owner.join()
    }

    companion object {
        fun rowRef(index: DirectoryIndex, row: DirectoryIndex.Row) =
            DocRef(row.uri).apply {
                name = row.name
                mime = row.mime
                tree = index.tree
                path = if (index.path.isEmpty()) name else "${index.path}/$name"
            }

        fun message(error: Exception): Int =
            if (error is java.nio.file.FileAlreadyExistsException) R.string.file_exists_error
            else if (error is SecurityException) R.string.file_access_error
            else
                when (error.message) {
                    "file_exists" -> R.string.file_exists_error
                    "file_same" -> R.string.file_same_error
                    "file_name_invalid" -> R.string.file_name_error
                    "file_source_changed" -> R.string.file_changed_error
                    "file_verify_failed" -> R.string.file_verify_error
                    else -> R.string.file_operation_failed
                }
    }
}
