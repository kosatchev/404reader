package app.reader404.ui

import app.reader404.R
import app.reader404.reader.PageZoom

import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.integerResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.min

@Composable
internal fun PageStepsDialog(
    initial: List<PageZoom.Mode>,
    onSave: (List<PageZoom.Mode>) -> Unit,
    onDismiss: () -> Unit,
) {
    val modes = remember(initial) { initial.toMutableStateList() }
    var adding by remember { mutableStateOf(false) }
    val height = min(360, LocalConfiguration.current.screenHeightDp / 2).dp
    val duration = integerResource(android.R.integer.config_shortAnimTime)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.zoom_page_settings)) },
        text = {
            Column {
                Text(stringResource(R.string.zoom_page_order_hint))
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = height)) {
                    itemsIndexed(modes, key = { _, mode -> mode.id }) { index, mode ->
                        val label = stringResource(mode.label)
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .animateItem(
                                    fadeInSpec = tween(duration),
                                    placementSpec = tween(duration),
                                    fadeOutSpec = tween(duration),
                                )
                                .testTag("zoom-step:" + mode.id),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                (index + 1).toString() + ". " + label,
                                Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            ZoomRowAction(
                                "↑",
                                stringResource(R.string.zoom_move_up, label),
                                "up:" + mode.id,
                                index > 0,
                            ) {
                                moveMode(modes, mode, -1)
                            }
                            ZoomRowAction(
                                "↓",
                                stringResource(R.string.zoom_move_down, label),
                                "down:" + mode.id,
                                index < modes.lastIndex,
                            ) {
                                moveMode(modes, mode, 1)
                            }
                            ZoomRowAction(
                                "×",
                                stringResource(R.string.zoom_remove_step, label),
                                "remove:" + mode.id,
                                modes.size > 1,
                            ) {
                                modes.remove(mode)
                            }
                        }
                    }
                }
                TextButton(
                    onClick = { adding = true },
                    enabled = modes.size < PageZoom.Mode.entries.size,
                    modifier = Modifier.testTag("zoom-add"),
                ) {
                    Text(stringResource(R.string.zoom_add_step))
                }
                TextButton(
                    onClick = {
                        modes.clear()
                        modes.addAll(
                            listOf(PageZoom.Mode.FIT, PageZoom.Mode.WIDTH, PageZoom.Mode.WIDTH_2)
                        )
                    }
                ) {
                    Text(stringResource(R.string.zoom_defaults))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(modes.toList())
                    onDismiss()
                }
            ) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
    if (adding) {
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(stringResource(R.string.zoom_add_step)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PageZoom.Mode.entries
                        .filter { it !in modes }
                        .forEach { mode ->
                            Text(
                                stringResource(mode.label),
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        modes.add(mode)
                                        adding = false
                                    }
                                    .padding(vertical = 16.dp),
                            )
                        }
                }
            },
            confirmButton = {
                TextButton(onClick = { adding = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

private fun moveMode(modes: MutableList<PageZoom.Mode>, mode: PageZoom.Mode, delta: Int) {
    val from = modes.indexOf(mode)
    val to = from + delta
    if (from < 0 || to !in modes.indices) return
    val other = modes[to]
    modes[to] = mode
    modes[from] = other
}

@Composable
private fun ZoomRowAction(
    glyph: String,
    label: String,
    tag: String,
    enabled: Boolean,
    action: () -> Unit,
) {
    IconButton(
        onClick = action,
        enabled = enabled,
        modifier = Modifier.size(48.dp).testTag(tag).semantics { contentDescription = label },
    ) {
        Text(glyph, Modifier.clearAndSetSemantics {})
    }
}

internal data class TextZoomOptions(val minimum: Int, val maximum: Int, val steps: List<Int>) {
    fun bounded(minimum: Int = this.minimum, maximum: Int = this.maximum): TextZoomOptions {
        val upper = maximum.coerceAtLeast(minimum)
        return TextZoomOptions(
            minimum,
            upper,
            steps
                .map { it.coerceIn(minimum, upper) }
                .distinct()
                .ifEmpty { listOf(100.coerceIn(minimum, upper)) },
        )
    }
}

@Composable
internal fun TextZoomDialog(
    initial: TextZoomOptions,
    onSave: (TextZoomOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    var options by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.zoom_text_settings)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                TextZoomLimit(
                    R.string.zoom_text_min,
                    "text-minimum",
                    options.minimum,
                    listOf(50, 75, 100, 125, 150, 200),
                ) {
                    options = options.bounded(minimum = it)
                }
                TextZoomLimit(
                    R.string.zoom_text_max,
                    "text-maximum",
                    options.maximum,
                    listOf(150, 200, 250, 300, 400).filter { it >= options.minimum },
                ) {
                    options = options.bounded(maximum = it)
                }
                Text(
                    stringResource(R.string.zoom_text_steps),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                )
                listOf(50, 75, 100, 125, 150, 175, 200, 250, 300, 400)
                    .filter { it in options.minimum..options.maximum }
                    .forEach { value ->
                        val checked = value in options.steps
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    checked,
                                    enabled = !checked || options.steps.size > 1,
                                    role = Role.Checkbox,
                                ) { enabled ->
                                    if (enabled) {
                                        options =
                                            options.copy(
                                                steps = (options.steps + value).distinct().sorted()
                                            )
                                    } else if (options.steps.size > 1) {
                                        options = options.copy(steps = options.steps - value)
                                    }
                                }
                                .testTag("text-step:" + value),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = null,
                                enabled = !checked || options.steps.size > 1,
                            )
                            Text("$value%", Modifier.padding(start = 8.dp))
                        }
                    }
                TextButton(
                    onClick = { options = TextZoomOptions(75, 250, listOf(100, 125, 150, 200)) }
                ) {
                    Text(stringResource(R.string.zoom_defaults))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(options)
                    onDismiss()
                }
            ) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun TextZoomLimit(
    title: Int,
    tag: String,
    current: Int,
    choices: List<Int>,
    selected: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(title), Modifier.weight(1f))
        Box {
            TextButton(onClick = { expanded = true }, modifier = Modifier.testTag(tag)) {
                Text("$current%")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                choices.forEach { value ->
                    DropdownMenuItem(
                        text = { Text("$value%") },
                        modifier = Modifier.testTag(tag + ":" + value),
                        onClick = {
                            expanded = false
                            selected(value)
                        },
                    )
                }
            }
        }
    }
}
