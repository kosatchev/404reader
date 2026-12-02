package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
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
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

internal class FolderLibrary(private val app: MainActivity) {
    private var page: FolderBrowser.Page? = null
    private var list: LazyListState? = null
    private var displayedQuery = ""
    val data
        get() = page?.rows?.changes?.value ?: WindowedState<FolderRow>()

    val directory
        get() = page?.directory

    fun save() {
        list?.let {
            page
                ?.scroll
                ?.save(
                    displayedQuery,
                    ListPosition(it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset),
                )
        }
    }

    fun show() {
        val location = FolderLocation(app.folderTree, app.folderPath)
        val current =
            app.libraryState.folders.present(location, app.storage, app.listFilter.needle())
        page = current

        app.listFilter.bind(app.listFilter.key()) { value ->
            val query = value.orEmpty()
            if (query != current.rows.changes.value.query) {
                save()
                current.rows.select(query)
            }
        }
    }

    fun open(row: FolderRow) {
        when (row.kind) {
            FolderRowKind.DEVICE -> {
                app.folderTree = DeviceStorage.ROOT
                app.folderPath = ""
                app.showScreen("folders")
            }
            FolderRowKind.ROOT -> {
                app.folderTree = row.id
                app.folderPath = ""
                app.showScreen("folders")
            }
            FolderRowKind.DIRECTORY -> app.openEntry(requireNotNull(row.entry).row.entry())
            FolderRowKind.FILE -> {
                val source = directory ?: return
                if (source.progress.value.selected > 0) toggle(row, false)
                else app.openEntry(requireNotNull(row.entry).row.entry())
            }
        }
    }

    fun hold(row: FolderRow) {
        if (row.kind == FolderRowKind.FILE) toggle(row, true)
    }

    private fun toggle(row: FolderRow, menu: Boolean) {
        if (app.fileActions.busy) return
        val current = page ?: return
        val source = current.directory ?: return
        app.lifecycleScope.launch {
            source.toggle(requireNotNull(row.entry).row)
            if (app.screen != "folders" || app.libraryState.folders.current !== current)
                return@launch
            current.rows.select(app.listFilter.needle(), refresh = true)
            if (menu) app.fileActions.folderMenu()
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
        val current = page ?: return

        FolderListScreen(
            current,
            ::open,
            ::hold,
            ::remove,
            add = { app.pickTree(false) },
            retry = {
                app.invalidateFolders()
                app.showScreen("folders")
            },
            onListState = { query, state ->
                displayedQuery = query
                list = state
            },
            onScreenDisposed = {
                if (page === current) {
                    save()
                    list = null
                }
            },
        )
    }
}
