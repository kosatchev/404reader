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
    openWith: (DocumentSnapshot) -> Unit,
    tracked: () -> Set<String>,
) {
    val dialog by workflow.changes.collectAsStateWithLifecycle()
    val task by tasks.changes.collectAsStateWithLifecycle()
    when (val current = dialog) {
        is FileDialog.FolderMenu -> {
            val selected = current.sources.sumOf { it.progress.collectAsStateWithLifecycle().value.selected }
            FileMenuDialog(
                listOf(
                    FileMenuItem("create", R.string.file_create_folder),
                    FileMenuItem("all", R.string.file_select_all),
                    FileMenuItem("clear", R.string.file_selection_clear, selected > 0, selected),
                    FileMenuItem("copy", R.string.file_copy, selected > 0),
                    FileMenuItem("move", R.string.file_move, selected > 0),
                    FileMenuItem("rename", R.string.file_rename, selected == 1),
                ),
                { workflow.action(it, tracked()) },
                workflow::dismiss,
            )
        }
        is FileDialog.DocumentMenu ->
            FileMenuDialog(
                listOf(FileMenuItem("open", R.string.open_with)) +
                    if (current.document.restore().uri.startsWith("http")) emptyList() else listOf(
                        FileMenuItem("copy", R.string.file_copy),
                        FileMenuItem("move", R.string.file_move),
                        FileMenuItem("rename", R.string.file_rename),
                    ),
                { id ->
                    if (id == "open") {
                        workflow.dismiss()
                        openWith(current.document)
                    } else workflow.action(id, tracked())
                },
                workflow::dismiss,
            )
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
private fun FileMenuDialog(
    items: List<FileMenuItem>,
    action: (String) -> Unit,
    dismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.file_actions)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                items.forEach { item ->
                    TextButton(
                        { action(item.id) },
                        enabled = item.enabled,
                        modifier = Modifier.fillMaxWidth().testTag("file-action:${item.id}"),
                    ) {
                        if (item.id == "move") {
                            ReaderGlyph("move", modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            if (item.count == null) stringResource(item.label)
                            else stringResource(item.label, item.count)
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } },
    )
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
                Box(Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 360.dp)) {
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
