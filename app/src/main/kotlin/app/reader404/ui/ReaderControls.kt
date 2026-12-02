package app.reader404.ui

import app.reader404.R

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal data class ReaderFooterState(
    val visible: Boolean = true,
    val title: String = "",
    val bookmarks: Boolean = false,
    val previous: Boolean = false,
    val next: Boolean = false,
    val previousLabel: Int = R.string.pdf_previous_page,
    val nextLabel: Int = R.string.pdf_next_page,
    val sourceLabel: Int? = null,
    val toolsLabel: Int = R.string.pdf_tools,
)

internal class ReaderFooterActions(
    val previous: () -> Unit,
    val next: () -> Unit,
    val position: () -> Unit,
    val source: () -> Unit,
    val tools: () -> Unit,
)

@Composable
internal fun ReaderFooter(
    state: ReaderFooterState,
    actions: ReaderFooterActions,
    menu: @Composable () -> Unit = {},
) {
    if (!state.visible) return
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                actions.previous,
                Modifier.size(48.dp).testTag("reader-previous"),
                enabled = state.previous,
            ) {
                ReaderGlyph("back", stringResource(state.previousLabel))
            }
            TextButton(
                actions.position,
                Modifier.weight(1f).heightIn(min = 48.dp).testTag("reader-position"),
            ) {
                ReaderGlyph(if (state.bookmarks) "bookmark" else "chapters")
                Text(
                    state.title,
                    Modifier.padding(start = 6.dp),
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
            }
            IconButton(
                actions.next,
                Modifier.size(48.dp).testTag("reader-next"),
                enabled = state.next,
            ) {
                ReaderGlyph("forward", stringResource(state.nextLabel))
            }
            state.sourceLabel?.let { label ->
                IconButton(actions.source, Modifier.size(48.dp).testTag("reader-source")) {
                    ReaderGlyph("code", stringResource(label))
                }
            }
            Box {
                IconButton(actions.tools, Modifier.size(48.dp).testTag("reader-tools")) {
                    ReaderGlyph("more", stringResource(state.toolsLabel))
                }
                menu()
            }
        }
    }
}

/** UI-only commands: no Android menu or View enters a state holder or worker. */
internal data class ReaderToolEntry(
    val id: Int,
    val title: String,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val children: List<ReaderToolEntry> = emptyList(),
    val action: (() -> Unit)? = null,
) {
    fun activate(): Boolean {
        if (!enabled) return false
        val action = action ?: return false
        action()
        return true
    }

    fun find(id: Int): ReaderToolEntry? =
        if (this.id == id) this else children.firstNotNullOfOrNull { it.find(id) }

    companion object {
        @JvmStatic
        fun find(entries: List<ReaderToolEntry>, id: Int): ReaderToolEntry? =
            entries.firstNotNullOfOrNull {
                it.find(id)
            }
    }
}

@Composable
internal fun ReaderToolsMenu(
    entries: List<ReaderToolEntry>,
    expanded: Boolean,
    dismiss: () -> Unit,
) {
    var route by remember { mutableStateOf(emptyList<Int>()) }
    LaunchedEffect(expanded) { if (!expanded) route = emptyList() }
    var current = entries
    for (id in route) current = current.firstOrNull { it.id == id }?.children.orEmpty()
    DropdownMenu(expanded, dismiss) {
        if (route.isNotEmpty())
            DropdownMenuItem(
                text = { Text(stringResource(R.string.back)) },
                leadingIcon = { ReaderGlyph("back") },
                onClick = { route = route.dropLast(1) },
            )
        current.forEach { entry ->
            DropdownMenuItem(
                text = { Text(entry.title) },
                enabled = entry.enabled,
                modifier = Modifier.testTag("reader-tool:${entry.id}"),
                onClick = {
                    if (entry.children.isNotEmpty()) route = route + entry.id
                    else {
                        dismiss()
                        entry.activate()
                    }
                },
                trailingIcon = {
                    when {
                        entry.children.isNotEmpty() -> ReaderGlyph("forward")
                        entry.checked != null ->
                            Checkbox(entry.checked, null, enabled = entry.enabled)
                    }
                },
            )
        }
    }
}

internal data class OcrUiState(
    val visible: Boolean = false,
    val text: String = "",
    val progress: Int? = null,
    val cancellable: Boolean = false,
    val cancelling: Boolean = false,
)

@Composable
internal fun OcrProgressBar(state: OcrUiState, cancel: () -> Unit, dismiss: () -> Unit) {
    if (!state.visible) return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    state.text,
                    Modifier.weight(1f).testTag("ocr-status").semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                IconButton(
                    if (state.cancellable) cancel else dismiss,
                    enabled = !state.cancelling,
                    modifier = Modifier.testTag("ocr-cancel"),
                ) {
                    ReaderGlyph(
                        "close",
                        stringResource(
                            if (state.cancellable) R.string.ocr_cancel else R.string.close
                        ),
                    )
                }
            }
            state.progress?.let { progress ->
                LinearProgressIndicator(
                    { progress.coerceIn(0, 100) / 100f },
                    Modifier.fillMaxWidth().height(3.dp).testTag("ocr-progress"),
                )
            }
        }
    }
}
