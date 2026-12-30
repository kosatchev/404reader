package app.reader404.ui

import app.reader404.R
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
    private var selected: ChmSearchIndex.Occurrence? = null
    private var generation = 0
    private var queryGeneration = 0
    private var pending: ChmSearchIndex.Occurrence? = null
    private var render: Job? = null
    private var preflight: Job? = null
    private var preflightSteps = 0L
    private var reportedProblem = ""

    init {
        reader.searchModel.show(inline = true, path = if (wholeDocument) null else path)
        scope.launch {
            reader.searchModel.changes.collect { state ->
                if (!active || !state.inline || state.query != wanted) return@collect
                busy = wanted.isNotBlank() && (state.indexing || state.searching)
                if (state.indexing) reportedProblem = ""
                if (!state.indexing && !state.searching && app.resumed && app.screen == "home") {
                    val problem = when {
                        state.error -> app.s(R.string.chm_search_error)
                        state.index.limited -> app.s(R.string.chm_index_limit)
                        state.index.failed > 0 -> app.getString(R.string.book_search_incomplete, state.index.failed)
                        else -> ""
                    }
                    if (problem.isNotEmpty() && problem != reportedProblem) {
                        reportedProblem = problem
                        android.widget.Toast.makeText(app, problem, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                val changed = originalMatches !== state.matches || selected != state.selected
                originalMatches = state.matches
                matches = state.matches
                selected = state.selected
                val at = selected?.let(matches::indexOf) ?: -1
                result.update(at + 1, matches.size, busy)
                if (changed && at >= 0 && !busy) show()

            }
        }
    }

    override fun query(text: String) {
        if (!active) return
        generation++
        render?.cancel(); preflight?.cancel()
        if (wanted != text) preflightSteps = 0
        wanted = text
        matches = emptyList()
        originalMatches = null
        selected = null
        pending = null
        busy = text.isNotBlank()
        reader.view.evaluateJavascript(script + ";ReaderTextFind.clear();", null)
        val token = ++queryGeneration
        val chapter = app.current?.chmPath
        result.update(0, 0, text.isNotBlank())
        preflight = scope.launch {
            delay(125)
            val data = suspendCancellableCoroutine<JSONObject?> { continuation ->
                reader.view.evaluateJavascript(script + ";ReaderTextFind.count(" +
                    JSONObject.quote(chapter.orEmpty()) + "," + JSONObject.quote(text) + ")") { raw ->
                    if (continuation.isActive) continuation.resumeWith(Result.success(runCatching { JSONObject(raw) }.getOrNull()))
                }
            }
            if (!active || token != queryGeneration || wanted != text) return@launch
            val steps = preflightSteps
            preflightSteps = 0
            reader.searchModel.query(text, if (wholeDocument) null else path,
                if (data?.optBoolean("ready") == true) chapter else null, data?.optInt("total") ?: 0, steps)
        }
    }

    override fun next(forward: Boolean) {
        if (!active || wanted.isBlank()) return
        if (reader.searchModel.changes.value.query == wanted) reader.searchModel.step(forward)
        else preflightSteps += if (forward) 1L else -1L
    }

    private fun show() {
        if (!active || !reader.active()) return
        val match = selected?.takeIf { it in matches } ?: return
        generation++
        render?.cancel()
        pending = match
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
        val match = pending ?: return
        if (!app.ready || app.current?.chmPath != match.path) return
        render?.cancel()
        val token = generation
        render = scope.launch {
            // Scroll-mode chapter frames finish independently of their outer page.
            repeat(30) {
                if (!active || token != generation || !reader.active() || app.current?.chmPath != match.path)
                    return@launch
                val command = script + ";ReaderTextFind.show(" + JSONObject.quote(match.path) + "," +
                    JSONObject.quote(TextSearch.normalized(wanted)) + "," + match.ordinal + "," + JSONObject.quote(AppPalette.css(app.palette.accent)) + ");"
                val outcome = suspendCancellableCoroutine<JSONObject?> { continuation ->
                    reader.view.evaluateJavascript(command) {
                        if (continuation.isActive) continuation.resumeWith(Result.success(runCatching { JSONObject(it) }.getOrNull()))
                    }
                }
                if (outcome?.optBoolean("ready") == true) {
                    val total = outcome.optInt("total")
                    if (matches.count { it.path == match.path } != total) {
                        pending = null
                        reader.searchModel.reconcile(match.path, wanted, total)
                        return@launch
                    }
                    if (outcome.optBoolean("shown")) { pending = null; return@launch }
                }
                delay(100)
            }
        }
    }

    override fun close() {
        if (!active) return
        active = false
        generation++; queryGeneration++
        scope.cancel()
        reader.searchModel.dismiss()
        reader.view.evaluateJavascript(script + ";ReaderTextFind.clear();", null)
        matches = emptyList()
    }
}
