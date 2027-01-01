package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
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

internal object ScreenSettingsUi {
    fun show(app: MainActivity) {
        ReaderDialogHost.show(app) { dismiss ->
            val control = app.screenControls
            val value = control.options
            val brightness = remember(value.percent) {
                SliderState(value.percent.toFloat(), trackRange = 1f..100f)
            }
            var times by remember { mutableStateOf(false) }
            DisposableEffect(control) { onDispose { control.cancelPreview() } }
            AlertDialog(
                onDismissRequest = dismiss,
                title = { Text(stringResource(R.string.screen_controls)) },
                text = {
                    Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ScreenToggle(stringResource(R.string.screen_system_brightness), value.system, "screen-system") {
                            control.change(value.copy(system = it))
                        }
                        Text(stringResource(R.string.screen_brightness_value, brightness.value.roundToInt()))
                        Slider(
                            state = brightness,
                            enabled = !value.system,
                            modifier = Modifier.testTag("screen-brightness"),
                            onValueChange = {
                                brightness.value = it
                                control.previewBrightness(it.roundToInt())
                            },
                            onValueChangeFinished = {
                                control.change(value.copy(percent = brightness.value.roundToInt()))
                            },
                        )
                        ScreenToggle(stringResource(R.string.screen_brightness_gesture), value.gesture, "screen-gesture") {
                            control.change(value.copy(gesture = it))
                        }
                        HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.screen_keep_awake), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            SettingHelpButton(R.string.screen_keep_awake, R.string.screen_reading_only)
                        }
                        Box {
                            OutlinedButton(onClick = { times = true }, modifier = Modifier.testTag("screen-awake")) {
                                Text(timeLabel(app, value.awake))
                            }
                            DropdownMenu(expanded = times, onDismissRequest = { times = false }) {
                                ReaderScreen.TIMES.forEach { minutes ->
                                    DropdownMenuItem(text = { Text(timeLabel(app, minutes)) },
                                        onClick = { times = false; control.change(value.copy(awake = minutes)) },
                                        modifier = Modifier.testTag("screen-awake:$minutes"))
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.close)) } },
            )
        }
    }

    private fun timeLabel(app: MainActivity, minutes: Int): String = when (minutes) {
        0 -> app.s(R.string.screen_system_timeout)
        -1 -> app.s(R.string.screen_document_open)
        else -> app.getString(R.string.screen_minutes, minutes)
    }
}

@Composable
private fun ScreenToggle(label: String, checked: Boolean, tag: String, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().testTag(tag).toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked, onCheckedChange = null)
    }
}
