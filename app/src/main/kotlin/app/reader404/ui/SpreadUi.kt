package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.SpreadSettings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal object SpreadUi {
    fun pageLabel(context: android.content.Context, sequence: app.reader404.reader.PageSequence, page: Int, total: Boolean = true): String {
        val part = sequence.part(page)
        val label = if (part.half == 0) (part.source + 1).toString() else context.getString(R.string.spread_number_half,
            part.source + 1, context.getString(if (part.half == 1) R.string.spread_number_left else R.string.spread_number_right))
        return if (total) context.getString(R.string.spread_number_total, label, sequence.sources) else label
    }
    fun progress(context: android.content.Context, sequence: app.reader404.reader.PageSequence, page: Int): DocumentProgress? {
        if (sequence.sources == 0) return null
        val part = sequence.part(page)
        val stage = if (part.half == 0 || page != sequence.index(part.source)) 1f else .5f
        return DocumentProgress((part.source + stage) / sequence.sources, pageLabel(context, sequence, page))
    }
    fun chooseDefault(app: MainActivity, images: Boolean) = show(app, images, null)
    fun document(app: MainActivity, images: Boolean, identity: String) = show(app, images, identity)
    private fun show(app: MainActivity, images: Boolean, identity: String?) {
        val family = if (images) SpreadSettings.IMAGES else SpreadSettings.DOCUMENTS
        val defaults = SpreadSettings.defaults(app.prefs, family)
        val initial = identity?.let { SpreadSettings.configuration(app.prefs, family, it) } ?: defaults
        ReaderDialogHost.show(app) { dismiss ->
            var method by remember { mutableStateOf(initial.method) }
            var order by remember { mutableStateOf(initial.order) }
            var inherited by remember { mutableStateOf(identity != null && !SpreadSettings.overridden(app.prefs, identity)) }
            val currentMethod = method
            val currentOrder = order
            AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.spread_pages)) },
                text = {
                    Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                        if (identity != null) {
                            Row(Modifier.fillMaxWidth().toggleable(inherited, role = Role.Switch, onValueChange = {
                                inherited = it
                                if (it) { method = defaults.method; order = defaults.order }
                            }), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.spread_use_defaults), Modifier.weight(1f))
                                Switch(inherited, null)
                            }
                            HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        }
                        Text(stringResource(R.string.spread_method), color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.titleSmall)
                        Column(Modifier.selectableGroup()) {
                            SpreadSettings.Method.entries.forEach { value ->
                                SpreadRadio(value.label, currentMethod == value, true) { method = value }
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        Text(stringResource(R.string.spread_order), color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.titleSmall)
                        Column(Modifier.selectableGroup()) {
                            SpreadSettings.Order.entries.forEach { value ->
                                SpreadRadio(value.label, currentOrder == value, currentMethod != SpreadSettings.Method.OFF) { order = value }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = {
                    app.savePosition()
                    val value = SpreadSettings.Configuration(method, order)
                    if (identity == null || inherited) SpreadSettings.saveDefaults(app.prefs, family, value)
                    if (identity != null) SpreadSettings.choose(app.prefs, identity, if (inherited) null else value)
                    dismiss()
                    val openIdentity = if (images) (app.readerSession as? ImageReaderSession)?.spreadIdentity
                        else (app.readerSession as? PdfReaderSession)?.host?.ref?.id()
                    if (identity != null || openIdentity != null && !SpreadSettings.overridden(app.prefs, openIdentity)) reload(app)
                    else app.settingsRevision++
                }) { Text(stringResource(R.string.spread_apply)) } },
                dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } })
        }
    }
    fun exception(app: MainActivity, identity: String, source: String) {
        ReaderChoices.show(app, R.string.spread_page_rule, SpreadSettings.Rule.entries.map { app.s(it.label) }.toTypedArray(),
            SpreadSettings.rule(app.prefs, identity, source).ordinal) { choice ->
            app.savePosition()
            SpreadSettings.pageRule(app.prefs, identity, source, SpreadSettings.Rule.entries[choice])
            reload(app)
        }
    }
    private fun reload(app: MainActivity) {
        app.settingsRevision++
        if (app.screen == "settings") app.settingsReload = true
        else app.current?.let { app.open(it.copy(), false, false, false) }
    }
}

@Composable
private fun SpreadRadio(label: Int, selected: Boolean, enabled: Boolean, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = choose).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, null, enabled = enabled)
        Text(stringResource(label), Modifier.padding(start = 12.dp),
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .38f))
    }
}
