package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.storage.DocRef
import app.reader404.library.DocumentSnapshot
import app.reader404.library.ListPosition
import app.reader404.library.WindowedState
import app.reader404.reader.OpeningState
import app.reader404.storage.DeviceStorage
import app.reader404.storage.FolderBrowser
import app.reader404.storage.FolderLocation
import app.reader404.storage.FolderRow
import app.reader404.storage.FolderRowKind

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.lazy.LazyListState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

internal class FolderLibrary(private val app: MainActivity) {
    private var page: FolderBrowser.Page? = null
    private var tree: app.reader404.library.WindowedTree<FolderRow>? = null
    val data get() = tree?.rows?.changes?.value ?: WindowedState<app.reader404.library.TreeRow<FolderRow>>()
    val directory get() = page?.directory
    val selectedCount get() = app.libraryState.folders.selectedCount.value
    fun clearSelection() { app.libraryState.folders.clearSelection() }
    fun save() {}

    fun show() {
        val browser = app.libraryState.folders
        tree = browser.tree(app.storage, app.listFilter.needle())
        val active = tree!!.sources().map { (it as FolderBrowser.TreeBranch).page }
            .firstOrNull { it.location == FolderLocation(app.folderTree, app.folderPath) }
            ?: (tree!!.sources().first() as FolderBrowser.TreeBranch).page
        focus(active)
        app.listFilter.bind(app.listFilter.key()) { tree?.select(it.orEmpty()) }
    }

    private fun focus(next: FolderBrowser.Page) {
        page = next
        app.libraryState.folders.focusTree(next)
        app.folderTree = next.location.tree
        app.folderPath = next.location.path
    }

    private fun owner(node: app.reader404.library.TreeRow<FolderRow>) =
        (tree?.source(node) as? FolderBrowser.TreeBranch)?.page

    fun open(node: app.reader404.library.TreeRow<FolderRow>) {
        val model = tree ?: return
        val owner = owner(node) ?: return
        val row = node.value
        if (selectedCount > 0 && row.entry != null) { focus(owner); toggle(node); return }
        if (row.kind != FolderRowKind.FILE) {
            val expanded = node.key in model.expanded.value
            if (!model.toggle(node)) { app.toast(R.string.tree_branch_limit); return }
            focus(if (expanded) owner else (model.childSource(node.key) as FolderBrowser.TreeBranch).page)
            app.updateHeader()
        } else {
            focus(owner)
            if (selectedCount > 0) toggle(node)
            else app.openEntry(requireNotNull(row.entry).row.entry())
        }
    }

    fun hold(node: app.reader404.library.TreeRow<FolderRow>) {
        val owner = owner(node) ?: return
        if (node.value.entry != null) { focus(owner); toggle(node) }
    }

    private fun menu(node: app.reader404.library.TreeRow<FolderRow>) {
        if (app.fileActions.busy) return
        val owner = owner(node) ?: return
        val row = node.value.entry?.row ?: return
        focus(owner)
        val ref = DocRef(row.uri).apply {
            name = row.name; mime = row.mime; tree = owner.location.tree
            path = if (owner.location.path.isEmpty()) name else owner.location.path + "/" + name
        }
        app.libraryState.fileWorkflow.menu(DocumentSnapshot.capture(ref), node.key)
    }

    private fun toggle(node: app.reader404.library.TreeRow<FolderRow>) {
        if (app.fileActions.busy) return
        val current = owner(node) ?: return
        val source = current.directory ?: return
        app.lifecycleScope.launch {
            source.toggle(requireNotNull(node.value.entry).row)
            if (app.screen != "folders" || app.libraryState.folders.current !== current) return@launch
            app.updateHeader()
        }
    }

    fun remove(row: FolderRow) {
        app.confirm(
            app.s(R.string.delete_folder),
            app.getString(R.string.folder_question, row.title),
            R.string.delete,
        ) {
            app.lifecycleScope.launch {
                val unused = app.libraryState.library.forgetFolder(row.id)
                val pending =
                    when (val state = app.libraryState.opening.changes.value) {
                        is OpeningState.Loading -> state.request.document.restore().tree
                        is OpeningState.Available -> state.request.document.restore().tree
                        else -> ""
                    }
                if (unused && app.current?.tree != row.id && pending != row.id) {
                    val permission =
                        app.contentResolver.persistedUriPermissions.firstOrNull {
                            it.uri.toString() == row.id
                        }
                    if (permission != null) {
                        val flags =
                            (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION
                            else 0) or
                                (if (permission.isWritePermission)
                                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                else 0)
                        try {
                            app.contentResolver.releasePersistableUriPermission(
                                Uri.parse(row.id),
                                flags,
                            )
                        } catch (_: SecurityException) {}
                    }
                }
                app.storage.invalidate()
                app.invalidateFolders()
                if (app.screen == "folders") app.showScreen("folders")
            }
        }
    }

    @androidx.compose.runtime.Composable
    fun Content() {
        val model = tree ?: return
        val selected = app.libraryState.folders.selectedCount.collectAsStateWithLifecycle()
        val selectedFolders = app.libraryState.folders.selectedFolderCount.collectAsStateWithLifecycle()
        val revision = app.libraryState.library.changes.collectAsStateWithLifecycle()
        val mode = listCoverMode(app.prefs)
        androidx.compose.runtime.LaunchedEffect(selected.value, selectedFolders.value) { app.updateHeader() }
        FolderTreeScreen(model, app.libraryState.folders.treeScroll, ::open, ::hold, ::remove,
            { app.pickTree(false) }, { app.invalidateFolders(); show() }, selected.value > 0,
            mode, app.libraryState.documentPreviews, revision.value) { node ->
            androidx.compose.foundation.layout.Box {
                RowFileMenuButton(node.value.title) { menu(node) }
                app.fileActions.Menu(node.key) { hold(node) }
            }
        }
    }
}
