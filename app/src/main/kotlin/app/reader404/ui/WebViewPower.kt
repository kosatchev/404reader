package app.reader404.ui

import android.webkit.WebView
import java.util.WeakHashMap

/** WebView timers are process-wide: pause them only when every visible reader is idle. */
internal class WebViewPower {
    private val states = WeakHashMap<WebView, Boolean>()
    private val idleViews = java.util.Collections.newSetFromMap(WeakHashMap<WebView, Boolean>())
    private val work = WeakHashMap<WebView, Int>()
    /** A short, explicitly owned render job also needs the process-wide WebView clock. */
    fun work(view: WebView): AutoCloseable {
        work[view] = (work[view] ?: 0) + 1
        reconcile()
        var released = false
        return AutoCloseable {
            if (!released) {
                released = true
                val count = (work[view] ?: 1) - 1
                if (count > 0) work[view] = count else work.remove(view)
                reconcile()
            }
        }
    }
    fun wake(view: WebView) { if (idleViews.remove(view)) reconcile() }
    fun idle(view: WebView, value: Boolean) {
        if (value) idleViews.add(view) else idleViews.remove(view)
        reconcile()
    }
    fun forget(view: WebView) {
        idleViews.remove(view)
        val tracked = states.remove(view) != null
        val rendering = work.remove(view) != null
        if (tracked || rendering) Clock.update(this, retiring = view)
    }
    private fun reconcile() {
        Clock.update(this)
    }

    /** Visibility is window-local; the native clock is shared by every window in this process. */
    private object Clock {
        private val owners = WeakHashMap<WebViewPower, Unit>()
        private var running: Boolean? = null

        fun update(owner: WebViewPower, retiring: WebView? = null) {
            if (owner.states.isEmpty() && owner.work.isEmpty()) owners.remove(owner)
            else owners[owner] = Unit
            val participants = owners.keys.toList()
            val host = participants.firstNotNullOfOrNull {
                it.states.keys.firstOrNull() ?: it.work.keys.firstOrNull()
            }
            if (host == null) {
                // pauseTimers outlives the WebView that requested it. Release the
                // last pause while its owner is alive, before another view loads.
                if (running == false) retiring?.resumeTimers()
                running = null
                return
            }
            val needed = participants.any { power -> power.work.isNotEmpty() ||
                power.states.any { (view, visible) -> visible && view !in power.idleViews } }
            if (running != needed) {
                if (needed) host.resumeTimers() else host.pauseTimers()
                running = needed
            }
        }
    }

    fun update(views: List<WebView>, active: Set<WebView>) {
        val live = views.distinct()
        states.keys.retainAll(live.toSet())
        if (live.isEmpty() && work.isEmpty()) {
            reconcile()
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
