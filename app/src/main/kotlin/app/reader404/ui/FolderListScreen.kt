package app.reader404.ui

import app.reader404.R
import app.reader404.media.VideoKinds
import app.reader404.storage.DirectoryStatus
import app.reader404.storage.FolderBrowser
import app.reader404.storage.FolderRow
import app.reader404.storage.FolderRowKind

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun FolderListScreen(
    page: FolderBrowser.Page,
    open: (FolderRow) -> Unit,
    hold: (FolderRow) -> Unit,
    remove: (FolderRow) -> Unit,
    add: () -> Unit,
    retry: () -> Unit,
    onListState: (String, LazyListState) -> Unit,
    onScreenDisposed: () -> Unit,
    showAdd: Boolean = true,
) {
    val breadcrumb by page.breadcrumb.collectAsStateWithLifecycle()
    val directory = page.directory
    val progress =
        if (directory == null) DirectoryStatus()
        else directory.progress.collectAsStateWithLifecycle().value
    val roots = page.location.tree.isEmpty()
    Column(Modifier.fillMaxSize()) {
        if (directory != null) {
            Text(
                breadcrumb,
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!progress.indexed && progress.scanned > 0)
                Text(
                    stringResource(R.string.files_scanned, progress.scanned),
                    Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            WindowedLibraryList(
                page.rows,
                page.scroll,
                "folder-items",
                if (roots) R.string.empty_folders else R.string.empty_directory,
                { it.id },
                onListState,
                onScreenDisposed,
                contentPadding = PaddingValues(bottom = if (roots && showAdd) 88.dp else 0.dp),
                onRetry = retry,
            ) { row ->
                val selected = row.entry?.selected == true
                ListItem(
                    headlineContent = {
                        Text(row.title, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    },
                    supportingContent =
                        if (row.detail.isEmpty()) null
                        else {
                            { Text(row.detail, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        },
                    leadingContent = {
                        if (row.kind == FolderRowKind.FILE && progress.selected > 0)
                            Checkbox(selected, { open(row) })
                        else
                            ReaderGlyph(
                                when (row.kind) {
                                    FolderRowKind.DEVICE -> "phone"
                                    FolderRowKind.FILE ->
                                        if (
                                            row.entry?.row?.let {
                                                VideoKinds.gallery(it.name, it.mime)
                                            } == true
                                        )
                                            "image"
                                        else "file"
                                    else -> "folder"
                                }
                            )
                    },
                    trailingContent =
                        if (roots && showAdd && row.kind == FolderRowKind.ROOT) {
                            {
                                ReaderTooltip(stringResource(R.string.delete_folder) + ": " + row.title) {
                                    IconButton(
                                        { remove(row) },
                                        Modifier.testTag("remove-folder:${row.id}"),
                                    ) {
                                        ReaderGlyph(
                                            "close",
                                            stringResource(R.string.delete_folder) + ": " + row.title,
                                        )
                                    }
                                }
                            }
                        } else null,
                    colors =
                        ListItemDefaults.colors(
                            containerColor =
                                if (selected) MaterialTheme.colorScheme.secondaryContainer
                                else MaterialTheme.colorScheme.surface
                        ),
                    modifier =
                        Modifier.combinedClickable(
                                onClick = { open(row) },
                                onLongClick = { hold(row) },
                            )
                            .testTag("folder-row:${row.id}"),
                )
            }
            if (roots && showAdd)
                ReaderTooltip(stringResource(R.string.add_folder),
                    Modifier.align(androidx.compose.ui.Alignment.BottomEnd).padding(20.dp)) {
                    FloatingActionButton(
                        add,
                        Modifier.testTag("add-folder"),
                    ) {
                        ReaderGlyph("plus", stringResource(R.string.add_folder))
                    }
                }
        }
    }
}
