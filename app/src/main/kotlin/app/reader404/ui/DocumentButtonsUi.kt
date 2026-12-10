package app.reader404.ui

import android.content.SharedPreferences
import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.DocumentButtons
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
private fun documentButtonMask(prefs: SharedPreferences, group: DocumentButtons.Group): Int {
    var mask by remember(prefs, group) { mutableIntStateOf(DocumentButtons.read(prefs, group)) }
    DisposableEffect(prefs, group) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == group.key) mask = DocumentButtons.read(prefs, group)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        mask = DocumentButtons.read(prefs, group)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return mask
}

internal object DocumentButtonsUi {
    fun group(app: MainActivity): DocumentButtons.Group {
        val ref = app.current ?: return DocumentButtons.Group.TEXT
        val animated = (app.readerSession as? ImageReaderSession)?.contentAnimated == true
        return DocumentButtons.group(ref.name, ref.mime, animated)
    }

    fun show(app: MainActivity, group: DocumentButtons.Group) {
        ReaderDialogHost.show(app) { dismiss ->
            val mask = documentButtonMask(app.prefs, group)
            DocumentButtonsDialog(group, mask, { action, checked ->
                val current = DocumentButtons.read(app.prefs, group)
                app.prefs.edit().putInt(group.key,
                    if (checked) current or action.bit else current and action.bit.inv()).apply()
            }, dismiss)
        }
    }
}

@Composable
internal fun DocumentButtonsDialog(group: DocumentButtons.Group, mask: Int,
    change: (DocumentButtons.Action, Boolean) -> Unit, dismiss: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.document_panel_buttons)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(group.label), style = MaterialTheme.typography.titleSmall)
                group.actions.forEach { action ->
                    val checked = mask and action.bit != 0
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("panel-choice:${action.name}")
                        .toggleable(checked, role = Role.Checkbox, onValueChange = { change(action, it) }),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Checkbox(checked, null)
                        ReaderGlyph(action.icon(group), modifier = Modifier.size(24.dp).testTag("panel-choice-icon:${action.name}"))
                        Text(stringResource(action.label(group)), Modifier.weight(1f))
                    }
                }
            }
        },
        confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.document_panel_done)) } })
}

/** All root commands keep one action owner; preferences only choose their presentation. */
@Composable
internal fun ReaderDocumentFooter(app: MainActivity?, state: ReaderFooterState, actions: ReaderFooterActions,
    entries: () -> List<ReaderToolEntry>, expanded: Boolean, dismiss: () -> Unit,
    compactPosition: Boolean = false, preferBelow: Boolean = false,
    sourceControls: @Composable () -> Unit = {}, sourceSearch: (@Composable RowScope.() -> Unit)? = null) {
    if (app == null) {
        ReaderFooter(state, actions, compactPosition, sourceControls, sourceSearch) {
            ReaderDocumentMenu(entries(), expanded, dismiss, preferBelow)
        }
        return
    }
    val group = DocumentButtonsUi.group(app)
    val mask = documentButtonMask(app.prefs, group)
    val ready = app.documentCommandsReady()
    val all = entries().map { if (ready) it else it.copy(enabled = false) }
    val panel = all.filter { it.documentAction?.let { action -> mask and action.bit != 0 } == true }
    val remaining = all.filterNot { it in panel }
    val menu = remaining.mapIndexed { index, entry ->
        val display = setOf(DocumentButtons.Action.SOURCE, DocumentButtons.Action.LIGHT, DocumentButtons.Action.FULLSCREEN)
        entry.copy(dividerBefore = index > 0 && entry.documentAction in display &&
            remaining.take(index).none { it.documentAction in display })
    }
    ReaderFooter(state.copy(sourceLabel = null), actions, compactPosition, sourceControls, sourceSearch,
        documentButtons = panel, preferMenusBelow = preferBelow, menuVisible = menu.isNotEmpty()) {
        ReaderDocumentMenu(menu, expanded, dismiss, preferBelow)
    }
}
