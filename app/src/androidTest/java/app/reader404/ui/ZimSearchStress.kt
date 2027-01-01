package app.reader404.ui

import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.ViewGroup
import android.view.Window
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ancestors
import app.reader404.AcceptanceRunner
import app.reader404.R
import app.reader404.formats.ZimDocument
import app.reader404.formats.zim.ZimSnippet
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/** Optional full-text workload for zim-stress. Only immutable search results survive a close. */
internal class ZimSearchStress(private val r: AcceptanceRunner, input: String) {
    private val queries = input.split('|').map(String::trim).also {
        require(it.size in 1..8 && it.distinct().size == it.size && it.none(String::isEmpty))
    }
    private val reference = mutableMapOf<String, ZimDocument.Matches>()
    private var interruptedQueries = 0
    private var interruptedPreviews = 0

    fun exercise(cycle: Int, zim: ZimDocument, origin: String, page: (String?) -> Unit) {
        val query = queries[(cycle - 1) % queries.size]
        val data = JSONObject().put("cycle", cycle).put("query", query)
        val index = JSONArray()
        runBlocking {
            withTimeout(60_000) {
                if (interrupt(zim, data, "search") { zim.searchArticles(query, true) }) interruptedQueries++
                for (text in queries) {
                    val before = zim.bytesRead
                    val start = now()
                    val matches = checkNotNull(zim.searchArticles(text, true))
                    index.put(JSONObject().put("us", now() - start).put("bytes", zim.bytesRead - before)
                        .put("query", text).put("hits", matches.items.size))
                    check(matches.items.size == 32) { "Choose a full-text query with 32 results: $text" }
                    check(reference.getOrPut(text) { matches } == matches) { "Result order changed for $text" }
                }
                val matches = reference.getValue(query)
                val hit = matches.items.last()
                if (interrupt(zim, data, "preview") {
                    zim.snippet(hit, query, matches.language)
                }) interruptedPreviews++
                val before = zim.bytesRead
                val start = now()
                val retry = zim.snippet(hit, query, matches.language)
                data.put("retryUs", now() - start).put("retryBytes", zim.bytesRead - before)
                check(retry != null && retry.highlights().isNotEmpty()) { "Expected a match in the last preview" }
            }
        }
        data.put("index", index)
        val roots = mutableListOf<ViewRootForTest>()
        lateinit var session: ZimReaderSession
        val before = zim.bytesRead
        val start = now()
        // Observe only roots created while this dialog opens. Leave other test hooks in place.
        val previous = ViewRootForTest.onViewCreatedCallback
        val search = try {
            r.ui {
                ViewRootForTest.onViewCreatedCallback = {
                    previous?.invoke(it)
                    roots.add(it)
                }
                session = r.a.readerSession as ZimReaderSession
                session.showTitles(query.dropLast(1), fullText = true)
                session.showTitles(query, fullText = true)
            }
            await { session.titleSearch?.takeIf { it.fullText && it.query == query && it.items.isNotEmpty() } }
        } finally {
            r.ui { ViewRootForTest.onViewCreatedCallback = previous }
        }
        data.put("titlesUs", now() - start).put("titlesBytes", zim.bytesRead - before)
        check(search.items == reference.getValue(query).items)
        val first = search.items.first()
        check(first.key != origin) { "Use a starting article different from the first search result" }
        val snippet = await { search.snippets[first.key] }
        data.put("firstUs", now() - start).put("firstBytes", zim.bytesRead - before)
        check(snippet.highlights().isNotEmpty())

        // Advance a page and require a new excerpt further down, then scroll back.
        lateinit var seen: Set<String>
        lateinit var root: ViewRootForTest
        r.ui {
            root = roots.single { it.view.isAttachedToWindow && it.results() != null }
            seen = search.snippets.keys.toSet()
            data.put("refreshHz", root.view.display.refreshRate.toDouble())
        }
        data.put("initialPreviews", seen.size)
        data.put("forward", scroll(root, 1))
        await { search.snippets.entries.firstOrNull { it.key !in seen && it.value != null }?.key }
        data.put("backward", scroll(root, -1))
        val previews = search.snippets.size
        check(previews in (seen.size + 1)..search.items.size)
        data.put("previews", previews).put("scrollEndBytes", zim.bytesRead - before)
            .put("pssKiB", Debug.getPss())
        val open = now()
        r.ui {
            check(session.titleSearch === search)
            session.chooseTitle(first)
        }
        page(first.key)
        data.put("articleUs", now() - open)
        val back = now()
        r.ui {
            check(session.titleSearch == null && session.canNavigate(-1))
            session.navigate(-1)
        }
        page(origin)
        data.put("backUs", now() - back)
        r.report.append("ZIM_SEARCH $data\n")
    }

    private fun now() = SystemClock.elapsedRealtimeNanos() / 1000

    private fun <T : Any> await(read: () -> T?): T = runBlocking {
        withTimeout(15_000) { checkNotNull(snapshotFlow(read).first { it != null }) }
    }

    /** Race the request only after the archive byte counter advances. Record fast completions separately. */
    private suspend fun interrupt(
        zim: ZimDocument, data: JSONObject, name: String, read: suspend () -> Unit,
    ): Boolean = coroutineScope {
        val before = zim.bytesRead
        val task = launch { read() }
        while (!task.isCompleted && zim.bytesRead - before < 16 * 1024) delay(1)
        val signal = zim.bytesRead
        val start = now()
        task.cancelAndJoin()
        data.put(name + "Cancel", JSONObject().put("us", now() - start).put("cancelled", task.isCancelled)
            .put("bytes", signal - before).put("extraBytes", zim.bytesRead - signal))
        task.isCancelled && signal > before
    }

    fun verifyInterruptions() {
        check(interruptedQueries > 0 && interruptedPreviews > 0) {
            "Expected to interrupt both searches ($interruptedQueries) and previews ($interruptedPreviews)"
        }
    }

    /** Same result keys, text and scroll distance. Keep archive reads outside the measured frames. */
    fun compareScroll(zim: ZimDocument) {
        val current = mutableStateOf<Pair<String, ZimTitleSearch>?>(null)
        val roots = mutableListOf<ViewRootForTest>()
        lateinit var host: ComposeView
        val previous = ViewRootForTest.onViewCreatedCallback
        r.ui {
            host = ComposeView(r.a)
            host.setContent {
                ReaderTheme(r.a.palette) {
                    current.value?.let { (mode, state) ->
                        key(mode, state.query) { ZimTitleDialog(state, { _, _ -> }, {}, { _, _ -> }, {}) }
                    }
                }
            }
            r.a.addContentView(host, ViewGroup.LayoutParams(1, 1))
        }
        try {
            val modes = listOf("pending", "plain", "highlighted")
            for ((i, query) in queries.withIndex()) {
                val matches = runBlocking { checkNotNull(zim.searchArticles(query, true)) }
                check(matches.items.size == 32)
                val previews = runBlocking {
                    matches.items.associate { it.key to zim.snippet(it, query, matches.language) }
                }
                check(previews.getValue(matches.items.first().key)?.highlights()?.isNotEmpty() == true)
                // Rotate and reverse to balance warm-up effects across six queries.
                val order = List(3) { modes[(i + it) % 3] }.let { if (i % 6 < 3) it else it.reversed() }
                for (mode in order) r.step("Scroll ZIM results with $mode previews for query ${i + 1}") {
                    val search = ZimTitleSearch(query, true, matches.items, R.string.zim_text_refine, matches.language)
                    if (mode != "pending") {
                        for ((path, snippet) in previews) {
                            search.snippets[path] = if (mode == "plain" && snippet != null)
                                ZimSnippet(snippet.text(), emptyList()) else snippet
                        }
                    }
                    r.ui {
                        roots.clear()
                        ViewRootForTest.onViewCreatedCallback = {
                            previous?.invoke(it)
                            roots.add(it)
                        }
                        current.value = mode to search
                    }
                    r.until { r.state { roots.any { it.results() != null } } }
                    Thread.sleep(400) // Let dialog and soft keyboard animations finish.
                    lateinit var root: ViewRootForTest
                    val data = JSONObject().put("query", query).put("mode", mode)
                    r.ui {
                        ViewRootForTest.onViewCreatedCallback = previous
                        root = roots.single { it.view.isAttachedToWindow && it.results() != null }
                        data.put("height", checkNotNull(root.results()).boundsInRoot.height.toInt())
                        data.put("refreshHz", root.view.display.refreshRate.toDouble())
                    }
                    val before = zim.bytesRead
                    data.put("forward", scroll(root, 1)).put("backward", scroll(root, -1))
                    check(zim.bytesRead == before) { "Unexpected archive read during controlled scroll" }
                    r.report.append("ZIM_SCROLL $data\n")
                }
            }
        } finally {
            r.ui {
                ViewRootForTest.onViewCreatedCallback = previous
                host.disposeComposition()
                (host.parent as? ViewGroup)?.removeView(host)
            }
        }
    }

    private fun ViewRootForTest.results(): SemanticsNode? {
        fun find(node: SemanticsNode): SemanticsNode? {
            if (node.config.getOrNull(SemanticsProperties.TestTag) == "zim-title-results") return node
            return node.children.firstNotNullOfOrNull(::find)
        }
        return find(semanticsOwner.unmergedRootSemanticsNode)
    }

    /** Measure frames on the actual results dialog, not the underlying WebView window. */
    private fun scroll(root: ViewRootForTest, direction: Int): JSONObject {
        val times = JSONArray()
        val layout = JSONArray()
        val draw = JSONArray()
        val delay = JSONArray()
        var dropped = 0
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, skipped ->
            times.put(metrics.getMetric(FrameMetrics.TOTAL_DURATION) / 1000)
            layout.put(metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) / 1000)
            draw.put(metrics.getMetric(FrameMetrics.DRAW_DURATION) / 1000)
            delay.put(metrics.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION) / 1000)
            dropped += skipped
        }
        lateinit var window: Window
        r.ui {
            window = root.view.ancestors.filterIsInstance<DialogWindowProvider>().first().window
            window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        }
        try {
            r.ui {
                val list = checkNotNull(root.results())
                val distance = list.boundsInRoot.height * direction
                check(list.config[SemanticsActions.ScrollBy].action?.invoke(0f, distance) == true)
            }
            Thread.sleep(500)
            r.until { r.state {
                val offset = checkNotNull(root.results()).config[SemanticsProperties.VerticalScrollAxisRange].value()
                if (direction > 0) offset > 0f else offset == 0f
            } }
        } finally {
            r.ui { window.removeOnFrameMetricsAvailableListener(listener) }
        }
        check(times.length() > 0) { "No dialog frame measurements" }
        return JSONObject().put("frameUs", times).put("droppedReports", dropped)
            .put("layoutUs", layout).put("drawUs", draw).put("delayUs", delay)
    }
}
