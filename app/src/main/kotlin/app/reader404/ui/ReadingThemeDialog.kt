package app.reader404.ui

import app.reader404.R
import app.reader404.reader.AppPalette
import app.reader404.reader.ReadingTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun ReadingThemeDialog(
    selected: ReadingTheme,
    chrome: AppPalette,
    onSelect: (ReadingTheme) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.reading_theme)) },
        text = {
            Column(
                Modifier.selectableGroup().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ReadingTheme.entries.forEach { theme ->
                    val palette = theme.palette(chrome)
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .background(Color(palette.background))
                            .selectable(
                                selected == theme,
                                role = Role.RadioButton,
                                onClick = { onSelect(theme) },
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selected == theme,
                            onClick = null,
                            colors =
                                RadioButtonDefaults.colors(
                                    selectedColor = Color(palette.accent),
                                    unselectedColor = Color(palette.muted),
                                ),
                        )
                        Text(
                            stringResource(theme.label),
                            Modifier.padding(start = 8.dp),
                            color = Color(palette.foreground),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}
