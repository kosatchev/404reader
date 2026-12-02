package app.reader404.ui

import app.reader404.R
import app.reader404.library.ReadingBookmark
import app.reader404.reader.ReadingDocument
import app.reader404.reader.SourceLoading
import app.reader404.reader.TextSearch
import app.reader404.storage.DocRef

/** UI actor; ReadingDocument owns engines and SourceLoading owns source inspection. */
internal interface ReaderSession : AutoCloseable {
    @androidx.compose.runtime.Composable fun Content() {}

    fun savePosition(ref: DocRef)

    fun sections(): List<BookmarkController.Section> = emptyList()

    fun sectionTitle(): Int = R.string.chm_chapters

    fun bookmarksChanged() {}

    fun openBookmark(mark: ReadingBookmark): Boolean = false

    fun find(result: TextSearch.Result): TextSearch

    fun fullscreen(on: Boolean) {}

    fun positionLabel(): String = ""

    fun dismissTransientUI(): Boolean = false

    fun sourceAvailable(): Boolean = true

    fun canNavigate(direction: Int): Boolean = false

    fun navigate(direction: Int) {}

    val released: kotlinx.coroutines.Deferred<Unit>
        get() = kotlinx.coroutines.CompletableDeferred(Unit)

    override fun close()
}
