package app.reader404.ui

import app.reader404.R
import app.reader404.reader.PageZoom
import app.reader404.reader.PageLayouts
import app.reader404.reader.ZoomSettings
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
internal fun PageStepsDialog(initial: List<PageZoom.Mode>, onSave: (List<PageZoom.Mode>) -> Unit, onDismiss: () -> Unit) {
    val modes = remember(initial) { initial.filter { it in PageZoom.scaleModes }.toMutableStateList() }
    StepsDialog(R.string.zoom_page_settings, R.string.zoom_double_tap_hint, onDismiss,
        { onSave(PageZoom.scaleModes.filter { it in modes }); onDismiss() },
        { modes.clear(); modes.addAll(listOf(PageZoom.Mode.FIT, PageZoom.Mode.WIDTH, PageZoom.Mode.WIDTH_2)) }) {
        PageZoom.scaleModes.forEach { mode ->
            StepCheckbox(stringResource(mode.label), mode in modes, "zoom-step:${mode.id}",
                mode !in modes || modes.size > 1) { if (it) modes.add(mode) else modes.remove(mode) }
        }
    }
}

@Composable
internal fun TextZoomDialog(initial: List<Int>, onSave: (List<Int>) -> Unit, onDismiss: () -> Unit) {
    val steps = remember(initial) { initial.toMutableStateList() }
    StepsDialog(R.string.zoom_text_settings, R.string.zoom_text_steps, onDismiss,
        { onSave(ZoomSettings.textOptions.filter { it in steps }); onDismiss() },
        { steps.clear(); steps.addAll(listOf(100, 125, 150, 200)) }) {
        ZoomSettings.textOptions.forEach { value ->
            StepCheckbox("$value%", value in steps, "text-step:$value", value !in steps || steps.size > 1) {
                if (it) steps.add(value) else steps.remove(value)
            }
        }
    }
}

@Composable
internal fun PageLayoutsDialog(initial: Set<String>, onSave: (Set<String>) -> Unit, onDismiss: () -> Unit) {
    val steps = remember(initial) { initial.toMutableStateList() }
    StepsDialog(R.string.zoom_pinch_settings, R.string.zoom_pinch_hint, onDismiss,
        { onSave(steps.toSet()); onDismiss() },
        { steps.clear(); steps.addAll(PageLayouts.DEFAULT.split(',')) }) {
        PageLayouts.options.forEach { id ->
            val label = PageZoom.Mode.from(id)?.let { stringResource(it.label) }
                ?: stringResource(R.string.zoom_thumbnail_columns, id.removePrefix("grid").toInt())
            StepCheckbox(label, id in steps, "layout-step:$id") { if (it) steps.add(id) else steps.remove(id) }
        }
    }
}

@Composable
private fun StepsDialog(title: Int, hint: Int, dismiss: () -> Unit, save: () -> Unit,
    defaults: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(title), Modifier.weight(1f))
            SettingHelpButton(title, hint)
        }
    },
        text = { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            content()
            TextButton(defaults) { Text(stringResource(R.string.zoom_defaults)) }
        } }, confirmButton = { TextButton(save) { Text(stringResource(android.R.string.ok)) } },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun StepCheckbox(label: String, checked: Boolean, tag: String, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled,
        role = Role.Checkbox, onValueChange = change).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Text(label, Modifier.padding(start = 8.dp))
    }
}
