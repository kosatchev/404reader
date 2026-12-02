package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.reader.PageZoom
import app.reader404.reader.ZoomSettings

import android.content.Context

internal object ZoomSettingsUi {
    @JvmStatic
    fun pages(context: Context) {
        val prefs = PageZoom.preferences(context)
        val initial = PageZoom.configured(prefs)
        ReaderDialogHost.show(context) { dismiss ->
            PageStepsDialog(
                initial,
                onSave = {
                    prefs
                        .edit()
                        .putString(PageZoom.CYCLE, it.joinToString(",") { mode -> mode.id })
                        .apply()
                },
                onDismiss = dismiss,
            )
        }
    }

    @JvmStatic
    fun text(context: Context) {
        val prefs = PageZoom.preferences(context)
        val initial = TextZoomOptions(ZoomSettings.min(prefs), ZoomSettings.max(prefs), ZoomSettings.textSteps(prefs).toList())
        ReaderDialogHost.show(context) { dismiss ->
            TextZoomDialog(
                initial,
                onSave = {
                    prefs
                        .edit()
                        .putInt(ZoomSettings.TEXT_MIN, it.minimum)
                        .putInt(ZoomSettings.TEXT_MAX, it.maximum)
                        .putString(ZoomSettings.TEXT_CYCLE, it.steps.joinToString(","))
                        .apply()
                    refresh(context)
                },
                onDismiss = dismiss,
            )
        }
    }

    @JvmStatic
    fun refresh(context: Context) {
        val app = context as? MainActivity ?: return
        when (val session = app.readerSession) {
            is BookReaderSession -> session.textZoom.refresh()
            is WebReaderSession -> session.textZoom.refresh()
        }
    }

}
