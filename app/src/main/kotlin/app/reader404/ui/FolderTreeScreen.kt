package app.reader404.ui

import app.reader404.R
import app.reader404.library.ListScrollMemory
import app.reader404.library.TreeRow
import app.reader404.library.WindowedTree
import app.reader404.media.VideoKinds
import app.reader404.storage.FolderBrowser
import app.reader404.storage.FolderRow
import app.reader404.storage.FolderRowKind
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun FolderTreeScreen(
    tree: WindowedTree<FolderRow>, scroll: ListScrollMemory,
    open: (TreeRow<FolderRow>) -> Unit, hold: (TreeRow<FolderRow>) -> Unit,
    remove: (FolderRow) -> Unit, add: () -> Unit, retry: () -> Unit,
) {
    val expanded by tree.expanded.collectAsStateWithLifecycle()
    val data by tree.rows.changes.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize()) {
        WindowedLibraryList(tree.rows, scroll, "folder-items", R.string.empty_folders,
            { it.key }, { _, _ -> }, {}, PaddingValues(bottom = 88.dp), retry) { node ->
            val row = node.value
            if (row.kind != FolderRowKind.FILE) {
                TreeBranchRow(row.title, node.depth,
                    if (row.kind == FolderRowKind.DEVICE) "phone" else "folder",
                    node.key in expanded, "folder-row:${row.id}", { open(node) }, trailing = {
                        if (node.depth == 0 && row.kind == FolderRowKind.ROOT)
                            ReaderTooltip(stringResource(R.string.delete_folder) + ": " + row.title) {
                                IconButton({ remove(row) }, Modifier.size(36.dp).testTag("remove-folder:${row.id}")) {
                                    ReaderGlyph("close", stringResource(R.string.delete_folder) + ": " + row.title)
                                }
                            }
                    })
            } else {
                val directory = (tree.source(node) as FolderBrowser.TreeBranch).page.directory
                val progress = directory?.progress?.collectAsStateWithLifecycle()?.value
                val selected = row.entry?.selected == true
                ListItem(
                    headlineContent = { Text(row.title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
                    leadingContent = {
                        if ((progress?.selected ?: 0) > 0) Checkbox(selected, { open(node) })
                        else ReaderGlyph(if (row.entry?.row?.let { VideoKinds.gallery(it.name, it.mime) } == true)
                            "image" else "file")
                    },
                    colors = ListItemDefaults.colors(containerColor = if (selected)
                        MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface),
                    modifier = Modifier.padding(start = (node.depth.coerceAtMost(4) * 12).dp)
                        .combinedClickable(onClick = { open(node) }, onLongClick = { hold(node) })
                        .testTag("folder-row:${row.id}"),
                )
            }
        }
        if (data.loading) LinearProgressIndicator(Modifier.align(Alignment.TopCenter).fillMaxWidth())
        ReaderTooltip(stringResource(R.string.add_folder), Modifier.align(Alignment.BottomEnd).padding(20.dp)) {
            FloatingActionButton(add, Modifier.testTag("add-folder")) {
                ReaderGlyph("plus", stringResource(R.string.add_folder))
            }
        }
    }
}
