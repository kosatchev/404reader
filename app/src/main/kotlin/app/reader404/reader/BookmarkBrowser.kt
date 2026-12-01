package app.reader404.reader

import app.reader404.library.LibraryBookmark
import app.reader404.library.LibraryDocument
import app.reader404.library.LibraryRepository
import app.reader404.library.ListScrollMemory
import app.reader404.library.WindowedList
import app.reader404.library.WindowedSource
import app.reader404.library.WindowedState

import androidx.lifecycle.SavedStateHandle
import java.io.Closeable
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*

/** Bookmark folders and places own data only; compositions and click callbacks belong to the UI. */
internal class BookmarkBrowser(
    private val scope: CoroutineScope,
    private val library: LibraryRepository,
    private val saved: SavedStateHandle,
) : Closeable {
    val groups =
        WindowedList(
            scope,
            object : WindowedSource<LibraryDocument> {
                override suspend fun count(query: String) = library.count(false, query)

                override suspend fun window(query: String, start: Int, limit: Int) =
                    library.window(false, query, start, limit)
            },
        )
    val groupScroll = ListScrollMemory(saved, "bookmark-groups")
    private var activeId = ""
    private var activePlaces: WindowedList<LibraryBookmark>? = null
    private val retired = ConcurrentHashMap.newKeySet<Job>()
    var document: String
        get() = saved.get<String>("bookmark-folder").orEmpty()
        set(value) {
            if (value == document) return
            retirePlaces()
            saved["bookmark-folder"] = value
            saved["bookmark-title"] = ""
        }

    var title: String
        get() = saved.get<String>("bookmark-title").orEmpty()
        set(value) {
            saved["bookmark-title"] = value
        }

    fun places(): WindowedList<LibraryBookmark> {
        val id = document
        require(id.isNotEmpty())
        activePlaces
            ?.takeIf { activeId == id }
            ?.let {
                return it
            }
        retirePlaces()
        activeId = id
        return WindowedList(
                scope,
                object : WindowedSource<LibraryBookmark> {
                    override suspend fun count(query: String) = library.bookmarkCount(id, query)

                    override suspend fun window(query: String, start: Int, limit: Int) =
                        library.bookmarkWindow(id, query, start, limit)
                },
            )
            .also { activePlaces = it }
    }

    fun placeState(): WindowedState<LibraryBookmark> =
        activePlaces?.changes?.value ?: WindowedState()

    fun scroll(): ListScrollMemory {
        if (document.isEmpty()) return groupScroll
        val hash =
            MessageDigest.getInstance("SHA-256")
                .digest(document.toByteArray())
                .take(12)
                .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val prefix = "bookmark-places:$hash"
        val remembered = saved.get<ArrayList<String>>("bookmark-scroll-folders") ?: arrayListOf()
        remembered.remove(prefix)
        remembered.add(prefix)
        while (remembered.size > 24) {
            val oldest = remembered.removeAt(0)
            saved.remove<IntArray>("$oldest:all")
            saved.remove<IntArray>("$oldest:filter")
            saved.remove<String>("$oldest:query")
        }
        saved["bookmark-scroll-folders"] = remembered
        return ListScrollMemory(saved, prefix)
    }

    private fun retirePlaces() {
        val previous = activePlaces ?: return
        activePlaces = null
        activeId = ""
        previous.close()
        val job = scope.launch(NonCancellable) { previous.awaitClosed() }
        retired.add(job)
        job.invokeOnCompletion { retired.remove(job) }
    }

    override fun close() {
        groups.close()
        retirePlaces()
    }

    suspend fun awaitClosed() {
        groups.awaitClosed()
        ArrayList(retired).joinAll()
    }
}
