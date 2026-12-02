package app.reader404.reader

import android.webkit.WebView

/** Serialize asynchronous searches so stale results cannot update the counter. */
internal class FindController(
    @JvmField val view: WebView,
    @JvmField val result: TextSearch.Result,
) : WebView.FindListener, TextSearch {
    @JvmField var wanted = ""
    @JvmField var running = ""
    @JvmField var busy = false
    @JvmField var active = true

    init {
        view.setFindListener(this)
    }

    override fun query(text: String) {
        wanted = text
        if (text.isEmpty()) {
            view.clearMatches()
            result.update(0, 0, false)
        } else result.update(0, 0, true)
        if (!busy) run()
    }

    private fun run() {
        if (!active) return
        if (wanted.isEmpty()) {
            view.clearMatches()
            return
        }
        running = wanted
        busy = true
        view.findAllAsync(running)
    }

    override fun onFindResultReceived(index: Int, total: Int, done: Boolean) {
        if (!active) return
        if (done) {
            busy = false
            if (running != wanted) {
                run()
                return
            }
            result.update(if (total == 0) 0 else index + 1, total, false)
        }
    }

    override fun next(forward: Boolean) {
        if (active && !busy && wanted.isNotEmpty()) view.findNext(forward)
    }

    override fun close() {
        active = false
        view.clearMatches()
        view.setFindListener(null)
    }
}
