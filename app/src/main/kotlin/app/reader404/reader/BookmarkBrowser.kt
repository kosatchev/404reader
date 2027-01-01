package app.reader404.reader

import app.reader404.library.LibraryBookmark
import app.reader404.library.LibraryDocument
import app.reader404.library.LibraryRepository
import app.reader404.library.ListScrollMemory
import app.reader404.library.TreeSource
import app.reader404.library.TreePlacement
import app.reader404.library.WindowedTree
import app.reader404.library.WindowedList
import app.reader404.library.WindowedSource
import app.reader404.library.WindowedState
import app.reader404.library.launchCleanup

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
    sealed interface TreeEntry {
        data class Document(val value: LibraryDocument) : TreeEntry
        data class Place(val value: LibraryBookmark) : TreeEntry
    }
    val treeScroll = ListScrollMemory(saved, "bookmark-tree")
    val tree = WindowedTree(scope) { Documents() }

    private inner class Documents : TreeSource<TreeEntry> {
        override fun key(row: TreeEntry) = (row as TreeEntry.Document).value.id
        override fun childrenType(row: TreeEntry) = row is TreeEntry.Document
        override suspend fun count(query: String) = library.count(false, query)
        override suspend fun window(query: String, start: Int, limit: Int) =
            library.window(false, query, start, limit).map { TreeEntry.Document(it) }
        override suspend fun placement(row: TreeEntry, query: String): TreePlacement? {
            val document = (row as TreeEntry.Document).value
            val before = library.bookmarkDocumentBefore(document.id, query) ?: return null
            val ref = document.snapshot.restore()
            return TreePlacement(before, app.reader404.storage.ListMatching.matches(query,
                ref.label(), ref.author, ref.name, ref.path, ref.uri), library.bookmarkDocumentBefore(document.id, "") ?: before)
        }
        override fun children(row: TreeEntry): TreeSource<TreeEntry> = Places((row as TreeEntry.Document).value.id)
    }
    private inner class Places(private val id: String) : TreeSource<TreeEntry> {
        override fun key(row: TreeEntry) = (row as TreeEntry.Place).value.id
        override fun childrenType(row: TreeEntry) = false
        override suspend fun count(query: String) = library.bookmarkCount(id, query)
        override suspend fun window(query: String, start: Int, limit: Int) =
            library.bookmarkWindow(id, query, start, limit).map { TreeEntry.Place(it) }
        override suspend fun placement(row: TreeEntry, query: String): TreePlacement? = null
        override fun children(row: TreeEntry): TreeSource<TreeEntry>? = null
    }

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
        val job = scope.launchCleanup { previous.awaitClosed() }
        retired.add(job)
        job.invokeOnCompletion { retired.remove(job) }
    }

    override fun close() {
        tree.close()
        groups.close()
        retirePlaces()
    }

    suspend fun awaitClosed() {
        tree.awaitClosed()
        groups.awaitClosed()
        ArrayList(retired).joinAll()
    }
}
