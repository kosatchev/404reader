package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.reader.PageZoom
import app.reader404.reader.ZoomSettings
import app.reader404.reader.PageLayouts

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
        val initial = ZoomSettings.textSteps(prefs).toList()
        ReaderDialogHost.show(context) { dismiss ->
            TextZoomDialog(
                initial,
                onSave = {
                    prefs
                        .edit()
                        .putString(ZoomSettings.TEXT_CYCLE, it.joinToString(","))
                        .apply()
                    refresh(context)
                },
                onDismiss = dismiss,
            )
        }
    }

    fun layouts(context: Context) {
        val prefs = PageZoom.preferences(context)
        ReaderDialogHost.show(context) { dismiss ->
            PageLayoutsDialog(PageLayouts.selected(prefs), {
                prefs.edit().putString(PageLayouts.KEY, PageLayouts.options.filter(it::contains).joinToString(",")).apply()
                val choices = PageLayouts.columns(prefs)
                if (choices.isNotEmpty() && PageLayouts.initialColumns(prefs) !in choices)
                    PageLayouts.rememberColumns(prefs, choices.first())
                val app = context as? MainActivity
                when (val session = app?.readerSession) {
                    is PdfReaderSession -> {
                        session.canvas.columns(PageLayouts.initialColumns(prefs))
                    }
                    is ImageReaderSession -> {
                        session.canvas.columns = PageLayouts.initialColumns(prefs)
                        session.canvas.dataChanged()
                    }
                }
            }, dismiss)
        }
    }

    @JvmStatic
    fun refresh(context: Context) {
        val app = context as? MainActivity ?: return
        when (val session = app.readerSession) {
            is BookReaderSession -> session.textZoom.refresh()
            is WebReaderSession -> session.textZoom.refresh()
            is ZimReaderSession -> session.refreshZoom()
        }
    }

}
