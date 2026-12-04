package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.library.LibraryBookmark
import app.reader404.reader.BookmarkBrowser

/** Java scenarios inspect the same flattened tree rendered by Compose. */
internal object LibraryTreeTestAccess {
    @JvmStatic fun bookmarks(app: MainActivity) = app.libraryState.bookmarkBrowser.tree.rows.changes.value
    @JvmStatic fun expandBook(app: MainActivity, index: Int) =
        app.libraryState.bookmarkBrowser.tree.toggle(requireNotNull(bookmarks(app).row(index)))
    @JvmStatic fun toggleBook(app: MainActivity, id: String): Boolean {
        val node = bookmarks(app).windows.values.flatten().first { node ->
            (node.value as? BookmarkBrowser.TreeEntry.Document)?.value?.id == id
        }
        return app.libraryState.bookmarkBrowser.tree.toggle(node)
    }
    @JvmStatic fun expandedBooks(app: MainActivity) = app.libraryState.bookmarkBrowser.tree.expanded.value
    @JvmStatic fun place(app: MainActivity, index: Int): LibraryBookmark =
        (requireNotNull(bookmarks(app).row(index)).value as BookmarkBrowser.TreeEntry.Place).value
    @JvmStatic fun folders(app: MainActivity) =
        app.folderLibrary.data
}
