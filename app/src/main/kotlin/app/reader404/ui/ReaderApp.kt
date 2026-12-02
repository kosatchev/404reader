package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.ReaderViewModel

import android.webkit.WebView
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
    val sourceCaption: String = "",
    val bookmarkMode: Boolean = false,
    val showSource: Boolean = false,
    val showControls: Boolean = false,
    val showChrome: Boolean = true,
    val searchVisible: Boolean = false,
    val searchTarget: Int = R.string.search_page,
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
            .then(
                if (chrome.fullscreen) Modifier.displayCutoutPadding()
                else Modifier.safeDrawingPadding()
            )
            .imePadding()
    ) {
        if (state.showChrome)
            ChromeHeader(chrome, actions) {
                ReaderToolsMenu(app.tools(), app.menuExpanded, { app.menuExpanded = false })
            }
        if (app.loading)
            LinearProgressIndicator(
                Modifier.fillMaxWidth().height(3.dp).testTag("document-loading")
            )
        Box(Modifier.weight(1f)) {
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

        if (state.showChrome) ChromeNavigation(chrome, actions)
    }
    app.fileActions.Content()
    app.dialogs.Content()
    ReaderModalContent(app.prompt, app::dismissPrompt)
}

@Composable
private fun ReadingWorkspace(app: MainActivity, state: ReaderWorkspaceState, fullscreen: Boolean) {
    Box(Modifier.fillMaxSize().testTag("reading-workspace")) {
        Column(Modifier.fillMaxSize()) {
            if (state.searchVisible) DocumentSearch(app, state)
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
                if (state.sourceVisible) {
                    Column(Modifier.weight(1f).background(MaterialTheme.colorScheme.surface)) {
                        if (!fullscreen) SourceToolbar(app, state)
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
        }
        if (state.showSource)
            FloatingActionButton(
                app::toggleSource,
                Modifier.align(Alignment.BottomEnd).padding(20.dp).testTag("source-fab"),
            ) {
                ReaderGlyph("code", stringResource(R.string.show_source))
            }
        if (state.showControls)
            FilledTonalButton(
                { app.hidePanels(false) },
                Modifier.align(Alignment.TopEnd).padding(8.dp).testTag("show-panels"),
            ) {
                Text(stringResource(R.string.show_panels))
            }
        ReaderOverlay(app.display.overlayState(), app.palette) { app.display.set(false) }
    }
}

@Composable
private fun SourceToolbar(app: MainActivity, state: ReaderWorkspaceState) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            { app.bookmarks.show(app.bookmarks.mode()) },
            Modifier.weight(1f).heightIn(min = 48.dp).testTag("source-position"),
        ) {
            ReaderGlyph(if (state.bookmarkMode) "bookmark" else "chapters")
            Text(
                state.sourceCaption,
                Modifier.padding(start = 6.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton({ app.startSearch(true) }, Modifier.size(48.dp), enabled = state.sourceReady) {
            ReaderGlyph("search", stringResource(R.string.search_code))
        }
        IconButton(
            app::copySource,
            Modifier.size(48.dp).testTag("source-copy"),
            enabled = state.sourceReady,
        ) {
            ReaderGlyph("copy", stringResource(R.string.copy))
        }
        if (!state.standalone) {
            IconButton(app::expandSource, Modifier.size(48.dp).testTag("source-expand")) {
                ReaderGlyph(
                    if (state.expanded) "down" else "up",
                    stringResource(if (state.expanded) R.string.collapse else R.string.expand),
                )
            }
            IconButton(app::closeSource, Modifier.size(48.dp)) {
                ReaderGlyph("close", stringResource(R.string.close_source))
            }
        }
    }
}

@Composable
private fun DocumentSearch(app: MainActivity, state: ReaderWorkspaceState) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(app.searchFocusRequest) {
        if (app.searchFocusRequest > 0) {
            focus.requestFocus()
            keyboard?.show()
        }
    }
    Surface {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(state.searchTarget),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    state.counter,
                    Modifier.testTag("search-count").semantics {
                        contentDescription = state.counterDescription
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                IconButton({ app.finder?.next(false) }, Modifier.size(48.dp)) {
                    ReaderGlyph("up", stringResource(R.string.previous_match))
                }
                IconButton({ app.finder?.next(true) }, Modifier.size(48.dp)) {
                    ReaderGlyph("down", stringResource(R.string.next_match))
                }
                IconButton(app::closeSearch, Modifier.size(48.dp)) {
                    ReaderGlyph("close", stringResource(R.string.close_search))
                }
            }
            OutlinedTextField(
                state.query,
                app::changeSearch,
                Modifier.fillMaxWidth().focusRequester(focus).testTag("document-search-input"),
                label = { Text(stringResource(R.string.search_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            )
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
