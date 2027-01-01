package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.AppPalette
import app.reader404.reader.HintAlignment
import app.reader404.reader.HintField
import app.reader404.reader.ReadingHint
import app.reader404.reader.ReadingHintOptions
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
import kotlin.math.roundToInt

internal object ReaderHintSettingsUi {
    fun show(app: MainActivity) {
        val initial = ReadingHintOptions.read(app.prefs)
        ReaderDialogHost.show(app) { dismiss ->
            ReaderHintSettingsDialog(initial, app.palette, dismiss) { value ->
                value.save(app.prefs)
                app.display.refresh()
                dismiss()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderHintSettingsDialog(initial: ReadingHintOptions, palette: AppPalette,
    dismiss: () -> Unit, save: (ReadingHintOptions) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    val duration = remember { SliderState(initial.durationMs.toFloat(), trackRange = 500f..10000f) }
    val textSize = remember { SliderState(initial.textSize.toFloat(), steps = 13, trackRange = 10f..24f) }
    val opacity = remember { SliderState(initial.backgroundOpacity.toFloat(), steps = 19, trackRange = 0f..100f) }
    val value = draft.copy(
        durationMs = duration.value.roundToInt(),
        textSize = textSize.value.roundToInt(),
        backgroundOpacity = opacity.value.roundToInt(),
    )
    val preview = ReadingHint(
        file = stringResource(R.string.hint_example_file),
        chapter = stringResource(R.string.hint_example_chapter),
        page = stringResource(R.string.hint_page_in_chapter, 12, 24),
        progress = "37%",
    ).text(value.fields)
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.fullscreen_hint)) },
        text = {
            Column(Modifier.heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.hint_preview), style = MaterialTheme.typography.titleSmall)
                Surface(color = MaterialTheme.colorScheme.background, shape = MaterialTheme.shapes.medium) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(8.dp).testTag("hint-preview"),
                        contentAlignment = when (value.alignment) {
                            HintAlignment.LEFT -> Alignment.TopStart
                            HintAlignment.CENTER -> Alignment.TopCenter
                            HintAlignment.RIGHT -> Alignment.TopEnd
                        }) {
                        if (preview.isEmpty()) Text(stringResource(R.string.hint_empty),
                            style = MaterialTheme.typography.bodySmall)
                        else ReaderHintBubble(preview, value, palette, "hint-preview-text")
                    }
                }
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("hint-enabled")
                        .toggleable(value.enabled, role = Role.Switch,
                            onValueChange = { draft = draft.copy(enabled = it) }),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.hint_show), Modifier.weight(1f).padding(end = 8.dp))
                        Switch(value.enabled, onCheckedChange = null)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.hint_content), Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall)
                        SettingHelpButton(R.string.hint_content, R.string.hint_content_help)
                    }
                    for (field in HintField.entries) {
                        val checked = field in value.fields
                        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).testTag("hint-field:${field.id}")
                            .toggleable(checked, role = Role.Checkbox, onValueChange = { on ->
                                draft = draft.copy(fields = if (on) value.fields + field else value.fields - field)
                            }), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked, onCheckedChange = null)
                            Text(stringResource(when (field) {
                                HintField.FILE -> R.string.hint_file
                                HintField.CHAPTER -> R.string.hint_chapter
                                HintField.PAGE -> R.string.hint_page
                                HintField.PROGRESS -> R.string.hint_progress
                            }), Modifier.padding(start = 8.dp))
                        }
                    }
                    Text(stringResource(R.string.hint_duration, value.durationMs / 1000f))
                    Slider(state = duration,
                        modifier = Modifier.testTag("hint-duration"),
                        onValueChange = { duration.value = (it / 100).roundToInt() * 100f })
                    HorizontalDivider()
                    Text(stringResource(R.string.appearance), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.hint_text_size, value.textSize))
                    Slider(state = textSize,
                        modifier = Modifier.testTag("hint-text-size"),
                        onValueChange = { textSize.value = it })
                    Text(stringResource(R.string.hint_opacity, value.backgroundOpacity))
                    Slider(state = opacity,
                        modifier = Modifier.testTag("hint-opacity"),
                        onValueChange = { opacity.value = it })
                    Text(stringResource(R.string.hint_alignment))
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        HintAlignment.entries.forEachIndexed { index, alignment ->
                            SegmentedButton(selected = value.alignment == alignment,
                                onClick = { draft = draft.copy(alignment = alignment) },
                                shape = SegmentedButtonDefaults.itemShape(index, HintAlignment.entries.size),
                                modifier = Modifier.testTag("hint-alignment:${alignment.id}")) {
                                Text(stringResource(when (alignment) {
                                    HintAlignment.LEFT -> R.string.hint_left
                                    HintAlignment.CENTER -> R.string.hint_center
                                    HintAlignment.RIGHT -> R.string.hint_right
                                }))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { save(value) }, modifier = Modifier.testTag("hint-save")) {
            Text(stringResource(R.string.spread_apply))
        } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } })
}
