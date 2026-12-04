package app.reader404.reader

import android.webkit.WebView
import org.json.JSONObject

/** Serial JS queries retain the source DOM and draw only visible accent highlights. */
internal class FindController @JvmOverloads constructor(
    @JvmField val view: WebView,
    @JvmField val result: TextSearch.Result,
    private val accent: Int = AppPalette.forMode(false).accent,
) : TextSearch {
    @JvmField var wanted = ""
    @JvmField var running = ""
    @JvmField var busy = false
    @JvmField var active = true
    private val script = view.context.assets.open("reader/find.js").bufferedReader().use { it.readText() }

    override fun query(text: String) {
        wanted = text
        result.update(0, 0, text.isNotEmpty())
        if (!busy) run()
    }

    private fun run() {
        if (!active) return
        running = wanted
        busy = true
        view.evaluateJavascript(script + ";ReaderTextFind.query(" + JSONObject.quote(running) + "," +
            JSONObject.quote(AppPalette.css(accent)) + ")") { value ->
            if (!active) return@evaluateJavascript
            busy = false
            if (wanted != running) { run(); return@evaluateJavascript }
            publish(value)
        }
    }

    private fun publish(value: String?) {
        val data = runCatching { JSONObject(value.orEmpty()) }.getOrNull()
        result.update(data?.optInt("current") ?: 0, data?.optInt("total") ?: 0, false)
    }

    override fun next(forward: Boolean) {
        if (!active || busy || wanted.isEmpty()) return
        val query = wanted
        view.evaluateJavascript("ReaderTextFind.next($forward)") {
            if (active && !busy && wanted == query) publish(it)
        }
    }

    override fun close() {
        active = false
        view.evaluateJavascript("if(window.ReaderTextFind)ReaderTextFind.clear()", null)
    }
}
