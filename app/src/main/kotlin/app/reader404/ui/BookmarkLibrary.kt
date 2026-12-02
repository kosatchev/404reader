package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.library.LibraryBookmark
import app.reader404.library.LibraryDocument
import app.reader404.library.ListPosition
import app.reader404.library.ListScrollMemory

import androidx.compose.foundation.lazy.LazyListState
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*

/** Book → places navigation uses bounded Compose lists and ViewModel scroll state. */
internal class BookmarkLibrary(private val app: MainActivity) {
    private val browser
        get() = app.libraryState.bookmarkBrowser

    var document: String
        get() = browser.document
        set(value) {
            browser.document = value
        }

    val groupData
        get() = browser.groups.changes.value

    val placeData
        get() = browser.placeState()

    private var list: LazyListState? = null
    private var memory: ListScrollMemory? = null
    private var displayedQuery = ""
    private var resolve: Job? = null

    fun save() {
        list?.let {
            memory?.save(
                displayedQuery,
                ListPosition(it.firstVisibleItemIndex, it.firstVisibleItemScrollOffset),
            )
        }
    }

    fun up() {
        save()
        document = ""
        app.showScreen("bookmarks")
    }

    fun title() =
        if (document.isEmpty()) app.s(R.string.bookmarks)
        else browser.title.ifEmpty { app.s(R.string.bookmarks) }

    fun openDocument(ref: LibraryDocument) {
        save()
        document = ref.id
        browser.title = ref.title
        app.showScreen("bookmarks")
    }

    fun openPlace(mark: LibraryBookmark) {
        app.returnScreen = "bookmarks"
        app.bookmarks.open(mark.restore())
    }

    fun removePlace(mark: LibraryBookmark) {
        app.bookmarks.remove(mark.restore()) {
            if (app.screen == "bookmarks") app.showScreen("bookmarks")
        }
    }

    fun show() {
        resolve?.cancel()
        val document = document
        val scroll = browser.scroll()
        memory = scroll
        val places = if (document.isEmpty()) null else browser.places()

        val query = app.listFilter.needle()
        if (places == null) browser.groups.select(query, refresh = true)
        else places.select(query, refresh = true)
        app.listFilter.bind(app.listFilter.key()) { value ->
            val text = value.orEmpty()
            val current =
                if (places == null) browser.groups.changes.value.query
                else places.changes.value.query
            if (current != text) {
                save()
                if (places == null) browser.groups.select(text) else places.select(text)
            }
        }
        if (document.isNotEmpty())
            resolve =
                app.lifecycleScope.launch {
                    val ref = app.libraryState.library.document(document)?.restore()
                    if (app.screen != "bookmarks" || this@BookmarkLibrary.document != document)
                        return@launch
                    if (ref == null) {
                        this@BookmarkLibrary.document = ""
                        app.showScreen("bookmarks")
                    } else {
                        browser.title = ref.label()
                        app.updateHeader()
                    }
                }
    }

    @androidx.compose.runtime.Composable
    fun Content() {
        val places = if (document.isEmpty()) null else browser.places()
        val scroll = browser.scroll()

        if (places == null)
            DocumentLibraryList(
                browser.groups,
                scroll,
                app.libraryState.covers,
                true,
                ::openDocument,
                null,
                { query, state ->
                    displayedQuery = query
                    list = state
                },
                {
                    if (memory === scroll) {
                        save()
                        list = null
                    }
                },
            )
        else
            BookmarkPlacesList(
                places,
                scroll,
                ::openPlace,
                ::removePlace,
                { query, state ->
                    displayedQuery = query
                    list = state
                },
                {
                    if (memory === scroll) {
                        save()
                        list = null
                    }
                },
            )
    }
}
