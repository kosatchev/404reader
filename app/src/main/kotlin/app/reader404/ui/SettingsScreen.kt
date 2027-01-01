package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.media.ImageSettings
import app.reader404.reader.ReadingTheme
import app.reader404.reader.ReadingHintOptions
import app.reader404.reader.NavigationMode
import app.reader404.storage.DeviceStorage
import app.reader404.library.ReaderDataLocation
import app.reader404.library.ListCoverMode
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

internal data class SettingToggle(
    val title: Int, val key: String, val enabled: Boolean, val reload: Boolean,
)

internal data class SettingsSnapshot(val theme: Int, val readingTheme: Int, val deviceAccess: Boolean, val toggles: List<SettingToggle>,
    val dataLocation: ReaderDataLocation = ReaderDataLocation.FOLDERS, val hintEnabled: Boolean = false,
    val navigationMode: NavigationMode = NavigationMode.NORMAL,
    val listCoverMode: ListCoverMode = ListCoverMode.SMALL) {
    companion object {
        fun read(prefs: SharedPreferences, deviceAccess: Boolean) = SettingsSnapshot(
            prefs.getInt("theme", 0), ReadingTheme.selected(prefs).label, deviceAccess, listOf(
                SettingToggle(R.string.autohide, "autohide", prefs.getBoolean("autohide", false), false),
                SettingToggle(R.string.fullscreen_exit_button,
                    ReaderDisplay.EXIT_FAB, prefs.getBoolean(ReaderDisplay.EXIT_FAB, true), false),
            ),ReaderDataLocation.selected(prefs),prefs.getBoolean(ReadingHintOptions.ENABLED, false),
            NavigationMode.selected(prefs), ListCoverMode.selected(prefs))
    }
}

internal enum class SettingsAction {
    FORMATS, PAGE_ZOOM, TEXT_ZOOM, TYPOGRAPHY, PINCH_LAYOUTS, READING_THEME, DEVICE_ACCESS,
    OCR_QUALITY, CLEAR_OCR, CLEAR_PROGRESS, LICENSES, STILL_TIME, ANIMATION_TIME, PRELOAD,
    TEXT_MODE, PDF_MODE, IMAGE_MODE, TEXT_SIZE, PDF_SCALE, IMAGE_SCALE, ENCODING, CHM_LAYOUT,
    RATE, HELP, FEEDBACK, FULLSCREEN_HINT,
    SPREAD_DOCUMENTS, SPREAD_IMAGES, PORTABLE_FOLDER, DATA_LOCATION, NAVIGATION, LIST_COVERS,
}

@Composable
internal fun SettingsContent(
    state: SettingsSnapshot, about: String, onTheme: (Int) -> Unit,
    onToggle: (SettingToggle, Boolean) -> Unit, onAction: (SettingsAction) -> Unit,
) {
    var choosing by remember { mutableStateOf(false) }
    val themes = listOf(R.string.system, R.string.light, R.string.dark).map { stringResource(it) }
    if (choosing) ReaderChoiceDialog(stringResource(R.string.theme), themes, state.theme.coerceIn(0, 2),
        { choosing = false; onTheme(it) }, { choosing = false })
    LazyColumn(Modifier.fillMaxSize().testTag("app-settings"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item("appearance") {
            SettingsGroup(R.string.appearance) {
                SettingAction(R.string.theme, themes[state.theme.coerceIn(0, 2)]) { choosing = true }
                SettingAction(R.string.reading_theme, stringResource(state.readingTheme),
                    help = R.string.setting_help_page_theme) { onAction(SettingsAction.READING_THEME) }
                SettingAction(R.string.format_settings, submenu = true) { onAction(SettingsAction.FORMATS) }
                SettingAction(R.string.navigation_mode, stringResource(state.navigationMode.label)) {
                    onAction(SettingsAction.NAVIGATION)
                }
            }
        }
        item("zoom") { ZoomSettingsGroup(onAction) }
        item("viewing") {
            SettingsGroup(R.string.viewing) {
                SettingAction(R.string.list_covers, stringResource(state.listCoverMode.label)) { onAction(SettingsAction.LIST_COVERS) }
                state.toggles.forEach { toggle -> SettingSwitch(toggle) { onToggle(toggle, it) } }
                SettingAction(R.string.fullscreen_hint, stringResource(
                    if (state.hintEnabled) R.string.hint_on else R.string.hint_off)) {
                    onAction(SettingsAction.FULLSCREEN_HINT)
                }
            }
        }
        item("files") {
            SettingsGroup(R.string.files_section) {
                SettingAction(R.string.reader_data_location,stringResource(if(state.dataLocation==ReaderDataLocation.INTERNAL)
                    R.string.reader_data_internal else R.string.reader_data_folders),help=R.string.reader_data_location_help) {
                    onAction(SettingsAction.DATA_LOCATION)
                }
                SettingAction(R.string.portable_folder,help=R.string.portable_folder_help) {onAction(SettingsAction.PORTABLE_FOLDER)}
                SettingAction(R.string.device_access, stringResource(
                    if (state.deviceAccess) R.string.device_access_on else R.string.device_access_off),
                    help = R.string.setting_help_device_access) {
                    onAction(SettingsAction.DEVICE_ACCESS)
                }
            }
        }
        item("progress") {
            SettingsGroup(R.string.reading_progress) {
                SettingAction(R.string.reset_all_progress) { onAction(SettingsAction.CLEAR_PROGRESS) }
            }
        }
        item("about") {
            SettingsGroup(R.string.about) {
                Text(about, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
                SettingAction(R.string.rate_app) { onAction(SettingsAction.RATE) }
                SettingAction(R.string.pdf_licenses) { onAction(SettingsAction.LICENSES) }
                SettingAction(R.string.help, submenu = true) { onAction(SettingsAction.HELP) }
                SettingAction(R.string.feedback) { onAction(SettingsAction.FEEDBACK) }
            }
        }
    }
}

@Composable
internal fun ZoomSettingsGroup(onAction: (SettingsAction) -> Unit) {
    SettingsGroup(R.string.zoom_menu) {
        SettingAction(R.string.zoom_text_settings, help = R.string.setting_help_text_steps) { onAction(SettingsAction.TEXT_ZOOM) }
        SettingAction(R.string.zoom_page_settings, help = R.string.setting_help_page_steps) { onAction(SettingsAction.PAGE_ZOOM) }
        SettingAction(R.string.zoom_pinch_settings, help = R.string.setting_help_pinch) { onAction(SettingsAction.PINCH_LAYOUTS) }
    }
}

@Composable
internal fun SettingsGroup(title: Int, expanded: Boolean = true,
    onExpandedChange: ((Boolean) -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.testTag("settings-group:$title"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onExpandedChange == null)
            Text(stringResource(title), Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
        else {
            val description = stringResource(if (expanded) R.string.format_group_expanded else R.string.format_group_collapsed)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("format-group-toggle:$title")
                .semantics { stateDescription = description }
                .clickable(role = Role.Button) { onExpandedChange(!expanded) }.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(title), Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                ReaderGlyph("chevron-right", modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = if (expanded) 90f else 0f })
            }
        }
        if (expanded)
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
internal fun SettingAction(title: Int, subtitle: String = "", submenu: Boolean = false,
    enabled: Boolean = true, help: Int = 0, action: () -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .38f)
    CompositionLocalProvider(LocalContentColor provides ink) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("setting:$title")
            .clickable(enabled = enabled, onClick = action).padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ReaderGlyph(settingGlyph(title))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
                if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                    color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else ink)
            }
            if (help != 0) SettingHelpButton(title, help)
            if (submenu) ReaderGlyph("chevron-right",
                modifier = Modifier.size(20.dp).testTag("setting-chevron:$title"))
        }
    }
}

@Composable
internal fun SettingSwitch(toggle: SettingToggle, changed: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().testTag("setting-toggle:${toggle.key}")
        .toggleable(toggle.enabled, role = Role.Switch, onValueChange = changed)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        ReaderGlyph(settingGlyph(toggle.title))
        Spacer(Modifier.width(12.dp))
        Text(stringResource(toggle.title), Modifier.weight(1f).padding(end = 12.dp),
            style = MaterialTheme.typography.bodyLarge)
        when (toggle.title) {
            R.string.network -> SettingHelpButton(toggle.title, R.string.network_desc)
            R.string.local_network -> SettingHelpButton(toggle.title, R.string.local_network_desc)
        }
        Switch(checked = toggle.enabled, onCheckedChange = null)
    }
}

@Composable
internal fun SettingHelpButton(title: Int, help: Int) {
    var visible by remember { mutableStateOf(false) }
    IconButton(onClick = { visible = true }, modifier = Modifier.testTag("setting-help:$help")) {
        ReaderGlyph("info", stringResource(R.string.setting_help, stringResource(title)), Modifier.size(20.dp))
    }
    if (visible) AlertDialog(onDismissRequest = { visible = false }, title = { Text(stringResource(title)) },
        text = { Text(stringResource(help), Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = { visible = false }) { Text(stringResource(android.R.string.ok)) } })
}

internal val viewGlyphs = mapOf(
    R.string.book_read_mode to "chapters", R.string.spread_pages to "chapters",
    R.string.pdf_crop_margins to "crop", R.string.zoom_menu to "search",
    R.string.fullscreen_exit_button to "fullscreen-exit",
    R.string.content_auto_rotate to "rotate", R.string.reading_theme to "theme",
    R.string.chm_encoding to "text", R.string.chm_text_size to "text",
    R.string.zoom_text_settings to "text", R.string.chm_layout to "layout",
    R.string.media_loop to "repeat", R.string.media_continue to "play-next",
)

internal fun settingGlyph(title: Int): String = viewGlyphs[title] ?: when (title) {
    R.string.list_covers -> "image"
    R.string.theme -> "theme"
    R.string.navigation_mode -> "chapters"
    R.string.document_panel_buttons -> "document-tools"
    R.string.book_typography -> "text"
    R.string.zoom_page_settings, R.string.zoom_pinch_settings, R.string.image_preload -> "image"
    R.string.external_open_fullscreen -> "fullscreen"
    R.string.ocr_quality -> "scan"
    R.string.ocr_clear -> "trash"
    R.string.video_autoplay, R.string.animation_autoplay -> "play"
    R.string.media_still_time, R.string.media_animation_time -> "timer"
    R.string.javascript -> "code"
    R.string.network, R.string.local_network -> "globe"
    R.string.autohide -> "fullscreen"
    R.string.reader_data_location, R.string.portable_folder -> "folder"
    R.string.format_settings -> "document-tools"
    R.string.device_access -> "phone"
    R.string.reset_all_progress -> "bookmark"
    R.string.pdf_licenses, R.string.help, R.string.fullscreen_hint -> "info"
    R.string.rate_app -> "thumb-up"
    R.string.feedback -> "feedback"
    R.string.screen_controls -> "brightness"
    else -> "settings"
}

internal object SettingsUi {
    private fun mediaTime(app: MainActivity, animated: Boolean) {
        val values = intArrayOf(500, 1000, 2000, 3000, 5000, 10000, 30000, 60000)
        ReaderChoices.show(app, if (animated) R.string.media_animation_time else R.string.media_still_time,
            values.map { mediaTimeLabel(app, it) }.toTypedArray(),
            values.indexOf(ImageSettings.displayTime(app.prefs, animated).toInt())) {
            app.prefs.edit().putInt(if (animated) ImageSettings.ANIMATION_TIME else ImageSettings.STILL_TIME, values[it]).apply()
        }
    }

    @Composable
    fun Content(app: MainActivity) {
        var revision by remember { mutableIntStateOf(0) }
        DisposableEffect(app.prefs) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
            app.prefs.registerOnSharedPreferenceChangeListener(listener)
            onDispose { app.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        val toggle: (SettingToggle, Boolean) -> Unit = { option, enabled ->
            app.setBooleanPreference(option.key, enabled, option.reload)
            if (option.key == ReaderDisplay.EXIT_FAB) app.display.refresh()
            ViewerSettingsUi.preferenceChanged(app, option.key)
        }
        val action: (SettingsAction) -> Unit = { perform(app, it) }
        val holder = rememberSaveableStateHolder()
        holder.SaveableStateProvider(app.formatSettings) {
        if (app.formatSettings) {
            val state = remember(revision, app.settingsRevision, app.readerSession) { FormatSettingsSnapshot.read(app) }
            FormatSettingsContent(state, toggle, action,
                { DocumentButtonsUi.show(app, it) },
                { group, expanded -> app.prefs.edit().putBoolean(group.collapsedKey, !expanded).apply() })
        } else {
            val state = remember(revision) { SettingsSnapshot.read(app.prefs, DeviceStorage.granted(app)) }
            SettingsContent(state, app.aboutText(), { theme ->
                if (theme != app.prefs.getInt("theme", 0)) {
                    app.savePosition(); app.prefs.edit().putInt("theme", theme).apply(); app.applyTheme()
                }
            }, toggle, action)
        }
        }
    }

    private fun perform(app: MainActivity, action: SettingsAction) {
        when (action) {
            SettingsAction.LIST_COVERS -> ReaderChoices.show(app, R.string.list_covers,
                ListCoverMode.entries.map { app.s(it.label) }.toTypedArray(),
                ListCoverMode.selected(app.prefs).ordinal) { selected ->
                app.prefs.edit().putString(ListCoverMode.KEY, ListCoverMode.entries[selected].id).apply()
            }
            SettingsAction.NAVIGATION -> ReaderChoices.show(app, R.string.navigation_mode,
                NavigationMode.entries.map { app.s(it.label) }.toTypedArray(),
                NavigationMode.selected(app.prefs).ordinal) { selected ->
                app.prefs.edit().putString(NavigationMode.KEY, NavigationMode.entries[selected].id).apply()
                app.updateHeader()
            }
            SettingsAction.FORMATS -> app.openFormatSettings()
            SettingsAction.PAGE_ZOOM -> ZoomSettingsUi.pages(app)
            SettingsAction.TEXT_ZOOM -> ZoomSettingsUi.text(app)
            SettingsAction.TYPOGRAPHY -> ViewerSettingsUi.typography(app)
            SettingsAction.PINCH_LAYOUTS -> ZoomSettingsUi.layouts(app)
            SettingsAction.READING_THEME -> ReadingThemeUi.choose(app)
            SettingsAction.DEVICE_ACCESS -> DeviceStorageUi.request(app)
            SettingsAction.OCR_QUALITY -> app.ocrQualityDialog()
            SettingsAction.CLEAR_OCR -> app.confirm(app.s(R.string.ocr_clear), app.s(R.string.ocr_clear_question), R.string.clear, app::clearOcrCache)
            SettingsAction.CLEAR_PROGRESS -> app.confirmResetProgress(true)
            SettingsAction.LICENSES -> app.showLicenses()
            SettingsAction.FULLSCREEN_HINT -> ReaderHintSettingsUi.show(app)
            SettingsAction.SPREAD_DOCUMENTS -> SpreadUi.chooseDefault(app, false)
            SettingsAction.SPREAD_IMAGES -> SpreadUi.chooseDefault(app, true)
            SettingsAction.PORTABLE_FOLDER -> PortableFolderUi.show(app)
            SettingsAction.DATA_LOCATION -> ReaderChoices.show(app,R.string.reader_data_location,
                listOf(R.string.reader_data_folders,R.string.reader_data_internal).map(app::s).toTypedArray(),
                ReaderDataLocation.selected(app.prefs).ordinal) { selected ->
                app.lifecycleScope.launch {
                    try {app.libraryState.library.setReaderDataLocation(ReaderDataLocation.entries[selected])}
                    catch(_:Exception) {app.toast(R.string.portable_error)}
                }
            }
            SettingsAction.RATE -> AppSupport.rate(app)
            SettingsAction.HELP -> app.openAux("help")
            SettingsAction.FEEDBACK -> AppSupport.feedback(app)
            SettingsAction.STILL_TIME -> mediaTime(app, false)
            SettingsAction.ANIMATION_TIME -> mediaTime(app, true)
            SettingsAction.PRELOAD -> ReaderChoices.show(app, R.string.image_preload,
                (listOf(app.s(R.string.image_preload_none)) + (1..3).map { app.getString(R.string.image_preload_screens, it) }).toTypedArray(),
                ImageSettings.preload(app.prefs)) { app.prefs.edit().putInt(ImageSettings.PRELOAD, it).apply() }
            SettingsAction.TEXT_MODE -> ViewerSettingsUi.readingMode(app)
            SettingsAction.PDF_MODE -> ViewerSettingsUi.pageMode(app, false)
            SettingsAction.IMAGE_MODE -> ViewerSettingsUi.pageMode(app, true)
            SettingsAction.TEXT_SIZE -> ViewerSettingsUi.textSize(app)
            SettingsAction.PDF_SCALE -> FormatSettingsUi.scale(app, false)
            SettingsAction.IMAGE_SCALE -> FormatSettingsUi.scale(app, true)
            SettingsAction.ENCODING -> ViewerSettingsUi.encoding(app)
            SettingsAction.CHM_LAYOUT -> (app.readerSession as? BookReaderSession)?.takeIf { it.book.format == "chm" }?.let(ChmLayoutUi::choose)
        }
    }
}

internal fun mediaTimeLabel(context: android.content.Context, milliseconds: Int): String =
    context.getString(R.string.media_seconds, java.text.NumberFormat.getNumberInstance().format(milliseconds / 1000.0))
