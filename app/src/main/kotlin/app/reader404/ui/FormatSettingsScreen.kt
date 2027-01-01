package app.reader404.ui

import app.reader404.reader.WebAccess
import app.reader404.reader.SpreadSettings
import app.reader404.reader.ContentRotation
import app.reader404.reader.ExternalOpening
import app.reader404.reader.DocumentButtons

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.ChmTextCodec
import app.reader404.formats.OcrProfile
import app.reader404.formats.PdfReadMode
import app.reader404.media.ImageSettings
import app.reader404.reader.PageZoom
import app.reader404.reader.ZoomSettings
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

internal data class FormatSettingsSnapshot(
    val textMode: Int, val textSize: Int, val pdfMode: Int, val imageMode: Int,
    val preload: Int, val ocr: Int, val stillTime: Int, val animationTime: Int,
    val toggles: List<SettingToggle>, val pdfScale: String?, val imageScale: String?,
    val encoding: String?, val chmLayout: String?,
    val documentSpread: Int, val imageSpread: Int,
    val buttonMasks: Map<DocumentButtons.Group, Int> = emptyMap(),
    val collapsed: Set<DocumentButtons.Group> = emptySet(),
) {
    companion object {
        fun read(app: MainActivity): FormatSettingsSnapshot {
            val prefs = app.prefs
            val reader = app.readerSession
            val book = (reader as? BookReaderSession)?.takeIf { app.ready }
            val name = app.current?.label().orEmpty()
            val encoding = book?.takeIf(ViewerSettingsUi::canChangeEncoding)?.let {
                val value = prefs.getString(ViewerSettingsUi.encodingKey(it), it.book.forcedEncoding)
                val label = ViewerSettingsUi.encodingLabels(app)[ChmTextCodec.OPTIONS.indexOf(value).coerceAtLeast(0)]
                app.getString(R.string.format_document_value, name, label)
            }
            val layout = book?.takeIf { it.book.format == "chm" }?.let {
                val label = when (ChmLayoutUi.mode(app, it.book)) {
                    "fit" -> R.string.chm_layout_fit
                    "original" -> R.string.chm_layout_original
                    else -> R.string.chm_layout_adapt
                }
                app.getString(R.string.format_document_value, name, app.s(label))
            }
            fun scale(mode: String, factor: Float, grid: Boolean, columns: Int): String = app.getString(R.string.format_document_value,
                name, if (grid) app.getString(R.string.zoom_thumbnail_columns, columns)
                else PageZoom.Mode.from(mode)?.let { app.s(it.label) } ?: "${(factor * 100).toInt()}%")
            return FormatSettingsSnapshot(
                if (prefs.getBoolean("book_scroll", false)) R.string.book_scroll
                else if (prefs.getBoolean("book_paged", false)) R.string.book_paged else R.string.book_continuous,
                ZoomSettings.textValue(prefs),
                PdfReadMode.from(prefs.getString("pdf_read_mode", "continuous")).label,
                PdfReadMode.from(prefs.getString("image_read_mode", "continuous")).label,
                ImageSettings.preload(prefs), OcrProfile.selected(prefs).label,
                ImageSettings.displayTime(prefs, false).toInt(), ImageSettings.displayTime(prefs, true).toInt(),
                toggles(prefs),
                (reader as? PdfReaderSession)?.takeIf { app.ready }?.let { scale(it.canvas.zoomMode, it.canvas.zoom, it.canvas.overview(), it.canvas.thumbnailColumns) },
                (reader as? ImageReaderSession)?.takeIf { app.ready }?.let { scale(it.canvas.zoomMode, it.canvas.zoom, it.canvas.grid(), it.canvas.columns) },
                encoding, layout,
                SpreadSettings.defaults(prefs, SpreadSettings.DOCUMENTS).method.label,
                SpreadSettings.defaults(prefs, SpreadSettings.IMAGES).method.label,
                DocumentButtons.Group.entries.associateWith { DocumentButtons.read(prefs, it) },
                DocumentButtons.Group.entries.filterTo(HashSet()) { prefs.getBoolean(it.collapsedKey, false) },
            )
        }

        private fun toggles(prefs: SharedPreferences): List<SettingToggle> {
            fun toggle(title: Int, key: String, default: Boolean = false, reload: Boolean = false) =
                SettingToggle(title, key, prefs.getBoolean(key, default), reload)
            return listOf(
                toggle(R.string.pdf_crop_margins, "pdf_crop_margins"),
                toggle(R.string.pdf_crop_margins, "image_crop_margins"),
                toggle(R.string.content_auto_rotate, ContentRotation.DOCUMENTS),
                toggle(R.string.content_auto_rotate, ContentRotation.IMAGES),
                toggle(R.string.content_auto_rotate, ContentRotation.MEDIA),
                *ExternalOpening.keys.map { toggle(R.string.external_open_fullscreen, it) }.toTypedArray(),
                toggle(R.string.javascript, "javascript", true, reload = true),
                toggle(R.string.network, WebAccess.INTERNET, reload = true),
                toggle(R.string.local_network, WebAccess.LOCAL, reload = true),
                toggle(R.string.video_autoplay, ImageSettings.AUTO_VIDEO),
                toggle(R.string.animation_autoplay, ImageSettings.AUTO_ANIMATION, true),
                toggle(R.string.media_loop, ImageSettings.LOOP), toggle(R.string.media_continue, ImageSettings.CONTINUE),
            )
        }
    }
}

@Composable
internal fun FormatSettingsContent(state: FormatSettingsSnapshot,
    onToggle: (SettingToggle, Boolean) -> Unit, onAction: (SettingsAction) -> Unit,
    onButtons: (DocumentButtons.Group) -> Unit = {},
    onExpand: (DocumentButtons.Group, Boolean) -> Unit = { _, _ -> }) {
    val context = LocalContext.current
    fun toggle(key: String): SettingToggle = state.toggles.first { it.key == key }
    LazyColumn(Modifier.fillMaxSize().testTag("format-settings"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item("text") {
            FormatGroup(DocumentButtons.Group.TEXT, state, onButtons, onExpand) {
                val opening = toggle(ExternalOpening.TEXT)
                SettingSwitch(opening) { onToggle(opening, it) }
                SettingAction(R.string.book_read_mode, stringResource(state.textMode), help = R.string.setting_help_text_mode) { onAction(SettingsAction.TEXT_MODE) }
                SettingAction(R.string.chm_text_size, "${state.textSize}%") { onAction(SettingsAction.TEXT_SIZE) }
                SettingAction(R.string.book_typography) { onAction(SettingsAction.TYPOGRAPHY) }
                SettingAction(R.string.chm_encoding, state.encoding.orEmpty(),
                    enabled = state.encoding != null, help = R.string.setting_help_encoding) { onAction(SettingsAction.ENCODING) }
            }
        }
        item("pdf") {
            FormatGroup(DocumentButtons.Group.DOCUMENTS, state, onButtons, onExpand) {
                val opening = toggle(ExternalOpening.DOCUMENTS)
                SettingSwitch(opening) { onToggle(opening, it) }
                val rotate = toggle(ContentRotation.DOCUMENTS)
                SettingSwitch(rotate) { onToggle(rotate, it) }
                SettingAction(R.string.spread_pages, stringResource(state.documentSpread), help = R.string.spread_help) { onAction(SettingsAction.SPREAD_DOCUMENTS) }
                SettingAction(R.string.book_read_mode, stringResource(state.pdfMode)) { onAction(SettingsAction.PDF_MODE) }
                val crop = toggle("pdf_crop_margins")
                SettingSwitch(crop) { onToggle(crop, it) }
                SettingAction(R.string.zoom_menu, state.pdfScale.orEmpty(),
                    enabled = state.pdfScale != null, help = if (state.pdfScale == null) R.string.format_open_pdf else 0) { onAction(SettingsAction.PDF_SCALE) }
                SettingAction(R.string.ocr_quality, stringResource(state.ocr), help = R.string.ocr_quality_desc) { onAction(SettingsAction.OCR_QUALITY) }
                SettingAction(R.string.ocr_clear) { onAction(SettingsAction.CLEAR_OCR) }
            }
        }
        item("images") {
            FormatGroup(DocumentButtons.Group.IMAGES, state, onButtons, onExpand) {
                val opening = toggle(ExternalOpening.IMAGES)
                SettingSwitch(opening) { onToggle(opening, it) }
                val rotate = toggle(ContentRotation.IMAGES)
                SettingSwitch(rotate) { onToggle(rotate, it) }
                SettingAction(R.string.spread_pages, stringResource(state.imageSpread), help = R.string.spread_help) { onAction(SettingsAction.SPREAD_IMAGES) }
                SettingAction(R.string.book_read_mode, stringResource(state.imageMode)) { onAction(SettingsAction.IMAGE_MODE) }
                val crop = toggle("image_crop_margins")
                SettingSwitch(crop) { onToggle(crop, it) }
                SettingAction(R.string.zoom_menu, state.imageScale.orEmpty(),
                    enabled = state.imageScale != null, help = if (state.imageScale == null) R.string.format_open_images else 0) { onAction(SettingsAction.IMAGE_SCALE) }
                SettingAction(R.string.image_preload,
                    if (state.preload == 0) stringResource(R.string.image_preload_none)
                    else stringResource(R.string.image_preload_screens, state.preload)) { onAction(SettingsAction.PRELOAD) }
            }
        }
        item("media") {
            FormatGroup(DocumentButtons.Group.MEDIA, state, onButtons, onExpand) {
                val opening = toggle(ExternalOpening.MEDIA)
                SettingSwitch(opening) { onToggle(opening, it) }
                for (key in listOf(ContentRotation.MEDIA, ImageSettings.AUTO_VIDEO, ImageSettings.AUTO_ANIMATION, ImageSettings.LOOP, ImageSettings.CONTINUE)) {
                    val option = toggle(key)
                    SettingSwitch(option) { onToggle(option, it) }
                }
                SettingAction(R.string.media_still_time, mediaTimeLabel(context, state.stillTime), help = R.string.media_time_hint) { onAction(SettingsAction.STILL_TIME) }
                SettingAction(R.string.media_animation_time, mediaTimeLabel(context, state.animationTime), help = R.string.media_time_hint) { onAction(SettingsAction.ANIMATION_TIME) }
            }
        }
        item("web") {
            FormatGroup(DocumentButtons.Group.WEB, state, onButtons, onExpand) {
                val opening = toggle(ExternalOpening.WEB)
                SettingSwitch(opening) { onToggle(opening, it) }
                for (key in listOf("javascript", WebAccess.INTERNET, WebAccess.LOCAL)) {
                    val option = toggle(key)
                    SettingSwitch(option) { onToggle(option, it) }
                }
                SettingAction(R.string.chm_layout, state.chmLayout.orEmpty(),
                    enabled = state.chmLayout != null, help = R.string.setting_help_chm_layout) { onAction(SettingsAction.CHM_LAYOUT) }
            }
        }
    }
}

@Composable
private fun FormatGroup(group: DocumentButtons.Group, state: FormatSettingsSnapshot,
    onButtons: (DocumentButtons.Group) -> Unit, onExpand: (DocumentButtons.Group, Boolean) -> Unit,
    content: @Composable ColumnScope.() -> Unit) {
    SettingsGroup(group.label, expanded = group !in state.collapsed,
        onExpandedChange = { onExpand(group, it) }) {
        val mask = state.buttonMasks[group] ?: group.defaultMask
        val count = group.actions.count { mask and it.bit != 0 }
        SettingAction(R.string.document_panel_buttons,
            if (count == 0) stringResource(R.string.document_panel_all_menu)
            else androidx.compose.ui.res.pluralStringResource(R.plurals.document_panel_count, count, count)) { onButtons(group) }
        content()
    }
}

internal object FormatSettingsUi {
    fun scale(app: MainActivity, images: Boolean) {
        val reader = app.readerSession
        if (images && reader is ImageReaderSession) PageZoomCommands.choose(app, true,
            reader.canvas.mode == PdfReadMode.CONTINUOUS,
            { reader.canvas.zoomTo(it); app.settingsRevision++ },
            { reader.canvas.thumbnails(it); app.settingsRevision++ })
        else if (!images && reader is PdfReaderSession) PageZoomCommands.choose(app, reader.canvas.rasterUnits,
            reader.canvas.readMode == PdfReadMode.CONTINUOUS,
            { reader.canvas.zoomTo(it); app.settingsRevision++ },
            { reader.canvas.thumbnails(it); app.settingsRevision++ })
    }
}
