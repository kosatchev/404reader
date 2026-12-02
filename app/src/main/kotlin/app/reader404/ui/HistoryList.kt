package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.library.LibraryDocument
import app.reader404.library.ListPosition
import app.reader404.library.WindowedState

import androidx.compose.foundation.lazy.LazyListState
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * The Activity owns the composition; the ViewModel owns data windows and saved scroll positions.
 */
internal class HistoryList(private val app: MainActivity) {
    private var listState: LazyListState? = null
    private var displayedQuery = ""
    val data: WindowedState<LibraryDocument>
        get() = app.libraryState.historyDocuments.changes.value

    fun save() {
        listState?.let {
            app.libraryState.historyScroll.save(
                displayedQuery,
                ListPosition(it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset),
            )
        }
    }

    fun show() {
        val model = app.libraryState.historyDocuments

        model.select(app.listFilter.needle(), refresh = true)
        app.listFilter.bind(app.listFilter.key()) { value ->
            val query = value.orEmpty()
            if (query != model.changes.value.query) filter(query)
        }
    }

    fun filter(query: String) {
        save()
        app.libraryState.historyDocuments.select(query)
    }

    fun open(document: LibraryDocument) {
        app.returnScreen = "history"
        app.open(document.snapshot.restore(), true, true, false)
    }

    fun remove(document: LibraryDocument) {
        app.confirm(
            app.s(R.string.delete_history),
            app.getString(R.string.item_question, document.title),
            R.string.delete,
        ) {
            app.lifecycleScope.launch {
                app.libraryState.library.removeHistory(document.id)
                app.libraryState.historyDocuments.select(
                    app.listFilter.needle("history"),
                    refresh = true,
                )
            }
        }
    }

    @androidx.compose.runtime.Composable
    fun Content() {
        val model = app.libraryState.historyDocuments

        DocumentLibraryList(
            model,
            app.libraryState.historyScroll,
            app.libraryState.covers,
            grouped = false,
            onOpen = ::open,
            onRemove = ::remove,
            onListState = { query, state ->
                displayedQuery = query
                listState = state
            },
            onScreenDisposed = {
                save()
                listState = null
            },
        )
    }
}
