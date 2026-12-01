package app.reader404.reader

import app.reader404.library.BookmarkOrder
import app.reader404.library.LibraryBookmark
import app.reader404.library.LibraryRepository
import app.reader404.library.ReadingBookmark
import app.reader404.library.WindowedSource

import java.io.Closeable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class BookmarkNavigationState(
    val document: String = "",
    val previous: LibraryBookmark? = null,
    val next: LibraryBookmark? = null,
    val current: LibraryBookmark? = null,
    val rank: Int = 0,
    val total: Int = 0,
    val version: Int = 0,
)

/** Debounced position queries do not read or sort the entire bookmark collection on scroll. */
internal class BookmarkNavigation(
    private val scope: CoroutineScope,
    private val library: LibraryRepository,
) : Closeable {
    private val state = MutableStateFlow(BookmarkNavigationState())
    val changes = state.asStateFlow()
    private var job: Job? = null
    private var requested = ""
    private var published = ""
    private var epoch = 0

    private fun key(position: ReadingBookmark, revision: Long): String =
        position.ref.id() +
            ":" +
            position.kind +
            ":" +
            revision +
            ":" +
            android.util.Base64.encodeToString(
                BookmarkOrder.key(position),
                android.util.Base64.NO_WRAP,
            )

    fun observe(position: ReadingBookmark, revision: Long) {
        val key = key(position, revision)
        if (key == requested) return
        requested = key
        val token = ++epoch
        job?.cancel()
        val snapshot = LibraryBookmark.capture(position)
        job = scope.launch {
            delay(80)
            val next = library.bookmarkNavigation(snapshot)
            ensureActive()
            if (token == epoch) {
                published = key
                state.value = next.copy(version = token)
            }
        }
    }

    fun current(): BookmarkNavigationState? = if (published == requested) state.value else null

    suspend fun awaitClosed() {
        job?.join()
    }

    override fun close() {
        ++epoch
        job?.cancel()
    }
}

internal class BookmarkRows(private val library: LibraryRepository, private val id: String) :
    WindowedSource<LibraryBookmark> {
    override suspend fun count(query: String) = library.bookmarkCount(id, query)

    override suspend fun window(query: String, start: Int, limit: Int) =
        library.bookmarkWindow(id, query, start, limit)
}
