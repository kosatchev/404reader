package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.SiteServer
import app.reader404.library.BookmarkStore
import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryBookmark
import app.reader404.library.ReadingBookmark
import app.reader404.reader.BookmarkNavigationState
import app.reader404.reader.ReaderPosition
import app.reader404.storage.DocRef

import android.webkit.WebView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.util.function.Consumer
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Captures UI positions; bookmark data and neighbour queries live outside the Activity. */
internal class BookmarkController(@JvmField val app: MainActivity) {
    @JvmRecord
    data class Section(val title: String, val detail: String, val depth: Int, val open: Runnable)

    private var captureEpoch = 0
    private var observer: Job? = null
    private var capturedSource: ReadingBookmark? = null
    @JvmField var pendingSource: ReadingBookmark? = null
    @JvmField var dialog: BookmarkNavigationDialog? = null

    fun attach() {
        observer?.cancel()
        observer =
            app.lifecycleScope.launch {
                app.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    app.libraryState.bookmarkNavigation.changes.collect { renderChanged() }
                }
            }
    }

    fun modeKey(ref: DocRef) = "bookmark_navigation_" + SiteServer.treeHost(ref.id())

    fun mode() = app.current?.let { app.prefs.getBoolean(modeKey(it), false) } == true

    fun mode(enabled: Boolean) {
        val current = app.current ?: return
        app.prefs.edit().putBoolean(modeKey(current), enabled).apply()
        changed()
    }

    fun sequence(ref: DocRef): Int =
        (app.readerSession as? BookReaderSession)?.book?.chapters?.indexOf(ref.chmPath)
            ?: ref.pdfPage

    fun type(): String =
        if (app.standalone || app.sourceOpen) "code"
        else BookmarkStore.kind(requireNotNull(app.current))

    fun capture(completed: Consumer<ReadingBookmark>) {
        if (!app.ready) return
        app.savePosition()
        val ref = app.current?.copy() ?: return
        if (app.readerSession !is ZimReaderSession) ref.fragment = ""
        val source = app.standalone || app.sourceOpen
        val kind = type()
        if (source && (app.code == null || !app.sourceReady)) {
            app.toast(R.string.bookmark_capture_error)
            return
        }
        val identity = ref.id()
        val chapter = ref.chmPath
        val token = ++captureEpoch
        val documentEpoch = app.loadEpoch
        val session = app.readerSession
        val web =
            if (source) app.code
            else if (session is BookReaderSession || session is WebReaderSession) app.page else null
        fun position(text: String = "", line: Int = 0) =
            ReadingBookmark(
                "",
                ref,
                text,
                detail(ref, kind, line),
                kind,
                source,
                line,
                sequence(ref),
                0,
            )
        if (web == null || !web.settings.javaScriptEnabled) {
            completed.accept(position())
            return
        }
        val script = if (!source && session is BookReaderSession && session.scrollMode)
            "window.ReaderScroll?ReaderScroll.capture():null"
            else CAPTURE.replace("READER_SOURCE", source.toString())
        web.evaluateJavascript(script) { raw ->
            val current = app.current
            if (
                token != captureEpoch ||
                    documentEpoch != app.loadEpoch ||
                    session !== app.readerSession ||
                    current == null ||
                    current.id() != identity ||
                    current.chmPath != chapter ||
                    !app.ready
            )
                return@evaluateJavascript
            try {
                val decoded = JSONTokener(raw).nextValue()
                val data = decoded as? JSONObject ?: JSONObject(decoded.toString())
                if (!source) {
                    if (!ReaderPosition.apply(raw, ref)) throw JSONException("position")
                    if (session is BookReaderSession && session.scrollMode) {
                        val path = data.getString("path")
                        if (path !in session.book.chapters || !session.applyCapturedPosition(raw))
                            throw JSONException("chapter")
                        ref.chmPath = path
                        ref.x = 0f
                        ref.y = 0f
                    } else ReaderPosition.apply(raw, current)
                    app.libraryState.persist(current)
                }
                val line = data.optInt("line", 0)
                if (source && line < 1) throw JSONException("line")
                val captured = position(data.optString("text"), line)
                if (source) capturedSource = captured
                completed.accept(captured)
            } catch (_: Exception) {
                app.toast(R.string.bookmark_capture_error)
            }
        }
    }

    fun detail(ref: DocRef, kind: String, line: Int): String =
        when {
            kind == "page" -> app.getString(R.string.reading_screen, ref.pdfPage + 1) +
                if (ref.pageHalf == 0) "" else " · " + app.s(if (ref.pageHalf == 1) R.string.spread_left else R.string.spread_right)
            line > 0 -> app.getString(R.string.bookmark_line, line)
            kind == "media" -> ref.name
            app.readerSession is ZimReaderSession ->
                (app.page?.title?.take(512)?.takeIf { it.isNotBlank() } ?: ref.chmPath) +
                    " · " + Math.round(ref.bookProgress * 100) + "%"
            else ->
                ((app.readerSession as? BookReaderSession)?.book?.label(ref.chmPath) ?: ref.name) +
                    " · " +
                    Math.round(ref.bookProgress * 100) +
                    "%"
        }

    fun add(finished: Runnable?) = capture { position ->
        val mark = position.copy(title = position.title.ifBlank { position.detail })
        app.lifecycleScope.launch {
            app.libraryState.library.addBookmark(
                LibraryBookmark.capture(mark),
                app.libraryState.reading?.location(DocumentSnapshot.capture(mark.ref)),
            )
            app.toast(R.string.bookmark_saved)
            changed()
            finished?.run()
        }
    }

    fun remove(mark: ReadingBookmark, finished: Runnable?) {
        app.confirm(app.s(R.string.remove_bookmark), mark.title, R.string.delete) {
            app.lifecycleScope.launch {
                app.libraryState.library.removeBookmark(mark.id)
                changed()
                finished?.run()
            }
        }
    }

    fun changed() = renderChanged()

    fun sourceMoved() {
        if (mode() && (app.sourceOpen || app.standalone) && app.sourceReady)
            capture { position ->
                observe(position)
                renderChanged()
            }
        else renderChanged()
    }

    private fun renderChanged() {
        app.readerSession?.bookmarksChanged()
        app.updateHeader()
        if (app.sourceOpen || app.standalone) app.sourceLayout()
    }

    private fun observe(position: ReadingBookmark) {
        app.libraryState.bookmarkNavigation.observe(position, app.store.places.revision)
    }

    private fun position(): ReadingBookmark? {
        val ref = app.current?.copy() ?: return null
        val source = app.sourceOpen || app.standalone
        if (app.ready && !app.standalone) app.readerSession?.savePosition(ref)
        if (source) app.code?.let { if (it.scale > 0) ref.codeY = it.scrollY / it.scale }
        val captured = capturedSource
        val line =
            if (
                source &&
                    captured?.ref?.id() == ref.id() &&
                    captured.ref.chmPath == ref.chmPath &&
                    abs(captured.ref.codeY - ref.codeY) < 12
            )
                captured.line
            else 0
        return ReadingBookmark("", ref, "", "", type(), source, line, sequence(ref), 0)
    }

    private fun navigation(): BookmarkNavigationState? {
        if (!mode()) return null
        val position = position() ?: return null
        observe(position)
        return app.libraryState.bookmarkNavigation.current()
    }

    fun canStep(direction: Int): Boolean =
        navigation()?.let { if (direction < 0) it.previous != null else it.next != null } == true

    fun neighbor(direction: Int): ReadingBookmark? =
        navigation()?.let { if (direction < 0) it.previous else it.next }?.restore()

    fun step(direction: Int): Boolean {
        if (!mode()) return false
        capture { position ->
            val epoch = app.loadEpoch
            val session = app.readerSession
            app.lifecycleScope.launch {
                val state =
                    app.libraryState.library.bookmarkNavigation(LibraryBookmark.capture(position))
                if (
                    epoch != app.loadEpoch ||
                        app.readerSession !== session ||
                        app.current?.id() != position.ref.id() ||
                        app.current?.chmPath != position.ref.chmPath
                )
                    return@launch
                (if (direction < 0) state.previous else state.next)?.let { restore(it.restore()) }
            }
        }
        return true
    }

    fun open(mark: ReadingBookmark) {
        if (app.current != null && app.ready && app.screen == "home") capture { restore(mark) }
        else restore(mark)
    }

    fun restore(mark: ReadingBookmark) {
        app.savePosition()
        val ref = mark.ref.copy()
        app.prefs.edit().putBoolean(modeKey(ref), true).apply()
        pendingSource = if (mark.source) mark else null
        if (mark.source) capturedSource = mark
        val same = app.current?.id() == ref.id()
        if (same) {
            app.showScreen("home")
            if (!mark.source && !app.standalone && app.sourceOpen) app.closeSource()
            if (mark.source) {
                app.sourceOpen = true
                app.expanded = !app.standalone
            }
        }
        if (same && app.standalone && app.sourceReady && app.code != null && mark.source) {
            app.current?.codeY = ref.codeY
            sourceReady(requireNotNull(app.code))
            changed()
            return
        }
        if (same && app.readerSession?.openBookmark(mark) == true) {
            if (mark.source) app.restoreSourceBookmark()
            app.sourceLayout()
            changed()
            return
        }
        app.sourceOpen = mark.source
        app.expanded = mark.source && !app.standalone
        app.open(ref, true, false, true)
    }

    fun sourceReady(view: WebView) {
        if (view !== app.code || !app.sourceReady) return
        val mark = pendingSource ?: return
        val ref = app.current ?: return
        if (mark.ref.id() != ref.id()) return
        pendingSource = null
        if (!sameSourceLocation(mark.ref, ref) || mark.line < 1) return
        view.evaluateJavascript(lineScript(mark.line)) { result ->
            if (view === app.code && result == "false") app.toast(R.string.bookmark_missing)
        }
    }

    private fun sameSourceLocation(saved: DocRef, current: DocRef): Boolean =
        saved.id() == current.id() && saved.chmPath == current.chmPath &&
            (BookmarkStore.kind(saved) != "page" ||
                saved.pdfPage == current.pdfPage && saved.pageHalf == current.pageHalf)

    fun sourceLocationChanged(ref: DocRef) {
        pendingSource?.let {
            if (it.ref.id() == ref.id() && !sameSourceLocation(it.ref, ref)) pendingSource = null
        }
        capturedSource?.let { if (!sameSourceLocation(it.ref, ref)) capturedSource = null }
    }

    fun documentOpening(ref: DocRef) {
        pendingSource?.let { if (!sameSourceLocation(it.ref, ref)) pendingSource = null }
    }

    fun sourceClosed() {
        pendingSource = null
        capturedSource = null
    }

    fun label(normal: String): String {
        if (!mode()) return normal
        val state = navigation()
        val mark = state?.current
        return app.s(R.string.bookmarks) +
            if (mark == null) " · $normal" else " ${state.rank} / ${state.total} · ${mark.title}"
    }

    fun dismissDialog() {
        dialog?.dismiss()
        dialog = null
    }

    fun show(selected: Boolean) {
        val ref = app.current ?: return
        if (!app.ready) return
        val session = app.readerSession
        if (session != null)
            BookmarkNavigationDialog(this, session.sections(), session.sectionTitle(), selected)
                .show()
        else if (app.standalone && app.code != null) {
            val lines = app.sourceText.split(Regex("\\r\\n|\\r|\\n"))
            val sections =
                object : AbstractList<Section>() {
                    override val size = minOf(20000, lines.size)

                    override fun get(index: Int) =
                        Section(
                            app.getString(R.string.bookmark_line, index + 1),
                            lines[index].trim().take(100),
                            0,
                        ) {
                            app.code?.evaluateJavascript(lineScript(index + 1), null)
                        }
                }
            BookmarkNavigationDialog(this, sections, R.string.bookmark_lines, selected).show()
        }
    }

    companion object {
        const val CAPTURE =
            "(function(){var p=JSON.parse(" +
                ReaderPosition.CAPTURE +
                ");var " +
                "lines=READER_SOURCE?document.querySelectorAll('.line,.md-line'):[],n=0,e=!READER_SOURCE&&/^[0-9]{1,8}$/.test(p.anchor||'')?document.querySelector('[data-reader-anchor=\"'+p.anchor+'\"]'):null;for(var" +
                " i=0;i<lines.length;i++)if(lines[i].getBoundingClientRect().bottom>1){n=i+1;e=lines[i];break}if(!e){var" +
                " a=document.querySelectorAll('[data-reader-anchor]');for(var j=0;j<a.length;j++)" +
                "if(a[j].getBoundingClientRect().bottom>12){e=a[j];break}}p.line=n;p.text=p.text||(e?e.textContent.trim().slice(0,120):document.title);return" +
                " JSON.stringify(p)})()"

        @JvmStatic
        fun lineScript(line: Int): String {
            require(line > 0) { "line" }
            return "(function(){var e=document.querySelectorAll('.line,.md-line')[${line - 1}];if(!e)return" +
                " false;window.scrollTo(0,Math.ceil(window.scrollY+e.getBoundingClientRect().top));return true})()"
        }
    }
}
