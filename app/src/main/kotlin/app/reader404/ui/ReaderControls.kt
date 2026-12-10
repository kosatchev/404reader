package app.reader404.ui

import app.reader404.R
import app.reader404.reader.DocumentButtons

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
    val sourceSelected: Boolean = false,
    val sourceIcon: String = "code",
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
    compactPosition: Boolean = false,
    sourceControls: @Composable () -> Unit = {},
    sourceSearch: (@Composable RowScope.() -> Unit)? = null,
    documentButtons: List<ReaderToolEntry> = emptyList(),
    preferMenusBelow: Boolean = false,
    menuVisible: Boolean = true,
    menu: @Composable () -> Unit = {},
) {
    MotionVisibility(state.visible) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            BoxWithConstraints {
            val separateActions = documentButtons.isNotEmpty() && maxWidth < (240 + documentButtons.size * 40).dp
            @Composable fun Commands() {
                documentButtons.forEach { entry -> key(entry.documentAction) {
                    DocumentPanelButton(entry, state.sourceIcon, preferMenusBelow)
                } }
                state.sourceLabel?.let { label ->
                    ReaderTooltip(stringResource(label)) {
                        IconToggleButton(checked = state.sourceSelected, onCheckedChange = { actions.source() },
                            modifier = Modifier.size(40.dp).testTag("reader-source"),
                            colors = IconButtonDefaults.iconToggleButtonColors(
                                checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer)) {
                            ReaderGlyph(state.sourceIcon, stringResource(label))
                        }
                    }
                }
                if (menuVisible) Box {
                    menu()
                    ReaderTooltip(stringResource(state.toolsLabel)) {
                        IconButton(actions.tools, Modifier.size(48.dp).testTag("reader-tools")) {
                            ReaderGlyph("document-tools", stringResource(state.toolsLabel))
                        }
                    }
                }
            }
            Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (sourceSearch != null) sourceSearch() else {
                    ReaderTooltip(stringResource(state.previousLabel)) {
                        IconButton(
                            actions.previous,
                            Modifier.size(48.dp).testTag("reader-previous"),
                            enabled = state.previous,
                        ) {
                            ReaderGlyph("back", stringResource(state.previousLabel))
                        }
                    }
                    if (compactPosition) {
                        ReaderTooltip(stringResource(R.string.bookmark_navigation)) {
                            IconButton(actions.position, Modifier.size(48.dp).testTag("reader-position")) {
                                ReaderGlyph(if (state.bookmarks) "bookmark" else "chapters",
                                    stringResource(R.string.bookmark_navigation))
                            }
                        }
                    } else {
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
                    }
                    ReaderTooltip(stringResource(state.nextLabel)) {
                        IconButton(
                            actions.next,
                            Modifier.size(48.dp).testTag("reader-next"),
                            enabled = state.next,
                        ) {
                            ReaderGlyph("forward", stringResource(state.nextLabel))
                        }
                    }
                    if (compactPosition) Spacer(Modifier.weight(1f))
                }
                sourceControls()
                if (!separateActions) Commands()
            }
            if (separateActions) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) { Commands() }
            }
            }
        }
    }
}

@Composable
private fun DocumentPanelButton(entry: ReaderToolEntry, sourceIcon: String, preferBelow: Boolean) {
    val action = requireNotNull(entry.documentAction)
    val icon = if (action == DocumentButtons.Action.SOURCE) sourceIcon else action.icon
    var expanded by remember { mutableStateOf(false) }
    Box {
        ReaderTooltip(entry.title) {
            if (action == DocumentButtons.Action.SOURCE)
                IconToggleButton(checked = entry.checked == true, onCheckedChange = { entry.activate() },
                    enabled = entry.enabled, modifier = Modifier.size(40.dp).testTag("reader-source"),
                    colors = IconButtonDefaults.iconToggleButtonColors(
                        checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer)) {
                    ReaderGlyph(icon, entry.title)
                }
            else IconButton(onClick = { if (entry.children.isNotEmpty()) expanded = true else entry.activate() },
                enabled = entry.enabled, modifier = Modifier.size(40.dp).testTag("reader-button:${action.name}")) {
                ReaderGlyph(icon, entry.title)
            }
        }
        if (entry.children.isNotEmpty()) ReaderDocumentMenu(entry.children, expanded, { expanded = false }, preferBelow)
    }
}

/** UI-only commands: no Android menu or View enters a state holder or worker. */
internal data class ReaderToolEntry @JvmOverloads constructor(
    val id: Int,
    val title: String,
    val enabled: Boolean = true,
    val checked: Boolean? = null,
    val children: List<ReaderToolEntry> = emptyList(),
    val action: (() -> Unit)? = null,
    val dividerBefore: Boolean = false,
    val exclusive: Boolean = false,
    val documentAction: DocumentButtons.Action? = null,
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
    ReaderDocumentMenu(entries, expanded, dismiss, preferBelow = true)
}

@Composable
private fun menuGlyph(entry: ReaderToolEntry): String {
    entry.documentAction?.let { action ->
        return if (action == DocumentButtons.Action.SOURCE && entry.title == stringResource(R.string.pdf_page_text)) "text" else action.icon
    }
    val labels = listOf(
        R.string.home to "file", R.string.folders to "folder",
        R.string.bookmarks to "bookmark", R.string.history to "history",
        R.string.fullscreen_exit_button to "fullscreen-exit", R.string.open_file to "open", R.string.settings to "settings", R.string.help to "info",
        R.string.screen_controls to "brightness",
        R.string.spread_pages to "chapters", R.string.spread_page_rule to "file",
        R.string.fullscreen to "fullscreen", R.string.exit_fullscreen to "fullscreen-exit",
        R.string.rate_app to "thumb-up", R.string.feedback to "feedback",
        R.string.media_loop to "repeat", R.string.media_continue to "play-next",
        R.string.pdf_licenses to "info", R.string.clear_history to "history",
        R.string.reset_document_progress to "history", R.string.open_with to "open",
        R.string.share_document to "share", R.string.file_actions to "folder",
        R.string.file_create_folder to "folder", R.string.file_select_all to "check",
        R.string.file_selection_cancel to "close", R.string.file_copy to "copy",
        R.string.file_move to "move", R.string.file_rename to "edit",
        R.string.add_reading_bookmark to "bookmark", R.string.copy to "copy",
        R.string.chm_copy_text to "copy", R.string.chm_text_size to "text",
        R.string.book_read_mode to "chapters", R.string.reading_theme to "theme",
        R.string.reading_override to "theme", R.string.page_colors to "theme", R.string.zoom_thumbnails to "image",
        R.string.pdf_crop_margins to "crop", R.string.zoom_menu to "search",
        R.string.book_reading_settings to "settings", R.string.zoom_text_settings to "text",
        R.string.chm_encoding to "text", R.string.pdf_page_text to "text",
        R.string.ocr_page to "text", R.string.ocr_document to "text",
    )
    for ((label, icon) in labels) if (entry.title == stringResource(label)) return icon
    return "file"
}

/** Two Material menu panels share one popup so nested actions never cover their parent. */
@Composable
internal fun ReaderDocumentMenu(
    entries: List<ReaderToolEntry>, expanded: Boolean, dismiss: () -> Unit,
    preferBelow: Boolean = false,
) {
    var selected by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(expanded) { if (!expanded) selected = null }
    val visibility = remember { androidx.compose.animation.core.MutableTransitionState(false) }
    visibility.targetState = expanded
    if (!visibility.currentState && !visibility.targetState) return
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val width = minOf(208.dp, (configuration.screenWidthDp.dp - 20.dp) / 2)
    val desiredHeight = (configuration.screenHeightDp * .75f).dp
    val desiredHeightPx = with(density) { desiredHeight.roundToPx() }
    var availableHeight by remember { mutableIntStateOf(desiredHeightPx) }
    var opensBelow by remember { mutableStateOf(preferBelow) }
    val height = minOf(desiredHeight, with(density) { availableHeight.toDp() })
    val margin = with(density) { 8.dp.roundToPx() }
    val position = remember(margin, preferBelow, desiredHeightPx) {
        object : androidx.compose.ui.window.PopupPositionProvider {
            override fun calculatePosition(anchorBounds: androidx.compose.ui.unit.IntRect,
                windowSize: androidx.compose.ui.unit.IntSize,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                popupContentSize: androidx.compose.ui.unit.IntSize): androidx.compose.ui.unit.IntOffset {
                val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) anchorBounds.left
                    else anchorBounds.right - popupContentSize.width
                val aboveSpace = (anchorBounds.top - margin).coerceAtLeast(0)
                val belowSpace = (windowSize.height - anchorBounds.bottom - margin).coerceAtLeast(0)
                val below = when {
                    preferBelow && belowSpace >= desiredHeightPx -> true
                    !preferBelow && aboveSpace >= desiredHeightPx -> false
                    preferBelow && aboveSpace >= desiredHeightPx -> false
                    !preferBelow && belowSpace >= desiredHeightPx -> true
                    else -> belowSpace > aboveSpace
                }
                opensBelow = below
                availableHeight = (if (below) belowSpace else aboveSpace).coerceAtLeast(1)
                val y = if (below) anchorBounds.bottom else anchorBounds.top - popupContentSize.height
                return androidx.compose.ui.unit.IntOffset(
                    x.coerceIn(margin, (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin)),
                    y.coerceIn(margin, (windowSize.height - popupContentSize.height - margin).coerceAtLeast(margin)))
            }
        }
    }
    val child = entries.firstOrNull { it.id == selected }
    var lastChild by remember { mutableStateOf<ReaderToolEntry?>(null) }
    LaunchedEffect(child) { if (child != null) lastChild = child }
    @Composable fun Panel(items: List<ReaderToolEntry>, root: Boolean) {
        Surface(shape = MaterialTheme.shapes.extraSmall, shadowElevation = 3.dp, tonalElevation = 3.dp) {
            Column(Modifier.width(width).heightIn(max = height)
                .verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
                items.forEach { entry ->
                    if (entry.dividerBefore) HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(entry.title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
                        enabled = entry.enabled,
                        modifier = Modifier.testTag("reader-tool:${entry.id}")
                            .background(if (root && entry.id == selected) MaterialTheme.colorScheme.secondaryContainer
                                else androidx.compose.ui.graphics.Color.Transparent),
                        onClick = {
                            if (entry.children.isNotEmpty()) selected = if (selected == entry.id) null else entry.id
                            else { dismiss(); entry.activate() }
                        },
                        leadingIcon = { ReaderGlyph(if (entry.children.isNotEmpty()) "chevron-left" else menuGlyph(entry)) },
                        trailingIcon = entry.checked?.let { checked -> {
                            if (entry.exclusive) RadioButton(checked, null, enabled = entry.enabled)
                            else Checkbox(checked, null, enabled = entry.enabled)
                        } },
                    )
                }
            }
        }
    }
    androidx.compose.ui.window.Popup(position, dismiss,
        properties = androidx.compose.ui.window.PopupProperties(focusable = true)) {
        androidx.compose.animation.AnimatedVisibility(visibility,
            enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
        Box(Modifier.width(width * 2 + 4.dp).height(height)
            .clickable(remember { MutableInteractionSource() }, indication = null) { dismiss() }) {
            Row(Modifier.align(if (opensBelow) Alignment.TopEnd else Alignment.BottomEnd),
                verticalAlignment = if (opensBelow) Alignment.Top else Alignment.Bottom) {
                Box(Modifier.width(width).heightIn(max = height)) {
                    androidx.compose.animation.AnimatedVisibility(child != null,
                        enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
                        val shown = child ?: lastChild
                        if (shown != null) Box(readerFade(shown.id)) { Panel(shown.children, false) }
                    }
                }
                Spacer(Modifier.width(4.dp))
                key("root") { Panel(entries, true) }
            }
        }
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
                ReaderTooltip(stringResource(if (state.cancellable) R.string.ocr_cancel else R.string.close)) {
                    IconButton(
                        if (state.cancellable) cancel else dismiss,
                        enabled = !state.cancelling,
                        modifier = Modifier.testTag("ocr-cancel"),
                    ) {
                        ReaderGlyph("close", stringResource(
                            if (state.cancellable) R.string.ocr_cancel else R.string.close))
                    }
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
