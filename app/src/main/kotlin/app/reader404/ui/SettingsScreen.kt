package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.OcrProfile
import app.reader404.media.ImageSettings
import app.reader404.reader.ReadingTheme
import app.reader404.storage.DeviceStorage

import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal data class SettingToggle(
    val title: Int,
    val description: Int,
    val key: String,
    val enabled: Boolean,
    val reload: Boolean,
)

internal data class SettingsSnapshot(
    val theme: Int,
    val readingTheme: Int,
    val preload: Int,
    val deviceAccess: Boolean,
    val ocr: Int,
    val toggles: List<SettingToggle>,
    val pdfColumns: Int,
    val imageColumns: Int,
) {
    companion object {
        fun read(prefs: SharedPreferences, deviceAccess: Boolean): SettingsSnapshot {
            val toggles =
                listOf("html", "chm", "ebooks", "office").map { group ->
                    val title =
                        when (group) {
                            "html" -> R.string.reading_override_html
                            "chm" -> R.string.reading_override_chm
                            "ebooks" -> R.string.reading_override_ebooks
                            else -> R.string.reading_override_office
                        }
                    SettingToggle(
                        title,
                        R.string.reading_override_desc,
                        ReadingTheme.key(group),
                        ReadingTheme.override(prefs, group),
                        true,
                    )
                } +
                    listOf(
                        SettingToggle(
                            R.string.javascript,
                            R.string.javascript_desc,
                            "javascript",
                            prefs.getBoolean("javascript", true),
                            true,
                        ),
                        SettingToggle(
                            R.string.network,
                            R.string.network_desc,
                            "network",
                            prefs.getBoolean("network", false),
                            true,
                        ),
                        SettingToggle(
                            R.string.autohide,
                            R.string.autohide_desc,
                            "autohide",
                            prefs.getBoolean("autohide", false),
                            false,
                        ),
                        SettingToggle(
                            R.string.fullscreen_exit_button,
                            R.string.fullscreen_exit_button_desc,
                            ReaderDisplay.EXIT_FAB,
                            prefs.getBoolean(ReaderDisplay.EXIT_FAB, true),
                            false,
                        ),
                        SettingToggle(
                            R.string.video_autoplay,
                            R.string.video_autoplay_desc,
                            ImageSettings.AUTO_VIDEO,
                            prefs.getBoolean(ImageSettings.AUTO_VIDEO, false),
                            false,
                        ),
                        SettingToggle(
                            R.string.animation_autoplay,
                            R.string.animation_autoplay_desc,
                            ImageSettings.AUTO_ANIMATION,
                            prefs.getBoolean(ImageSettings.AUTO_ANIMATION, true),
                            false,
                        ),
                    )
            return SettingsSnapshot(
                prefs.getInt("theme", 0),
                ReadingTheme.selected(prefs).label,
                ImageSettings.preload(prefs),
                deviceAccess,
                OcrProfile.selected(prefs).label,
                toggles,
                prefs.getInt("pdf_thumbnail_columns", 3).coerceIn(2, 6),
                prefs.getInt("image_thumbnail_columns", 3).coerceIn(2, 6),
            )
        }
    }
}

internal enum class SettingsAction {
    PAGE_ZOOM,
    TEXT_ZOOM,
    TYPOGRAPHY,
    PDF_COLUMNS,
    IMAGE_COLUMNS,
    READING_THEME,
    DEVICE_ACCESS,
    OCR_QUALITY,
    CLEAR_OCR,
    CLEAR_PROGRESS,
    LICENSES,
}

@Composable
internal fun SettingsContent(
    state: SettingsSnapshot,
    about: String,
    onTheme: (Int) -> Unit,
    onPreload: (Int) -> Unit,
    onToggle: (SettingToggle, Boolean) -> Unit,
    onAction: (SettingsAction) -> Unit,
) {
    var choosing by remember { mutableStateOf("") }
    val themeNames =
        listOf(
            stringResource(R.string.system),
            stringResource(R.string.light),
            stringResource(R.string.dark),
        )
    if (choosing.isNotEmpty()) {
        val themes = choosing == "theme"
        val choices =
            if (themes) themeNames
            else
                listOf(stringResource(R.string.image_preload_none)) +
                    (1..3).map { stringResource(R.string.image_preload_screens, it) }
        AlertDialog(
            onDismissRequest = { choosing = "" },
            title = {
                Text(stringResource(if (themes) R.string.theme else R.string.image_preload))
            },
            text = {
                Column {
                    choices.forEachIndexed { index, name ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    choosing = ""
                                    if (themes) onTheme(index) else onPreload(index)
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = index == if (themes) state.theme else state.preload,
                                onClick = null,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(name)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { choosing = "" }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item("zoom") { SettingSection(R.string.zoom_menu) }
        item("page-zoom") {
            SettingAction(R.string.zoom_page_settings) { onAction(SettingsAction.PAGE_ZOOM) }
        }
        item("text-zoom") {
            SettingAction(R.string.zoom_text_settings) { onAction(SettingsAction.TEXT_ZOOM) }
        }
        item("thumbnails") { SettingSection(R.string.thumbnail_settings) }
        item("pdf-columns") {
            SettingAction(R.string.pdf_thumbnail_settings, state.pdfColumns.toString()) {
                onAction(SettingsAction.PDF_COLUMNS)
            }
        }
        item("image-columns") {
            SettingAction(R.string.image_thumbnail_settings, state.imageColumns.toString()) {
                onAction(SettingsAction.IMAGE_COLUMNS)
            }
        }
        item("appearance") { SettingSection(R.string.appearance) }
        item("theme") {
            SettingAction(R.string.theme, themeNames.getOrElse(state.theme) { themeNames[0] }) {
                choosing = "theme"
            }
        }
        item("reading-theme") {
            SettingAction(R.string.reading_theme, stringResource(state.readingTheme)) {
                onAction(SettingsAction.READING_THEME)
            }
        }
        item("reading-theme-description") { SettingDescription(R.string.reading_theme_desc) }
        item("typography") {
            SettingAction(R.string.book_typography) { onAction(SettingsAction.TYPOGRAPHY) }
        }
        item("overrides") { SettingSection(R.string.reading_override_section) }
        state.toggles.take(4).forEach { toggle ->
            item(toggle.key) { SettingSwitch(toggle) { onToggle(toggle, it) } }
        }
        item("viewing") { SettingSection(R.string.viewing) }
        state.toggles.drop(4).take(4).forEach { toggle ->
            item(toggle.key) { SettingSwitch(toggle) { onToggle(toggle, it) } }
        }
        item("images") { SettingSection(R.string.images_section) }
        state.toggles.takeLast(2).forEach { toggle ->
            item(toggle.key) { SettingSwitch(toggle) { onToggle(toggle, it) } }
        }
        item("preload") {
            SettingAction(
                R.string.image_preload,
                if (state.preload == 0) stringResource(R.string.image_preload_none)
                else stringResource(R.string.image_preload_screens, state.preload),
            ) {
                choosing = "preload"
            }
        }
        item("preload-description") { SettingDescription(R.string.image_preload_desc) }
        item("files") { SettingSection(R.string.files_section) }
        item("access") {
            SettingAction(
                R.string.device_access,
                stringResource(
                    if (state.deviceAccess) R.string.device_access_on
                    else R.string.device_access_off
                ),
            ) {
                onAction(SettingsAction.DEVICE_ACCESS)
            }
        }
        item("ocr") { SettingSection(R.string.ocr_section) }
        item("ocr-quality") {
            SettingAction(R.string.ocr_quality, stringResource(state.ocr)) {
                onAction(SettingsAction.OCR_QUALITY)
            }
        }
        item("ocr-description") { SettingDescription(R.string.ocr_quality_desc) }
        item("ocr-clear") {
            SettingAction(R.string.ocr_clear) { onAction(SettingsAction.CLEAR_OCR) }
        }
        item("progress") { SettingSection(R.string.reading_progress) }
        item("progress-clear") {
            SettingAction(R.string.reset_all_progress) { onAction(SettingsAction.CLEAR_PROGRESS) }
        }
        item("about-section") { SettingSection(R.string.about) }
        item("about") { Text(about, style = MaterialTheme.typography.bodyLarge) }
        item("licenses") {
            SettingAction(R.string.pdf_licenses) { onAction(SettingsAction.LICENSES) }
        }
    }
}

@Composable
private fun SettingSection(title: Int) {
    Text(
        stringResource(title),
        Modifier.padding(top = 16.dp),
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun SettingDescription(description: Int) {
    Text(
        stringResource(description),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun SettingAction(title: Int, subtitle: String = "", action: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .heightIn(min = if (subtitle.isEmpty()) 56.dp else 72.dp)
            .clickable(onClick = action)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            stringResource(title),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (subtitle.isNotEmpty())
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
    }
}

@Composable
private fun SettingSwitch(toggle: SettingToggle, changed: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(toggle.enabled, role = Role.Switch, onValueChange = changed)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(stringResource(toggle.title), style = MaterialTheme.typography.bodyLarge)
            SettingDescription(toggle.description)
        }
        Switch(checked = toggle.enabled, onCheckedChange = null)
    }
}

internal object SettingsUi {
    @Composable
    fun Content(app: MainActivity) {

        var revision by remember { mutableIntStateOf(0) }
        DisposableEffect(app.prefs) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                revision++
            }
            app.prefs.registerOnSharedPreferenceChangeListener(listener)
            onDispose { app.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        val state =
            remember(revision) {
                SettingsSnapshot.read(app.prefs, DeviceStorage.granted(app))
            }
        SettingsContent(
            state,
            app.aboutText(),
            onTheme = { theme ->
                if (theme != app.prefs.getInt("theme", 0)) {
                    app.savePosition()
                    app.prefs.edit().putInt("theme", theme).apply()
                    app.applyTheme()
                }
            },
            onPreload = {
                app.prefs.edit().putInt(ImageSettings.PRELOAD, it).apply()
            },
            onToggle = { toggle, enabled ->
                app.setBooleanPreference(toggle.key, enabled, toggle.reload)
                if (toggle.key == ReaderDisplay.EXIT_FAB) app.display.refresh()
                if (toggle.key == ImageSettings.AUTO_VIDEO || toggle.key == ImageSettings.AUTO_ANIMATION)
                    (app.readerSession as? ImageReaderSession)?.settingsChanged()
            },
            onAction = { action ->
                when (action) {
                    SettingsAction.PAGE_ZOOM -> ZoomSettingsUi.pages(app)
                    SettingsAction.TEXT_ZOOM -> ZoomSettingsUi.text(app)
                    SettingsAction.TYPOGRAPHY -> ViewerSettingsUi.typography(app)
                    SettingsAction.PDF_COLUMNS -> ViewerSettingsUi.columns(app, true)
                    SettingsAction.IMAGE_COLUMNS -> ViewerSettingsUi.columns(app, false)
                    SettingsAction.READING_THEME -> ReadingThemeUi.choose(app)
                    SettingsAction.DEVICE_ACCESS -> DeviceStorageUi.request(app)
                    SettingsAction.OCR_QUALITY -> app.ocrQualityDialog()
                    SettingsAction.CLEAR_OCR ->
                        app.confirm(
                            app.s(R.string.ocr_clear),
                            app.s(R.string.ocr_clear_question),
                            R.string.clear,
                            app::clearOcrCache,
                        )
                    SettingsAction.CLEAR_PROGRESS -> app.confirmResetProgress(true)
                    SettingsAction.LICENSES -> app.showLicenses()
                }
            },
        )
    }
}
