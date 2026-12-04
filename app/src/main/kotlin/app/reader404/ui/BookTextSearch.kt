package app.reader404.ui

import app.reader404.formats.ChmSearchIndex
import app.reader404.reader.AppPalette
import app.reader404.reader.TextSearch
import kotlinx.coroutines.*
import org.json.JSONObject

/** Inline navigation uses the document-owned index; the UI only selects and reveals a match. */
internal class BookTextSearch(
    val reader: BookReaderSession,
    private val result: TextSearch.Result,
    private val wholeDocument: Boolean,
) : TextSearch {
    private val app = reader.app
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var path = app.current?.chmPath
    private val script = app.assets.open("reader/find.js").bufferedReader().use { it.readText() }
    private var wanted = ""
    private var active = true
    private var busy = false
    private var matches: List<ChmSearchIndex.Occurrence> = emptyList()
    private var originalMatches: List<ChmSearchIndex.Occurrence>? = null
    private var selected = -1
    private var generation = 0
    private var pending = false
    private var render: Job? = null

    init {
        reader.searchModel.show(inline = true)
        scope.launch {
            reader.searchModel.changes.collect { state ->
                if (!active || !state.inline || state.query != wanted) return@collect
                busy = wanted.isNotBlank() && (state.indexing || state.searching)
                val changed = originalMatches !== state.matches
                if (changed) {
                    originalMatches = state.matches
                    matches = state.matches
                    selected = if (matches.isEmpty()) -1 else 0
                }
                result.update(selected + 1, matches.size, busy)
                if (changed && matches.isNotEmpty() && !busy) show()
            }
        }
    }

    override fun query(text: String) {
        if (!active) return
        generation++
        render?.cancel()
        wanted = text
        matches = emptyList()
        originalMatches = null
        selected = -1
        pending = false
        reader.view.evaluateJavascript(script + ";ReaderTextFind.clear();", null)
        reader.searchModel.query(text, if (wholeDocument) null else path)
    }

    override fun next(forward: Boolean) {
        if (!active || busy || matches.isEmpty()) return
        selected = (selected + if (forward) 1 else matches.size - 1) % matches.size
        result.update(selected + 1, matches.size, false)
        show()
    }

    private fun show() {
        if (!active || !reader.active()) return
        val match = matches.getOrNull(selected) ?: return
        pending = true
        if (app.current?.chmPath != match.path) {
            val destination = app.current?.copy() ?: return
            destination.chmPath = match.path
            destination.fragment = ""
            destination.x = 0f
            destination.y = 0f
            destination.codeY = 0f
            destination.bookAnchor = ""
            destination.bookOffset = 0f
            destination.bookProgress = 0f
            reader.load(destination, true, false, "", true)
        } else pageReady()
    }

    fun pageReady() {
        if (!active || !reader.active()) return
        if (!wholeDocument && path != app.current?.chmPath) {
            path = app.current?.chmPath
            query(wanted)
            return
        }
        val match = matches.getOrNull(selected) ?: return
        if (!active || !pending || !app.ready || app.current?.chmPath != match.path) return
        render?.cancel()
        val token = ++generation
        render = scope.launch {
            // Scroll-mode chapter frames finish independently of their outer page.
            repeat(30) {
                if (!active || token != generation || !reader.active() || app.current?.chmPath != match.path)
                    return@launch
                val command = script + ";ReaderTextFind.show(" + JSONObject.quote(match.path) + "," +
                    JSONObject.quote(wanted.trim().replace(Regex("\\s+"), " ")) + "," + match.ordinal + "," + JSONObject.quote(AppPalette.css(app.palette.accent)) + ");"
                val shown = suspendCancellableCoroutine<Boolean> { continuation ->
                    reader.view.evaluateJavascript(command) {
                        if (continuation.isActive) continuation.resumeWith(Result.success(it == "true"))
                    }
                }
                if (shown) { pending = false; return@launch }
                delay(100)
            }
        }
    }

    override fun close() {
        if (!active) return
        active = false
        generation++
        scope.cancel()
        reader.searchModel.dismiss()
        reader.view.evaluateJavascript(script + ";ReaderTextFind.clear();", null)
        matches = emptyList()
    }
}
