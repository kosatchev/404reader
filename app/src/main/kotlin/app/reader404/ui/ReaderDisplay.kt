package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R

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
        if (value) app.dismissKeyboard()
        app.updateHeader()
        app.sourceLayout()
        refresh()
        if (value) app.readerSession?.let { hint(it.positionLabel()) }
    }

    fun refresh() {
        val enabled = active()
        overlay = overlay.copy(showExit = enabled && app.prefs.getBoolean(EXIT_FAB, true),
            progress = if (enabled) app.readerSession?.documentProgress() else null)
        if (!enabled) {
            app.main.removeCallbacks(clearHint)
            overlay = overlay.copy(captionVisible = false)
            lastHint = ""
        }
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

    fun hint(text: String?) {
        updateProgress()
        if (!active() || text.isNullOrEmpty() || text == lastHint) return
        lastHint = text
        overlay = overlay.copy(caption = text, captionVisible = true)
        app.main.removeCallbacks(clearHint)
        app.main.postDelayed(clearHint, 1800)
    }

    fun updateProgress() {
        overlay = overlay.copy(progress = if (active()) app.readerSession?.documentProgress() else null)
    }

    companion object {
        const val EXIT_FAB = "reader_fullscreen_exit_fab"
    }
}
