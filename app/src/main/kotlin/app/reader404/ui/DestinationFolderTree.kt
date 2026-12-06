package app.reader404.ui

import app.reader404.R
import app.reader404.library.ListScrollMemory
import app.reader404.library.TreeRow
import app.reader404.library.WindowedTree
import app.reader404.storage.FolderBrowser
import app.reader404.storage.FolderLocation
import app.reader404.storage.FolderRow
import app.reader404.storage.FolderRowKind
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Selection does not navigate or collapse a branch; the existing bounded tree supplies its rows. */
@Composable
internal fun DestinationFolderTree(
    tree: WindowedTree<FolderRow>, memory: ListScrollMemory, selected: FolderLocation,
    choose: (TreeRow<FolderRow>) -> Unit, expand: (TreeRow<FolderRow>) -> Unit, retry: () -> Unit,
) {
    val expanded by tree.expanded.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().selectableGroup()) {
        WindowedLibraryList(tree.rows, memory, "file-destination-tree", R.string.empty_folders,
            { it.key }, { _, _ -> }, {}, onRetry = retry) { node ->
            val row = node.value
            val branch = (if (node.owner.isEmpty()) tree.source(node) else tree.childSource(node.owner))
                as? FolderBrowser.TreeBranch ?: return@WindowedLibraryList
            val owner = branch.page
            val location = when (row.kind) {
                FolderRowKind.ROOT -> FolderLocation(row.id)
                FolderRowKind.DIRECTORY -> FolderLocation(owner.location.tree,
                    if (owner.location.path.isEmpty()) row.title else owner.location.path + "/" + row.title)
                else -> null
            }
            val chosen = location != null && location == selected
            val open = node.key in expanded
            val collapsed = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 90f else -90f
            val rotation by animateFloatAsState(if (open) 0f else collapsed,
                MaterialTheme.motionScheme.defaultSpatialSpec(), label = "destination-expansion")
            Surface(color = if (chosen) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.small) {
                val click = if (location != null) Modifier.selectable(chosen, role = Role.RadioButton, onClick = { choose(node) })
                    else Modifier.clickable { expand(node) }
                Row(Modifier.fillMaxWidth().testTag("file-destination:${row.id}").then(click)
                    .padding(start = (node.depth.coerceAtMost(8) * 12).dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReaderTooltip(stringResource(if (open) R.string.collapse else R.string.expand)) {
                        IconButton({ expand(node) }, Modifier.size(40.dp).testTag("file-destination-expand:${row.id}")) {
                            Box(Modifier.size(20.dp).graphicsLayer { rotationZ = rotation }) {
                                ReaderGlyph("down", stringResource(if (open) R.string.collapse else R.string.expand))
                            }
                        }
                    }
                    ReaderGlyph(if (row.kind == FolderRowKind.DEVICE) "phone" else "folder", modifier = Modifier.size(20.dp))
                    Text(row.title, Modifier.weight(1f).padding(vertical = 12.dp),
                        style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
