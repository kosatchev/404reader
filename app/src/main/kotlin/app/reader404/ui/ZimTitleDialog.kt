package app.reader404.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.reader404.R
import app.reader404.formats.ZimDocument

internal data class ZimTitleSearch(
    val query: String,
    val fullText: Boolean,
    val items: List<ZimDocument.Hit> = emptyList(),
    val message: Int? = R.string.wait,
)

@Composable
internal fun ZimTitleDialog(
    state: ZimTitleSearch,
    change: (String, Boolean) -> Unit,
    select: (ZimDocument.Hit) -> Unit,
    dismiss: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.zim_find_title)) },
        text = {
            Column {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !state.fullText, onClick = { change(state.query, false) },
                        label = { Text(stringResource(R.string.zim_by_title)) },
                    )
                    FilterChip(
                        selected = state.fullText, onClick = { change(state.query, true) },
                        label = { Text(stringResource(R.string.zim_by_text)) },
                        modifier = Modifier.testTag("zim-by-text"),
                    )
                }
                OutlinedTextField(
                    state.query, { change(it, state.fullText) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("zim-title-query"),
                    label = { Text(stringResource(if (state.fullText) R.string.zim_text_hint else R.string.zim_title_hint)) },
                )
                state.message?.let {
                    Text(stringResource(it), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                }
                key(state.query, state.fullText) {
                    LazyColumn(Modifier.heightIn(max = 320.dp).testTag("zim-title-results")) {
                        items(state.items, key = { it.key }) { hit ->
                            Text(
                                hit.title,
                                Modifier.fillMaxWidth().clickable { select(hit) }
                                    .heightIn(min = 48.dp).padding(vertical = 12.dp),
                                maxLines = 3, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
            }
            LaunchedEffect(focus) { focus.requestFocus() }
        },
        confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.close)) } },
    )
}
