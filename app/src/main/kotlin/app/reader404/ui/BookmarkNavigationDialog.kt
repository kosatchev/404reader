package app.reader404.ui

import app.reader404.library.DocumentSnapshot
import app.reader404.library.ListScrollMemory
import app.reader404.library.WindowedList
import app.reader404.reader.BookmarkRows

import androidx.compose.runtime.*
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.lifecycleScope
import java.io.Closeable

/** Compose chapter outline and bounded current-document bookmarks share one navigation mode. */
internal class BookmarkNavigationDialog(
    private val controller: BookmarkController,
    val sections: List<BookmarkController.Section>,
    val sectionTitle: Int,
    private val initial: Boolean,
) {
    private val app = controller.app
    private val document = DocumentSnapshot.capture(requireNotNull(app.current))
    val title = document.restore().label()
    private var host: Closeable? = null
    var bookmarks by mutableStateOf(initial)
        private set

    var chapterQuery by mutableStateOf("")
        private set

    private var markQuery by mutableStateOf("")
    val query
        get() = if (bookmarks) markQuery else chapterQuery

    val marks =
        WindowedList(
            app.lifecycleScope,
            BookmarkRows(app.libraryState.library, document.restore().id()),
        )
    val scroll = ListScrollMemory(SavedStateHandle(), "reader-marks")
    val data
        get() = marks.changes.value

    fun show() {
        controller.dismissDialog()
        controller.dialog = this
        select(initial)
        host =
            ReaderDialogHost.show(app) { dismiss ->
                DisposableEffect(Unit) {
                    onDispose {
                        marks.close()
                        if (controller.dialog === this@BookmarkNavigationDialog)
                            controller.dialog = null
                    }
                }
                NavigationDialogContent(this, controller, { dismiss() })
            }
    }

    fun select(value: Boolean) {
        bookmarks = value
        controller.mode(value)
        if (value) refresh()
    }

    fun filter(value: String) {
        if (bookmarks) {
            markQuery = value
            marks.select(value)
        } else chapterQuery = value
    }

    fun refresh() = marks.select(markQuery, refresh = true)

    fun dismiss() {
        host?.close()
        host = null
        marks.close()
    }
}
