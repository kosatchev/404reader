package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.ReaderViewModel
import app.reader404.reader.NavigationMode

import android.webkit.WebView
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** UI references belong to the Activity; retained document resources live in ReaderViewModel. */
internal data class ReaderWorkspaceState(
    val session: ReaderSession? = null,
    val source: WebView? = null,
    val sourceVisible: Boolean = false,
    val expanded: Boolean = false,
    val standalone: Boolean = false,
    val sourceReady: Boolean = false,
    val sourceWrapped: Boolean = false,
    val sourceCaption: String = "",
    val showControls: Boolean = false,
    val showChrome: Boolean = true,
    val searchVisible: Boolean = false,
    val searchTarget: Int = R.string.search,
    val searchWholeDocument: Boolean = true,
    val searchInCode: Boolean = false,
    val query: String = "",
    val counter: String = "",
    val counterDescription: String = "",
)

@Composable
internal fun ReaderApp(app: MainActivity, chrome: ChromeState, actions: ChromeActions) {
    val state = app.workspace.value
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(app.keyboardDismissRequest) {
        if (app.keyboardDismissRequest > 0) {
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    Column(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .then(if (chrome.fullscreen) Modifier else Modifier.safeDrawingPadding())
            .imePadding()
    ) {
        MotionVisibility(state.showChrome) {
            ChromeHeader(chrome, actions) {
                ReaderToolsMenu(app.tools(), app.menuExpanded, { app.menuExpanded = false })
                app.fileActions.Menu()
            }
        }
        MotionVisibility(chrome.screen == "home" && state.searchVisible && !state.searchInCode) { DocumentSearch(app, state) }
        if (chrome.screen == "home" && app.loading)
            LinearProgressIndicator(
                Modifier.fillMaxWidth().height(3.dp).testTag("document-loading")
            )
        Box(Modifier.weight(1f).background(MaterialTheme.colorScheme.background).then(readerFade(chrome.screen))) {
            if (chrome.screen == "home") ReadingWorkspace(app, state, chrome.fullscreen)
            else
                key(chrome.screen, app.screenGeneration) {
                    when (chrome.screen) {
                        "folders" -> app.folderLibrary.Content()
                        "bookmarks" -> app.bookmarkLibrary.Content()
                        "history" -> app.historyList.Content()
                        "settings" -> SettingsUi.Content(app)
                        "help" -> HelpContent()
                    }
                }
        }

        MotionVisibility(state.showChrome && chrome.navigationMode != NavigationMode.COMPACT) {
            ChromeNavigation(chrome, actions)
        }
    }
    app.fileActions.Content()
    app.dialogs.Content()
    ReaderModalContent(app.prompt, app::dismissPrompt)
}

@Composable
private fun ReadingWorkspace(app: MainActivity, state: ReaderWorkspaceState, fullscreen: Boolean) {
    Box(Modifier.fillMaxSize().then(readerFade(state.sourceVisible)).testTag("reading-workspace")) {
        val brightness = app.screenControls.gesturePercent
        Column(Modifier.fillMaxSize()) {
            if (app.hintVisible && !fullscreen)
                DependencyHint(app, state.session is ImageReaderSession)
            Column(Modifier.weight(1f)) {
                if (!state.sourceVisible || !state.expanded) {
                    Box(Modifier.weight(1f)) {
                        key(state.session) {
                            state.session?.Content()
                                ?: WelcomeContent(app::pickFile) { app.pickTree(false) }
                        }
                    }
                }
                if (state.sourceVisible && !fullscreen && !app.panelsHidden && app.current != null)
                    DocumentFooter(app, state)
                MotionVisibility(state.sourceVisible && state.searchVisible && state.searchInCode && !fullscreen && !app.panelsHidden) {
                    DocumentSearch(app, state)
                }
                if (state.sourceVisible) {
                    Column(Modifier.weight(1f).background(MaterialTheme.colorScheme.surface)) {
                        Box(Modifier.weight(1f)) {
                            val source = state.source
                            val error = app.sourceFailure
                            when {
                                error != null ->
                                    Column(Modifier.padding(20.dp)) {
                                        Text(
                                            stringResource(error.message),
                                            Modifier.testTag("source-error"),
                                        )
                                        TextButton({
                                            app.loadSource(
                                                error.primary,
                                                error.visit,
                                                error.restoring,
                                            )
                                        }) {
                                            Text(stringResource(R.string.retry))
                                        }
                                        if (error.primary)
                                            TextButton(app::pickFile) {
                                                Text(stringResource(R.string.open_file))
                                            }
                                    }
                                source != null ->
                                    key(source) {
                                        ReaderWebView(source, Modifier.fillMaxSize())
                                    }
                                else ->
                                    Column(
                                        Modifier.padding(20.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        CircularProgressIndicator(Modifier.size(32.dp))
                                        Text(stringResource(R.string.wait))
                                    }
                            }
                        }
                    }
                }
            }
            if (!fullscreen && !app.panelsHidden && app.current != null &&
                !state.sourceVisible && (state.standalone || state.session is WebReaderSession ||
                    state.session is ZimReaderSession))
                DocumentFooter(app, state)
        }
        if (state.showControls)
            FilledTonalButton(
                { app.hidePanels(false) },
                Modifier.align(Alignment.TopEnd).padding(8.dp).testTag("show-panels"),
            ) {
                Text(stringResource(R.string.show_panels))
            }
        ReaderOverlay(app.display.overlayState(), app.palette) { app.display.set(false) }
        if (brightness != null) Surface(
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 32.dp).testTag("brightness-indicator"),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                ReaderGlyph("brightness", stringResource(R.string.screen_controls))
                Text("$brightness%", Modifier.padding(start = 8.dp))
            }
        }
    }
}

@Composable
internal fun ReaderSourceControls(app: MainActivity, state: ReaderWorkspaceState) {
    val searching = state.searchVisible && state.searchInCode
    ReaderTooltip(stringResource(if (state.session is PdfReaderSession) R.string.search else R.string.search_code)) {
        IconToggleButton(checked = searching,
            onCheckedChange = { if (searching) app.closeSearch() else app.startSearch(true) },
            modifier = Modifier.size(40.dp), enabled = state.sourceReady,
            colors = IconButtonDefaults.iconToggleButtonColors(
                checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer)) {
            ReaderGlyph("search",
                stringResource(if (state.session is PdfReaderSession) R.string.search else R.string.search_code))
        }
    }
    ReaderTooltip(stringResource(R.string.source_wrap)) {
        IconToggleButton(
            checked = state.sourceWrapped,
            onCheckedChange = { app.code?.let { WrapTransition.evaluate(it, CodeLayout.TOGGLE, null) } },
            modifier = Modifier.size(40.dp).testTag("source-wrap"),
            enabled = state.sourceReady,
            colors = IconButtonDefaults.iconToggleButtonColors(
                checkedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                checkedContentColor = MaterialTheme.colorScheme.onSecondaryContainer),
        ) {
            ReaderGlyph("wrap", stringResource(R.string.source_wrap))
        }
    }
}

@Composable
private fun DocumentSearch(app: MainActivity, state: ReaderWorkspaceState) {
    Surface {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.session is ZimReaderSession) {
                    TextButton({ state.session.showTitles(state.query) }, Modifier.weight(1f)) {
                        Text(stringResource(R.string.zim_find_title), maxLines = 2)
                    }
                } else if (!state.searchInCode) {
                    Row(Modifier.weight(1f).heightIn(min = 48.dp)
                        .toggleable(state.searchWholeDocument, role = androidx.compose.ui.semantics.Role.Checkbox,
                            onValueChange = app::setSearchScope),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(state.searchWholeDocument, null)
                        Text(stringResource(R.string.search_whole_document),
                            style = MaterialTheme.typography.bodySmall)
                    }
                } else Text(
                    stringResource(state.searchTarget), Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    state.counter,
                    Modifier.testTag("search-count").semantics {
                        contentDescription = state.counterDescription
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                ReaderTooltip(stringResource(R.string.previous_match)) {
                    IconButton({ app.finder?.next(false) }, Modifier.size(48.dp)) {
                        ReaderGlyph("up", stringResource(R.string.previous_match))
                    }
                }
                ReaderTooltip(stringResource(R.string.next_match)) {
                    IconButton({ app.finder?.next(true) }, Modifier.size(48.dp)) {
                        ReaderGlyph("down", stringResource(R.string.next_match))
                    }
                }
            }
        }
    }
}

@Composable
private fun DependencyHint(app: MainActivity, image: Boolean) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 4.dp)) {
            Text(stringResource(if (image) R.string.image_folder_hint else R.string.dependencies))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ app.pickTree(true) }, Modifier.weight(1f)) {
                    Text(stringResource(R.string.open_folder))
                }
                ReaderTooltip(stringResource(R.string.close)) {
                    IconButton({
                        app.hintDismissed = true
                        app.hintVisible = false
                    }) {
                        ReaderGlyph("close", stringResource(R.string.close))
                    }
                }
            }
        }
    }
}
