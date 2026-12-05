package app.reader404.ui

import android.webkit.WebView
import java.util.WeakHashMap

/** WebView timers are process-wide: pause them only when every visible reader is idle. */
internal class WebViewPower {
    private val states = WeakHashMap<WebView, Boolean>()
    private val idleViews = java.util.Collections.newSetFromMap(WeakHashMap<WebView, Boolean>())
    fun wake(view: WebView) { if (idleViews.remove(view)) reconcile() }
    fun idle(view: WebView, value: Boolean) {
        if (value) idleViews.add(view) else idleViews.remove(view)
        reconcile()
    }
    fun forget(view: WebView) {
        states.remove(view)
        idleViews.remove(view)
        if (states.isEmpty()) timersRunning = null else reconcile()
    }
    private fun reconcile() {
        val host = states.keys.firstOrNull() ?: return
        val running = states.any { (view, visible) -> visible && view !in idleViews }
        if (timersRunning != running) {
            if (running) host.resumeTimers() else host.pauseTimers()
            timersRunning = running
        }
    }
    private var timersRunning: Boolean? = null

    fun update(views: List<WebView>, active: Set<WebView>) {
        val live = views.distinct()
        states.keys.retainAll(live.toSet())
        if (live.isEmpty()) {
            timersRunning = null
            return
        }
        for (view in live) {
            val running = view in active
            if (states[view] != running) {
                states[view] = running
                if (running) {
                    idleViews.remove(view)
                    view.onResume()
                    (view as? EnergyWebView)?.visibilityChanged()
                } else view.onPause()
            }
        }
        reconcile()
    }
}
