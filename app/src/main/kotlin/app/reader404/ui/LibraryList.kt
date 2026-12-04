package app.reader404.ui

import app.reader404.R
import app.reader404.library.CoverRepository
import app.reader404.library.LibraryBookmark
import app.reader404.library.LibraryDocument
import app.reader404.library.ListPosition
import app.reader404.library.ListScrollMemory
import app.reader404.library.WindowedList

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Composable
internal fun DocumentLibraryList(
    model: WindowedList<LibraryDocument>,
    memory: ListScrollMemory,
    covers: CoverRepository,
    grouped: Boolean,
    onOpen: (LibraryDocument) -> Unit,
    onRemove: ((LibraryDocument) -> Unit)?,
    onListState: (String, LazyListState) -> Unit,
    onScreenDisposed: () -> Unit,
) {
    WindowedLibraryList(
        model,
        memory,
        if (grouped) "bookmark-books" else "history-items",
        if (grouped) R.string.empty_bookmarks else R.string.empty_history,
        { it.id },
        onListState,
        onScreenDisposed,
    ) { document ->
        LibraryDocumentRow(
            document,
            grouped,
            covers,
            { onOpen(document) },
            onRemove?.let { { it(document) } },
        )
    }
}

@Composable
internal fun BookmarkPlacesList(
    model: WindowedList<LibraryBookmark>,
    memory: ListScrollMemory,
    open: (LibraryBookmark) -> Unit,
    remove: (LibraryBookmark) -> Unit,
    onListState: (String, LazyListState) -> Unit,
    onScreenDisposed: () -> Unit,
) {
    WindowedLibraryList(
        model,
        memory,
        "bookmark-places",
        R.string.empty_bookmarks,
        { it.id },
        onListState,
        onScreenDisposed,
    ) { mark ->
        ListItem(
            headlineContent = { Text(mark.title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Text(mark.detail, maxLines = 2, overflow = TextOverflow.Ellipsis)
            },
            leadingContent = { ReaderGlyph("bookmark") },
            trailingContent = {
                ReaderTooltip(stringResource(R.string.remove_bookmark) + ": " + mark.title) {
                    IconButton({ remove(mark) }, Modifier.testTag("remove-bookmark:${mark.id}")) {
                        ReaderGlyph(
                            "close",
                            stringResource(R.string.remove_bookmark) + ": " + mark.title,
                        )
                    }
                }
            },
            modifier = Modifier.clickable { open(mark) }.testTag("bookmark-place:${mark.id}"),
        )
    }
}

@Composable
internal fun <T> WindowedLibraryList(
    model: WindowedList<T>,
    memory: ListScrollMemory,
    tag: String,
    emptyMessage: Int,
    rowKey: (T) -> String,
    onListState: (String, LazyListState) -> Unit,
    onScreenDisposed: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onRetry: (() -> Unit)? = null,
    content: @Composable (T) -> Unit,
) {
    val data by model.changes.collectAsStateWithLifecycle()
    val initial = remember { memory.position(data.query) }
    val list = rememberLazyListState(initial.index, initial.offset)
    LaunchedEffect(data.query) {
        val query = data.query
        model.changes.first { it.query == query && (!it.loading || it.count > 0) }
        val position = memory.position(query)
        list.scrollToItem(position.index, position.offset)
        onListState(query, list)
        snapshotFlow { ListPosition(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset) }
            .distinctUntilChanged()
            .collect { memory.save(query, it) }
    }
    DisposableEffect(list) { onDispose { onScreenDisposed() } }
    LaunchedEffect(model, list) {
        snapshotFlow {
            val visible = list.layoutInfo.visibleItemsInfo
            (visible.firstOrNull()?.index ?: 0) to (visible.lastOrNull()?.index ?: 0)
        }
            .distinctUntilChanged()
            .collect { (first, last) -> model.viewport(first, last) }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize().testTag(tag),
            contentPadding = contentPadding,
        ) {
            items(
                data.count,
                key = { data.row(it)?.let(rowKey) ?: "loading:${data.generation}:$it" },
            ) { index ->
                val document = data.row(index)
                if (document == null) Box(Modifier.fillMaxWidth().height(80.dp))
                else Box(if (data.query.isEmpty()) Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null) else Modifier) {
                    content(document)
                }
            }
        }
        if (data.failure != null)
            Surface(Modifier.align(Alignment.BottomCenter).padding(16.dp), tonalElevation = 4.dp) {
                Column(Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.list_error))
                    TextButton({ onRetry?.invoke() ?: model.select(data.query, refresh = true) }) {
                        Text(stringResource(R.string.retry))
                    }
                }
            }
        if (data.count == 0 && data.failure == null) {
            if (data.loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
            else
                Text(
                    stringResource(
                        if (data.query.isNotEmpty()) R.string.no_list_results else emptyMessage
                    ),
                    Modifier.align(Alignment.TopStart).padding(24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
    }
}

@Composable
private fun LibraryDocumentRow(
    document: LibraryDocument,
    grouped: Boolean,
    covers: CoverRepository,
    open: () -> Unit,
    remove: (() -> Unit)?,
) {
    val cover by
        produceState<Bitmap?>(null, document.cover, grouped) {
            value = if (grouped) null else covers.load(document.cover)
        }
    ListItem(
        headlineContent = { Text(document.title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(
                if (grouped)
                    pluralStringResource(
                        R.plurals.bookmark_count,
                        document.bookmarks,
                        document.bookmarks,
                    )
                else document.author.ifEmpty { Uri.decode(document.location) },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingContent = {
            val bitmap = cover
            if (bitmap == null) ReaderGlyph(if (grouped) "folder" else "history")
            else
                Image(
                    bitmap.asImageBitmap(),
                    null,
                    Modifier.size(48.dp, 64.dp),
                    contentScale = ContentScale.Fit,
                )
        },
        trailingContent = {
            if (remove != null)
                ReaderTooltip(stringResource(R.string.delete_history) + ": " + document.title) {
                    IconButton(remove, Modifier.testTag("remove-history:${document.id}")) {
                        ReaderGlyph(
                            "close",
                            stringResource(R.string.delete_history) + ": " + document.title,
                        )
                    }
                }
        },
        modifier = Modifier.clickable(onClick = open).testTag("library-document:${document.id}"),
    )
}
