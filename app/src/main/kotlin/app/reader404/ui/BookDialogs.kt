package app.reader404.ui

import app.reader404.R
import app.reader404.formats.BookContent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal sealed interface BookDialog {
    data class Choices(
        val title: String,
        val labels: List<String>,
        val selected: Int?,
        val select: (Int) -> Unit,
    ) : BookDialog

    data class Topics(val title: String, val topics: List<BookContent.Topic>) : BookDialog

    data class Text(val title: String, val text: String) : BookDialog

    data object Search : BookDialog
}

@Composable
internal fun BookDialogs(reader: BookReaderSession) {
    val search by reader.searchModel.changes.collectAsState()
    val state = if (search.visible && !search.inline) BookDialog.Search else reader.dialog
    val height = (LocalConfiguration.current.screenHeightDp * .6f).dp
    when (state) {
        is BookDialog.Choices ->
            AlertDialog(
                onDismissRequest = reader::dismissDialog,
                title = { Text(state.title) },
                text = {
                    LazyColumn(Modifier.heightIn(max = height).testTag("book-options")) {
                        items(state.labels.size) { index ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("book-option:$index")
                                    .then(
                                        if (state.selected == null)
                                            Modifier.clickable { reader.selectOption(index) }
                                        else
                                            Modifier.selectable(
                                                index == state.selected,
                                                role = Role.RadioButton,
                                            ) {
                                                reader.selectOption(index)
                                            }
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (state.selected != null)
                                    RadioButton(index == state.selected, null)
                                Text(
                                    state.labels[index],
                                    Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(reader::dismissDialog) { Text(stringResource(R.string.close)) }
                },
            )
        is BookDialog.Topics -> {
            var query by remember(state) { mutableStateOf("") }
            val positions by
                produceState<List<Int>?>(null, state, query) {
                    value =
                        if (query.isEmpty()) null
                        else
                            withContext(Dispatchers.Default) {
                                val folded = query.lowercase(Locale.ROOT)
                                buildList {
                                    for (i in state.topics.indices) {
                                        if (i % 256 == 0) currentCoroutineContext().ensureActive()
                                        if (
                                            state.topics[i]
                                                .title
                                                .lowercase(Locale.ROOT)
                                                .contains(folded)
                                        )
                                            add(i)
                                    }
                                }
                            }
                }
            AlertDialog(
                onDismissRequest = reader::dismissDialog,
                title = { Text(state.title) },
                text = {
                    Column(Modifier.heightIn(max = height)) {
                        OutlinedTextField(
                            query,
                            { query = it },
                            singleLine = true,
                            label = { Text(stringResource(R.string.chm_filter)) },
                            modifier = Modifier.fillMaxWidth().testTag("book-topic-filter"),
                        )
                        LazyColumn(Modifier.weight(1f, fill = false).testTag("book-topics")) {
                            items(
                                positions?.size ?: state.topics.size,
                                key = { positions?.get(it) ?: it },
                            ) { row ->
                                val index = positions?.get(row) ?: row
                                val topic = state.topics[index]
                                TextButton(
                                    {
                                        reader.dismissDialog()
                                        topic.target?.let { reader.open(it, "") }
                                    },
                                    enabled = topic.target != null,
                                    modifier =
                                        Modifier.fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("book-topic:$index"),
                                ) {
                                    Text(
                                        topic.title,
                                        Modifier.fillMaxWidth()
                                            .padding(start = (topic.depth.coerceIn(0, 16) * 12).dp),
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(reader::dismissDialog) { Text(stringResource(R.string.close)) }
                },
            )
        }
        is BookDialog.Text -> {
            val content =
                remember(state) {
                    ReaderModal.Text(state.title, state.text) {
                        try {
                            val clipboard =
                                reader.app.getSystemService(
                                    android.content.Context.CLIPBOARD_SERVICE
                                ) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(
                                android.content.ClipData.newPlainText(state.title, state.text)
                            )
                            reader.app.toast(R.string.copied)
                        } catch (_: RuntimeException) {
                            reader.app.toast(R.string.copy_failed)
                        }
                    }
                }
            ReaderModalContent(content, reader::dismissDialog)
        }
        BookDialog.Search ->
            AlertDialog(
                onDismissRequest = reader::dismissDialog,
                title = { Text(stringResource(R.string.chm_search_book)) },
                text = {
                    Column(Modifier.heightIn(max = height)) {
                        OutlinedTextField(
                            search.query,
                            reader::searchQuery,
                            singleLine = true,
                            label = { Text(stringResource(R.string.chm_search_book)) },
                            modifier = Modifier.fillMaxWidth().testTag("book-search-query"),
                        )
                        Text(
                            reader.searchStatus(search),
                            Modifier.padding(vertical = 8.dp)
                                .testTag("book-search-status")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (search.indexing)
                            LinearProgressIndicator(
                                {
                                    search.index.indexed.toFloat() /
                                        search.index.total.coerceAtLeast(1)
                                },
                                Modifier.fillMaxWidth().testTag("book-search-progress"),
                            )
                        LazyColumn(
                            Modifier.weight(1f, fill = false).testTag("book-search-results")
                        ) {
                            items(search.results, key = { it.path }) { result ->
                                Column(
                                    Modifier.fillMaxWidth()
                                        .clickable { reader.openSearchResult(result) }
                                        .padding(vertical = 10.dp)
                                        .testTag("book-search-result:${result.path}")
                                ) {
                                    Text(result.title, style = MaterialTheme.typography.titleSmall)
                                    Text(result.snippet, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Row {
                        TextButton(
                            reader::stopIndex,
                            enabled = search.indexing,
                            modifier = Modifier.testTag("book-search-stop"),
                        ) {
                            Text(stringResource(R.string.chm_stop_index))
                        }
                        TextButton(reader::rebuildIndex, Modifier.testTag("book-search-rebuild")) {
                            Text(stringResource(R.string.chm_rebuild_index))
                        }
                    }
                },
                dismissButton = {
                    TextButton(reader::dismissDialog) { Text(stringResource(R.string.close)) }
                },
            )
        null -> Unit
    }
}
