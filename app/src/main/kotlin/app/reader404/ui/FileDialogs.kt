package app.reader404.ui

import app.reader404.R
import app.reader404.library.DocumentSnapshot
import app.reader404.storage.FileDialog
import app.reader404.storage.FileOperations
import app.reader404.storage.FileTasks
import app.reader404.storage.FileWorkflow
import app.reader404.storage.StorageAccess

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun FileDialogs(
    workflow: FileWorkflow,
    tasks: FileTasks,
    storage: StorageAccess,
) {
    val dialog by workflow.changes.collectAsStateWithLifecycle()
    val task by tasks.changes.collectAsStateWithLifecycle()
    when (val current = dialog) {
        is FileDialog.FolderMenu, is FileDialog.DocumentMenu -> Unit // Menus are anchored beside their buttons.
        is FileDialog.Input -> {
            AlertDialog(
                onDismissRequest = { if (!current.submitting) workflow.dismiss() },
                title = { Text(stringResource(current.title)) },
                text = {
                    OutlinedTextField(
                        current.value,
                        workflow::inputName,
                        enabled = !current.submitting,
                        isError = current.failure != null,
                        supportingText = current.failure?.let { failure -> { Text(fileFailure(failure, current.failureName)) } },
                        singleLine = true,
                        modifier = Modifier.testTag("file-name"),
                    )
                },
                confirmButton = {
                    TextButton(
                        { workflow.input(storage, current.value) },
                        enabled = !current.submitting && current.value.isNotBlank(),
                        modifier = Modifier.testTag("file-name-confirm"),
                    ) {
                        Text(stringResource(android.R.string.ok))
                    }
                },
                dismissButton = {
                    TextButton(workflow::dismiss, enabled = !current.submitting) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
        is FileDialog.Collision ->
            FileChoiceDialog(
                R.string.file_collision,
                listOf(R.string.file_keep_both, R.string.file_replace, R.string.file_skip),
                { workflow.collision(FileOperations.Collision.entries[it]) },
                workflow::dismiss,
            )
        is FileDialog.Destination -> DestinationDialog(current, workflow, storage)
        is FileDialog.Error ->
            AlertDialog(
                onDismissRequest = workflow::dismiss,
                title = { Text(stringResource(R.string.file_actions)) },
                text = { Text(stringResource(current.message)) },
                confirmButton = {
                    TextButton(workflow::dismiss) { Text(stringResource(android.R.string.ok)) }
                },
            )
        null -> Unit
    }
    if (task.id != 0L && dialog !is FileDialog.Input)
        AlertDialog(
            onDismissRequest = {},
            properties =
                DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text(stringResource(task.title)) },
            text = {
                Column {
                    if (task.running) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (task.name.isNotEmpty()) Text(task.name, Modifier.padding(vertical = 12.dp))
                    Text(stringResource(R.string.file_completed, task.completed, task.skipped))
                    if (task.running) Text("${task.bytes / 1024} KiB")
                    if (task.cancelled) Text(stringResource(R.string.file_cancelled))
                    task.failure?.let { Text(fileFailure(it, task.failureName)) }
                }
            },
            confirmButton = {
                TextButton(
                    { if (task.running) tasks.cancel() else tasks.acknowledge(task.id) },
                    Modifier.testTag(if (task.running) "file-task-cancel" else "file-task-close"),
                ) {
                    Text(stringResource(if (task.running) R.string.cancel else android.R.string.ok))
                }
            },
        )
}

private data class FileMenuItem(
    val id: String,
    val label: Int,
    val enabled: Boolean = true,
    val count: Int? = null,
)

@Composable
internal fun FileMenus(
    workflow: FileWorkflow, anchor: String?,
    openWith: (DocumentSnapshot) -> Unit, share: (DocumentSnapshot) -> Unit,
    selectRow: (() -> Unit)? = null,
    tracked: () -> Set<String>,
) {
    val current by workflow.changes.collectAsStateWithLifecycle()
    DisposableEffect(workflow, anchor) {
        onDispose {
            val menu = workflow.changes.value
            if (menu is FileDialog.DocumentMenu && menu.anchor == anchor)
                workflow.dismiss()
        }
    }
    val items: List<FileMenuItem>
    val action: (String) -> Unit
    when (val menu = current) {
        is FileDialog.FolderMenu -> {
            if (anchor != null) return
            val states = menu.sources.map { it.progress.collectAsStateWithLifecycle().value }
            val selected = states.sumOf { it.selected }
            val filesOnly = states.none { it.selectedFolders > 0 }
            items = listOf(
                FileMenuItem("create", R.string.file_create_folder),
                FileMenuItem("all", R.string.file_select_all),
                FileMenuItem("clear", R.string.file_selection_clear, selected > 0, selected),
                FileMenuItem("copy", R.string.file_copy, selected > 0 && filesOnly),
                FileMenuItem("move", R.string.file_move, selected > 0),
                FileMenuItem("rename", R.string.file_rename, selected == 1),
            )
            action = { workflow.action(it, tracked()) }
        }
        is FileDialog.DocumentMenu -> {
            val ref = menu.document.restore()
            if (anchor != menu.anchor) return
            val folder = ref.mime == android.provider.DocumentsContract.Document.MIME_TYPE_DIR
            items = if (folder) listOf(FileMenuItem("select", R.string.file_select, selectRow != null),
                FileMenuItem("move", R.string.file_move), FileMenuItem("rename", R.string.file_rename)) else
                listOf(FileMenuItem("open", R.string.open_with), FileMenuItem("share", R.string.share_document)) +
                (if (ref.uri.startsWith("http")) emptyList() else listOf(
                    FileMenuItem("copy", R.string.file_copy), FileMenuItem("move", R.string.file_move),
                    FileMenuItem("rename", R.string.file_rename)))
            action = { id ->
                when (id) {
                    "open" -> { workflow.dismiss(); openWith(menu.document) }
                    "share" -> { workflow.dismiss(); share(menu.document) }
                    "select" -> { workflow.dismiss(); selectRow?.invoke() }
                    else -> workflow.action(id, tracked())
                }
            }
        }
        else -> return
    }
    DropdownMenu(expanded = true, onDismissRequest = workflow::dismiss,
        modifier = Modifier.widthIn(min = 208.dp, max = 280.dp).testTag("file-actions-menu")) {
        items.forEach { item ->
            if (item.id == "copy" && current is FileDialog.FolderMenu) HorizontalDivider()
            DropdownMenuItem(
                text = { Text(if (item.count == null) stringResource(item.label) else stringResource(item.label, item.count)) },
                enabled = item.enabled, modifier = Modifier.testTag("file-action:${item.id}"),
                leadingIcon = { ReaderGlyph(when (item.id) {
                    "create" -> "folder"; "all", "select" -> "check"; "clear" -> "close"; "copy" -> "copy"
                    "move" -> "move"; "open" -> "open"; "share" -> "share"; else -> "edit"
                }) },
                onClick = { action(item.id) },
            )
        }
    }
}

@Composable
private fun DestinationDialog(
    current: FileDialog.Destination,
    workflow: FileWorkflow,
    storage: StorageAccess,
) {
    val tree = remember(workflow, storage, current.retry) { workflow.destinationTree(storage) }
    val data by tree.rows.changes.collectAsStateWithLifecycle()
    AlertDialog(
        onDismissRequest = workflow::dismiss,
        title = { Text(stringResource(R.string.file_destination)) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                    DestinationFolderTree(tree, workflow.destinations.treeScroll, current.location,
                        workflow::selectDestination, workflow::expandDestination, workflow::retry)
                }
                if (current.label.isNotEmpty()) Text(current.label, style = MaterialTheme.typography.bodySmall)
                current.failure?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                { workflow.choose(storage) },
                enabled = current.location.tree.isNotEmpty() && current.location.tree != app.reader404.storage.DeviceStorage.ROOT &&
                    !data.loading && data.failure == null,
                modifier = Modifier.testTag("file-destination-confirm"),
            ) { Text(stringResource(if (current.plan.move) R.string.file_move_here else R.string.file_copy_here)) }
        },
        dismissButton = { TextButton(workflow::dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun fileFailure(message: Int, name: String): String =
    if (message == R.string.file_exists_error && name.isNotEmpty()) stringResource(R.string.file_exists_named, name)
    else stringResource(message)

@Composable
private fun FileChoiceDialog(
    title: Int,
    labels: List<Int>,
    selected: (Int) -> Unit,
    dismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column {
                labels.forEachIndexed { index, label ->
                    Text(
                        stringResource(label),
                        Modifier.fillMaxWidth()
                            .clickable { selected(index) }
                            .padding(vertical = 16.dp)
                            .testTag("file-collision:$index"),
                    )
                }
            }
        },
        confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
