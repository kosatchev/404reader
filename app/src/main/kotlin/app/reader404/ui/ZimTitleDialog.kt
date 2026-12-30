package app.reader404.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListDefaults
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.reader404.R
import app.reader404.formats.ZimDocument
import app.reader404.formats.zim.ZimSnippet

internal data class ZimTitleSearch(
    val query: String,
    val fullText: Boolean,
    val items: List<ZimDocument.Hit> = emptyList(),
    val message: Int? = R.string.wait,
    val language: String = "",
) {
    // At most one successful or unavailable preview per hit, for this query only.
    val snippets = mutableStateMapOf<String, ZimSnippet?>()
}

@Composable
internal fun ZimTitleDialog(
    state: ZimTitleSearch,
    change: (String, Boolean) -> Unit,
    select: (ZimDocument.Hit) -> Unit,
    visible: (ZimTitleSearch, List<ZimDocument.Hit>) -> Unit,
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
                ZimTitleResults(state, select, visible)
            }
            LaunchedEffect(focus) { focus.requestFocus() }
        },
        confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
internal fun ZimTitleResults(
    state: ZimTitleSearch,
    select: (ZimDocument.Hit) -> Unit,
    visible: (ZimTitleSearch, List<ZimDocument.Hit>) -> Unit,
) {
    key(state.query, state.fullText) {
        val list = rememberLazyListState()
        // Retain one viewport of layouts on either side. Only visible rows request I/O.
        val window = if (state.fullText) {
            remember { LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 1f) }
        } else LazyListDefaults.cacheWindow(list)
        if (state.fullText && state.items.isNotEmpty()) {
            LaunchedEffect(state, list) {
                try {
                    snapshotFlow {
                        if (list.isScrollInProgress) emptyList()
                        else list.layoutInfo.visibleItemsInfo.mapNotNull { state.items.getOrNull(it.index) }
                    }.collect { visible(state, it) }
                } finally {
                    visible(state, emptyList())
                }
            }
        }
        val colors = MaterialTheme.colorScheme
        val titleStyle = MaterialTheme.typography.bodyLarge.copy(color = LocalContentColor.current)
        val previewStyle = MaterialTheme.typography.bodySmall.copy(color = colors.onSurfaceVariant)
        val highlight = SpanStyle(color = colors.onPrimaryContainer, background = colors.primaryContainer,
            fontWeight = FontWeight.Bold)
        // Measure once per list. Line height in sp misses font padding and pixel rounding.
        val previewSpace = if (state.fullText && state.items.isNotEmpty()) {
            val measurer = rememberTextMeasurer(cacheSize = 1)
            val height = with(LocalDensity.current) {
                measurer.measure("M\nM", style = previewStyle).size.height.toDp()
            }
            Modifier.padding(top = 4.dp).heightIn(min = height)
        } else Modifier
        LazyColumn(
            modifier = Modifier.heightIn(max = 320.dp).testTag("zim-title-results"),
            state = list,
            cacheWindow = window,
        ) {
            items(state.items, key = { it.key }) { hit ->
                Column(
                    Modifier.fillMaxWidth().clickable { select(hit) }
                        .heightIn(min = 48.dp).padding(vertical = 12.dp),
                ) {
                    BasicText(hit.title, maxLines = 3, overflow = TextOverflow.Ellipsis, style = titleStyle)
                    if (state.fullText) {
                        PreviewText(state.snippets, hit.key, previewStyle, highlight, previewSpace)
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewText(
    snippets: Map<String, ZimSnippet?>, key: String, style: TextStyle, highlight: SpanStyle,
    modifier: Modifier,
) {
    // A cached miss collapses the slot. Changes to other keys must not recompose this row.
    val result by remember(snippets, key) {
        derivedStateOf(structuralEqualityPolicy()) { (key in snippets) to snippets[key] }
    }
    val (loaded, snippet) = result
    if (!loaded) {
        Spacer(modifier)
    } else if (snippet != null) {
        val text = remember(snippet, highlight) {
            buildAnnotatedString {
                append(snippet.text())
                for (range in snippet.highlights()) addStyle(highlight, range.start(), range.end())
            }
        }
        BasicText(text, modifier, maxLines = 2,
            overflow = TextOverflow.Ellipsis, style = style)
    }
}
