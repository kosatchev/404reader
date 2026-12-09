package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.library.LibraryBookmark
import app.reader404.library.TreeRow
import app.reader404.reader.BookmarkBrowser
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Documents expand in place; the library list keeps one bounded row window across the tree. */
internal class BookmarkLibrary(private val app: MainActivity) {
    private val browser get() = app.libraryState.bookmarkBrowser
    var document: String
        get() = browser.document
        set(value) { browser.document = value }
    val groupData get() = browser.groups.changes.value
    val placeData get() = browser.placeState()
    fun save() {}
    fun title() = app.s(R.string.bookmarks)
    fun up() { browser.tree.collapseLast() }
    fun show() {
        document = ""
        browser.tree.select(app.listFilter.needle())
        browser.tree.refresh()
        app.listFilter.bind(app.listFilter.key()) { browser.tree.select(it.orEmpty()) }
    }
    fun openPlace(mark: LibraryBookmark) {
        app.returnScreen = "bookmarks"
        app.bookmarks.open(mark.restore())
    }
    fun removePlace(mark: LibraryBookmark) {
        app.bookmarks.remove(mark.restore()) { browser.tree.refresh() }
    }
    @Composable fun Content() {
        val expanded by browser.tree.expanded.collectAsStateWithLifecycle()
        val coverMode = listCoverMode(app.prefs)
        val revision by app.libraryState.library.changes.collectAsStateWithLifecycle()
        WindowedLibraryList(browser.tree.rows, browser.treeScroll, "bookmark-books",
            R.string.empty_bookmarks, { it.key }, { _, _ -> }, {}) { node ->
            when (val entry = node.value) {
                is BookmarkBrowser.TreeEntry.Document -> DocumentListRow(
                    entry.value.snapshot, entry.value.name, "file", coverMode, app.libraryState.documentPreviews, revision,
                    "library-document:${entry.value.id}", compactHeight = 48.dp,
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.padding(start = (node.depth.coerceAtMost(4) * 12).dp),
                    onClick = {
                        if (browser.tree.source(node) != null && !browser.tree.toggle(node))
                            app.toast(R.string.tree_branch_limit)
                    },
                    prefix = { TreeExpansionGlyph(node.key in expanded) },
                    trailing = { Text(pluralStringResource(R.plurals.bookmark_count,
                        entry.value.bookmarks, entry.value.bookmarks), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant) },
                )
                is BookmarkBrowser.TreeEntry.Place -> {
                    val mark = entry.value
                    ListItem(
                        headlineContent = { Text(mark.title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(mark.detail, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        leadingContent = { ReaderGlyph("bookmark") },
                        trailingContent = {
                            ReaderTooltip(stringResource(R.string.remove_bookmark) + ": " + mark.title) {
                                IconButton({ if (browser.tree.source(node) != null) removePlace(mark) }, Modifier.testTag("remove-bookmark:${mark.id}")) {
                                    ReaderGlyph("close", stringResource(R.string.remove_bookmark) + ": " + mark.title)
                                }
                            }
                        },
                        modifier = Modifier.padding(start = (node.depth.coerceAtMost(4) * 12).dp)
                            .clickable { if (browser.tree.source(node) != null) openPlace(mark) }.testTag("bookmark-place:${mark.id}"),
                    )
                }
            }
        }
    }
}
