package app.reader404.ui

import app.reader404.R
import app.reader404.reader.AppPalette
import app.reader404.reader.NavigationMode

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.SolidColor

internal data class ChromeState(
    val palette: AppPalette = AppPalette.forMode(false),
    val screen: String = "home",
    val title: String = "404reader",
    val showUp: Boolean = false,
    val upLabel: Int = R.string.back,
    val ready: Boolean = false,
    val fullscreen: Boolean = false,
    val previous: Boolean = false,
    val next: Boolean = false,
    val filterAvailable: Boolean = false,
    val filterInput: TextFieldState? = null,
    val focusRequest: Int = 0,
    val searchAvailable: Boolean = false,
    val documentInput: TextFieldState? = null,
    val documentSearchFocus: Int = 0,
    val selectedCount: Int = 0,
    val selectionEnabled: Boolean = true,
    val selectionFilesOnly: Boolean = true,
    val navigationMode: NavigationMode = NavigationMode.NORMAL,
)

internal enum class ReaderDestination(val screen: String, val icon: String, val label: Int) {
    DOCUMENT("home", "file", R.string.home),
    FOLDERS("folders", "folder", R.string.folders),
    BOOKMARKS("bookmarks", "bookmark", R.string.bookmarks),
    HISTORY("history", "history", R.string.history),
}

internal class ChromeActions(
    val up: () -> Unit,
    val previous: () -> Unit,
    val next: () -> Unit,
    val filter: () -> Unit,
    val filterChange: (String) -> Unit,
    val menu: () -> Unit,
    val destination: (String) -> Unit,
    val search: () -> Unit = {},
    val searchChange: (String) -> Unit = {},
    val closeSearch: () -> Unit = {},
    val clearSelection: () -> Unit = {},
    val shareSelection: () -> Unit = {},
    val moveSelection: () -> Unit = {},
)

@Composable
internal fun ChromeHeader(
    state: ChromeState,
    actions: ChromeActions,
    menu: @Composable () -> Unit = {},
) {
    if (state.screen == "folders" && state.selectedCount > 0) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ChromeButton("close", R.string.file_selection_cancel, "selection-cancel", actions.clearSelection)
                Text(stringResource(R.string.file_selected_count, state.selectedCount),
                    Modifier.weight(1f).padding(horizontal = 8.dp).testTag("selection-count"),
                    style = MaterialTheme.typography.titleLarge)
                ChromeButton("share", R.string.share_document, "selection-share", actions.shareSelection, state.selectionEnabled && state.selectionFilesOnly)
                ChromeButton("move", R.string.file_move, "selection-move", actions.moveSelection, state.selectionEnabled)
                Box {
                    ChromeButton("more", R.string.application_menu, "application-menu", actions.menu)
                    menu()
                }
            }
        }
        return
    }
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 8.dp, end = 4.dp)
                .then(readerFade(state.documentInput != null || state.filterInput != null)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.screen == "home" && state.documentInput != null) {
                HeaderSearchInput(state.documentInput, state.documentSearchFocus, actions.searchChange,
                    Modifier.weight(1f), R.string.search_hint, "document-search-input")
                ReaderTooltip(stringResource(R.string.search)) {
                    IconToggleButton(checked = true, onCheckedChange = { actions.closeSearch() },
                        modifier = Modifier.testTag("document-search"),
                        colors = IconButtonDefaults.iconToggleButtonColors(
                            checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer)) {
                        ReaderGlyph("search", stringResource(R.string.search))
                    }
                }
            } else {
                if (state.showUp) ChromeButton("back", state.upLabel, "up-folder", actions.up)
                if (state.filterInput != null)
                    key(state.filterInput) {
                        HeaderSearchInput(
                            state.filterInput, state.focusRequest, actions.filterChange,
                            Modifier.weight(1f), R.string.filter_current_list, "list-filter-input",
                        )
                    }
                else
                    Text(
                        state.title,
                        Modifier.weight(1f).padding(horizontal = 8.dp).testTag("screen-title"),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                if (state.screen == "home") {
                    ChromeButton(
                        "back",
                        R.string.document_back,
                        "document-back",
                        actions.previous,
                        state.previous,
                    )
                    ChromeButton(
                        "forward",
                        R.string.document_forward,
                        "document-forward",
                        actions.next,
                        state.next,
                    )
                }
                if (state.screen == "home" && state.searchAvailable)
                    ChromeButton("search", R.string.search, "document-search", actions.search, state.ready)
            }
            if (state.filterAvailable)
                ReaderTooltip(stringResource(R.string.filter_current_list)) {
                    IconToggleButton(checked = state.filterInput != null,
                        onCheckedChange = { actions.filter() },
                        modifier = Modifier.testTag("list-filter-action"),
                        colors = IconButtonDefaults.iconToggleButtonColors(
                            checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer)) {
                        ReaderGlyph("search", stringResource(R.string.filter_current_list))
                    }
                }
            if (state.screen != "settings") Box {
                ChromeButton("more", R.string.application_menu, "application-menu", actions.menu)
                menu()
            }
        }
    }
}

// A model update may echo an edit. Do not disturb selection or an active IME composition.
internal fun TextFieldState.syncQuery(value: String) {
    if (text.toString() != value) setTextAndPlaceCursorAtEnd(value)
}

@Composable
internal fun HeaderSearchInput(fieldState: TextFieldState, request: Int, change: (String) -> Unit,
    modifier: Modifier, labelRes: Int, tag: String) {
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val label = stringResource(labelRes)
    val onChange by rememberUpdatedState(change)
    LaunchedEffect(fieldState) {
        snapshotFlow { fieldState.text.toString() }.collect { onChange(it) }
    }
    LaunchedEffect(request) {
        focus.requestFocus()
        keyboard?.show()
    }
    BasicTextField(
        state = fieldState,
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .focusRequester(focus)
                .testTag(tag)
                .semantics { contentDescription = label },
        textStyle =
            MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onSurface),
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = if (labelRes == R.string.filter_current_list) ImeAction.Done else ImeAction.Search, autoCorrectEnabled = false),
        onKeyboardAction = {
            manager.clearFocus()
            keyboard?.hide()
        },
        decorator = { field ->
            Box(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (fieldState.text.isEmpty())
                    Text(
                        label,
                        modifier = Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                field()
            }
        },
    )
}

@Composable
private fun ChromeButton(
    kind: String,
    label: Int,
    tag: String,
    action: () -> Unit,
    enabled: Boolean = true,
) {
    ReaderTooltip(stringResource(label)) {
        IconButton(onClick = action, enabled = enabled, modifier = Modifier.testTag(tag)) {
            ReaderGlyph(kind, stringResource(label))
        }
    }
}

@Composable
internal fun ChromeNavigation(state: ChromeState, actions: ChromeActions) {
    val labels = state.navigationMode == NavigationMode.LABELS
    NavigationBar(
        Modifier.height(if (labels) 88.dp else 72.dp).testTag("main-navigation"),
        windowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        for (destination in ReaderDestination.entries) ReaderTooltip(stringResource(destination.label), Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth()) {
                NavigationBarItem(
                    selected = state.screen == destination.screen,
                    onClick = { actions.destination(destination.screen) },
                    icon = { ReaderGlyph(destination.icon, if (labels) null else stringResource(destination.label)) },
                    label = if (labels) {{ Text(stringResource(destination.label), maxLines = 2,
                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) }} else null,
                    alwaysShowLabel = true,
                    modifier = Modifier.testTag("destination-${destination.screen}"),
                )
            }
        }
    }
}
