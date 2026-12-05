package app.reader404.ui

import app.reader404.R
import app.reader404.reader.AppPalette
import app.reader404.reader.ReadingTheme
import app.reader404.reader.PageThemeScope

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.platform.testTag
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
    web: Boolean,
    documents: PageThemeScope,
    images: PageThemeScope,
    onSelect: (ReadingTheme, Boolean, PageThemeScope, PageThemeScope) -> Unit,
    onDismiss: () -> Unit,
) {
    var themeChoice by remember { mutableStateOf(selected) }
    var webChoice by remember { mutableStateOf(web) }
    var documentChoice by remember { mutableStateOf(documents) }
    var imageChoice by remember { mutableStateOf(images) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.reading_theme), Modifier.weight(1f))
                SettingHelpButton(R.string.reading_theme, R.string.setting_help_page_theme)
            }
        },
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
                                themeChoice == theme,
                                role = Role.RadioButton,
                                onClick = { themeChoice = theme },
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = themeChoice == theme,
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
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth().toggleable(webChoice, role = Role.Checkbox,
                    onValueChange = { webChoice = it }).testTag("theme-web"), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(webChoice, null)
                    Text(stringResource(R.string.page_theme_web))
                }
                ThemeScopeRow(R.string.page_theme_documents, "theme-documents", documentChoice) { documentChoice = it }
                ThemeScopeRow(R.string.page_theme_images, "theme-images", imageChoice) { imageChoice = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSelect(themeChoice, webChoice, documentChoice, imageChoice) }, Modifier.testTag("theme-save")) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemeScopeRow(title: Int, tag: String, selected: PageThemeScope, change: (PageThemeScope) -> Unit) {
    Text(stringResource(title), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        PageThemeScope.entries.forEachIndexed { index, scope ->
            SegmentedButton(selected = selected == scope, onClick = { change(scope) },
                shape = SegmentedButtonDefaults.itemShape(index, PageThemeScope.entries.size),
                modifier = Modifier.testTag("$tag:${scope.name}")) { Text(stringResource(scope.label)) }
        }
    }
}
