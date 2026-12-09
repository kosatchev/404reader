package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.library.DocumentSnapshot
import app.reader404.reader.ReaderViewModel
import app.reader404.storage.DirectoryIndex
import app.reader404.storage.DocRef

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.io.Closeable
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf

/** UI bindings only. Commands, leases and progress belong to ReaderViewModel. */
internal class FileActions(private val app: MainActivity) : Closeable {
    private var observer: Job? = null
    private var sharing by mutableStateOf(false)
    val busy
        get() = app.libraryState.files.busy || sharing

    fun shareSelection() {
        if (busy) return
        if (app.libraryState.folders.selectedFolderCount.value > 0) { app.toast(R.string.folder_actions_files_only); return }
        sharing = true
        app.updateHeader()
        app.lifecycleScope.launch {
            try {
                val documents = app.libraryState.folders.shareSelection()
                if (documents.isNotEmpty()) DocumentTools.share(app, documents)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                app.toast(if (error.message == "share_selection_large") R.string.file_share_limit else R.string.open_error)
            } finally { sharing = false; app.updateHeader() }
        }
    }

    fun moveSelection() {
        if (busy) return
        if (app.libraryState.folders.selectedFolderCount.value > 0) { app.toast(R.string.folder_actions_files_only); return }
        app.libraryState.fileWorkflow.transferSelection(app.libraryState.folders.selectedDirectories(), true,
            app.navigation.entries.mapTo(HashSet()) { it.id() }.apply { app.current?.let { add(it.id()) } })
    }

    fun attach() {
        close()
        observer =
            app.lifecycleScope.launch {
                app.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    var task = 0L
                    var finished = 0L
                    val applied = HashSet<String>()
                    app.libraryState.files.changes.collect { state ->
                        if (task != state.id) {
                            task = state.id
                            applied.clear()
                        }
                        for ((old, next) in state.relocated) if (applied.add(old))
                            relocated(old, next.restore())
                        if (state.id != 0L && !state.running && finished != state.id) {
                            finished = state.id
                            refresh()
                        }
                    }
                }
            }
    }

    @androidx.compose.runtime.Composable
    fun Menu(anchor: String? = null, selectRow: (() -> Unit)? = null) {
        FileMenus(app.libraryState.fileWorkflow, anchor,
            { DocumentTools.openWith(app, it.restore()) }, { DocumentTools.share(app, it.restore()) }, selectRow) {
            app.navigation.entries.mapTo(HashSet()) { it.id() }.apply { app.current?.let { add(it.id()) } }
        }
    }

    @androidx.compose.runtime.Composable
    fun Content() {
        FileDialogs(app.libraryState.fileWorkflow, app.libraryState.files, app.storage)
    }

    fun folderMenu() {
        if (busy) {
            app.toast(R.string.file_busy)
            return
        }
        val page = app.libraryState.folders.current ?: return
        if (page.directory != null) app.libraryState.fileWorkflow.menu(page, app.libraryState.folders.selectedDirectories())
    }

    fun folderTools(): List<ReaderToolEntry> {
        val page = app.libraryState.folders.current ?: return emptyList()
        if (page.directory == null) return emptyList()
        val selected = app.libraryState.folders.selectedCount.value
        val filesOnly = app.libraryState.folders.selectedFolderCount.value == 0
        fun command(id: String, label: Int, enabled: Boolean = true, divider: Boolean = false) =
            ReaderToolEntry(label, app.s(label), enabled && !busy, dividerBefore = divider, action = {
                folderMenu()
                app.libraryState.fileWorkflow.action(id, app.navigation.entries.mapTo(HashSet()) { it.id() }
                    .apply { app.current?.let { add(it.id()) } })
            })
        return listOf(command("create", R.string.file_create_folder), command("all", R.string.file_select_all),
            command("clear", R.string.file_selection_cancel, selected > 0),
            command("copy", R.string.file_copy, selected > 0 && filesOnly, true),
            command("move", R.string.file_move, selected > 0 && filesOnly),
            command("rename", R.string.file_rename, selected == 1 && filesOnly))
    }

    fun documentMenu() {
        if (busy) {
            app.toast(R.string.file_busy)
            return
        }
        app.savePosition()
        app.current?.let { app.libraryState.fileWorkflow.menu(DocumentSnapshot.capture(it)) }
    }

    fun documentAction(id: String) {
        if (busy) {
            app.toast(R.string.file_busy)
            return
        }
        val document = app.current ?: return
        app.savePosition()
        app.libraryState.fileWorkflow.menu(DocumentSnapshot.capture(document))
        app.libraryState.fileWorkflow.action(id, app.navigation.entries
            .mapTo(HashSet()) { it.id() }.apply { add(document.id()) })
    }

    private fun relocated(old: String, next: DocRef) {
        val id = DocRef(old).id()
        for (entry in app.navigation.entries) if (entry.id() == id) {
            entry.uri = next.uri
            entry.tree = next.tree
            entry.path = next.path
            entry.name = next.name
        }
        if (app.prefs.getString("last", "") == id)
            app.prefs.edit().putString("last", next.id()).apply()
        if (app.current?.id() == id) {
            val images = app.readerSession as? ImageReaderSession
            if (images != null) images.fileRelocated(old, next)
            else
                app.current?.apply {
                    uri = next.uri
                    tree = next.tree
                    path = next.path
                    name = next.name
                    app.updateHeader()
                }
            if (images == null) app.current?.let { app.open(it.copy(), false, false, true) }
            app.current?.let { app.libraryState.remember(it) }
            app.prefs.edit().putString("last", next.id()).apply()
        }
    }

    private fun refresh() {
        app.storage.invalidate()
        DirectoryIndex.invalidate()
        app.invalidateFolders()
        if (!app.refreshChangedDocument()) (app.readerSession as? ImageReaderSession)?.refresh()
        if (app.screen == "folders") app.showScreen("folders")
    }

    override fun close() {
        observer?.cancel()
    }
}
