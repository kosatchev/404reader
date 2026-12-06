package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.ReadingHintOptions

import android.view.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Immersive presentation and session-owned reading hints, independent of autohide. */
internal class ReaderDisplay(private val app: MainActivity) {
    @JvmField var full = false
    @JvmField var applied = false
    private var overlay by mutableStateOf(ReaderOverlayState())
    private var lastHint = ""
    private val clearHint = Runnable { overlay = overlay.copy(captionVisible = false) }

    fun active(): Boolean = full && app.screen == "home" && app.current != null

    fun overlayState(): ReaderOverlayState = overlay

    fun set(value: Boolean) {
        if (value && app.current == null) return
        full = value
        app.panelsHidden = false
        if (value) {
            app.dismissKeyboard()
            if (active()) app.clearReaderTextSelection()
        }
        app.updateHeader()
        app.sourceLayout()
        refresh()
        if (value) hint()
    }

    fun refresh() {
        val enabled = active()
        val hints = ReadingHintOptions.read(app.prefs)
        overlay = overlay.copy(showExit = enabled && app.prefs.getBoolean(EXIT_FAB, true),
            progress = if (enabled) app.readerSession?.documentProgress() else null,
            captionOptions = hints)
        if (!enabled || !hints.enabled) hideHint()
        app.readerSession?.fullscreen(enabled)
        if (enabled != applied) systemBars()
    }

    fun systemBars() {
        val enabled = active()
        val controller =
            androidx.core.view.WindowInsetsControllerCompat(app.window, app.window.decorView)
        controller.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars = !app.dark
        controller.isAppearanceLightNavigationBars = !app.dark
        if (enabled) controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        else controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        applied = enabled
    }

    fun hint() {
        updateProgress()
        val options = ReadingHintOptions.read(app.prefs)
        if (!active() || !options.enabled) { hideHint(); return }
        val text = app.readerSession?.hintData()?.text(options.fields).orEmpty()
        if (text.isEmpty()) { hideHint(); return }
        if (text == lastHint && options == overlay.captionOptions) return
        lastHint = text
        overlay = overlay.copy(caption = text, captionVisible = true, captionOptions = options)
        app.main.removeCallbacks(clearHint)
        app.main.postDelayed(clearHint, options.durationMs.toLong())
    }

    private fun hideHint() {
        app.main.removeCallbacks(clearHint)
        overlay = overlay.copy(caption = "", captionVisible = false)
        lastHint = ""
    }

    fun updateProgress() {
        overlay = overlay.copy(progress = if (active()) app.readerSession?.documentProgress() else null)
    }

    companion object {
        const val EXIT_FAB = "reader_fullscreen_exit_fab"
    }
}
