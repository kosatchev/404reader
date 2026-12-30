package app.reader404.ui

import app.reader404.reader.GesturePolicy

import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.WebView
import android.webkit.JsPromptResult
import android.provider.Settings
import android.animation.ValueAnimator
import app.reader404.reader.PageLayouts
import app.reader404.reader.ReaderPosition
import java.util.UUID
import app.reader404.storage.DocRef
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.math.abs

/** Real reflow pages in the existing WebView. There is no bitmap copy or idle polling. */
internal class TextPages(private val view: WebView, private val enabled: () -> Boolean,
    private val boundary: (Int) -> Unit, private val changed: () -> Unit) : AutoCloseable {
    private val source = view.context.assets.open("reader/pages.js").bufferedReader().use { it.readText() }
    private val continuous = view.context.assets.open("reader/continuous-pages.js").bufferedReader().use { it.readText() }
    private val previews = view.context.assets.open("reader/page-overview.js").bufferedReader().use { it.readText() }
    private val motion = ZoomTransition()
    private var bridge = ""
    private var positionJson: String? = null
    var overview = false; private set
    var columns = 3; private set
    private val velocity = GestureVelocity()
    private var generation = 0
    private var installed = false
    private var x = 0f
    private var y = 0f
    private enum class Axis { UNDECIDED, VERTICAL, HORIZONTAL, DISABLED }
    private enum class HitTest { PENDING, ALLOWED, BLOCKED }
    private var axis = Axis.DISABLED
    private var hitTest = HitTest.BLOCKED
    private var inputEpoch = 0
    private var touching = false
    private var claimed = false
    private var lastX = 0f
    private var lastY = 0f
    private var downTime = 0L
    private var lastTime = 0L
    private var motionEpoch = 0
    private var offset = 0f
    private var drawScheduled = false
    private val renderDrag = Runnable { drawScheduled = false; renderNow() }
    private var pinchScheduled = false
    private var pinchProgress = 0f
    private var pinchTarget = 0
    private val renderPinch = Runnable { pinchScheduled = false; renderPinchNow() }
    var page = 0; private set
    var count = 1; private set
    val active get() = installed && enabled()
    val available get() = installed
    val settling get() = motion.running()

    fun loading() {
        if (installed) view.evaluateJavascript("window.ReaderPages&&ReaderPages.cancelThumbnails()", null)
        resetPage()
    }

    private fun resetPage() {
        generation++; bridge = ""; positionJson = null; overview = false; installed = false
        cancelInput()
        abortMotion()
    }

    private fun cancelInput() {
        inputEpoch++
        touching = false
        claimed = false
        axis = Axis.DISABLED
        hitTest = HitTest.BLOCKED
        velocity.clear()
    }

    private fun abortMotion() {
        motionEpoch++
        motion.cancel()
        view.removeCallbacks(renderDrag)
        drawScheduled = false
        view.removeCallbacks(renderPinch)
        pinchScheduled = false
        offset = 0f
    }

    private fun accept(raw: String?) {
        try {
            val value = JSONTokener(raw).nextValue()
            val state = if (value is JSONObject) value else JSONObject(value.toString())
            count = state.optInt("count", 1).coerceIn(1, 1_000_000)
            page = state.optInt("page", 0).coerceIn(0, count - 1)
            if (state.has("overview")) overview = state.optBoolean("overview")
            if (state.has("columns")) columns = state.optInt("columns", 3).coerceIn(2, 5)
            state.optJSONObject("position")?.let { positionJson = it.toString() }
            changed()
        } catch (_: Exception) { /* A navigation may replace the JS context before its callback. */ }
    }

    fun ready(position: DocRef) {
        generation++
        cancelInput()
        abortMotion()
        installed = view.settings.javaScriptEnabled
        if (!installed) return
        if (enabled()) view.scrollTo(0, 0)
        columns = PageLayouts.initialColumns(app.reader404.reader.PageZoom.preferences(view.context))
        bridge = "reader-pages:" + UUID.randomUUID().toString()
        val restore = JSONObject().put("anchor", position.bookAnchor).put("offset", position.bookOffset)
            .put("ratio", position.bookProgress).put("fragment", position.fragment).put("path", position.chmPath)
        val notify = "ReaderPages.onState=function(){prompt(" + JSONObject.quote(bridge) + ",JSON.stringify(Object.assign(ReaderPages.state(),{position:ReaderPages.capture()})))};"
        val overview = if (position.pageZoomMode == "grid") ";ReaderPages.thumbnails($columns,false)" else ""
        view.evaluateJavascript((if (enabled()) source else continuous) + ";ReaderPages.initialColumns=$columns;" + previews + ";" + notify + displayConfiguration() +
            (if (enabled() || position.pageZoomMode == "grid") ";ReaderPages.restore($restore)" else "") + overview, null)
    }

    fun prompt(web: WebView, message: String, data: String, result: JsPromptResult): Boolean {
        if (!message.startsWith("reader-pages:")) return false
        if (web !== view || !available || message != bridge || data.length > 2048) result.cancel()
        else { result.confirm(""); accept(data) }
        return true
    }

    private fun displayConfiguration(): String {
        val scale = if (ValueAnimator.areAnimatorsEnabled()) Settings.Global.getFloat(view.context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 1f).coerceIn(0f, 10f) else 0f
        val duration = (view.resources.getInteger(android.R.integer.config_shortAnimTime) * scale).toInt()
        return "window.ReaderPages&&ReaderPages.setMotion($duration,${view.settings.textZoom / 100f})"
    }

    fun savePosition(ref: DocRef) { positionJson?.let { ReaderPosition.apply(it, ref) } }

    fun thumbnails(count: Int) {
        if (!available) return
        motion.finish()
        cancelInput()
        columns = count.coerceIn(2, 5)
        PageLayouts.rememberColumns(app.reader404.reader.PageZoom.preferences(view.context), columns)
        view.evaluateJavascript(displayConfiguration() + ";ReaderPages.thumbnails($columns)", null)
    }

    fun leaveThumbnails(): Boolean {
        if (!overview) return false
        view.evaluateJavascript(displayConfiguration() + ";ReaderPages.leaveThumbnails()", null)
        return true
    }

    fun refresh() {
        if (!available) return
        val token = generation
        view.evaluateJavascript(displayConfiguration() + ";JSON.stringify(ReaderPages.state())") { if (token == generation && available) accept(it) }
    }

    fun beginPinch(count: Int, fromGrid: Boolean, x: Float, y: Float) {
        if (!available) return
        motion.finish(); cancelInput(); view.removeCallbacks(renderDrag); drawScheduled = false
        @Suppress("DEPRECATION") val scale = view.scale.coerceAtLeast(.01f)
        val token = generation
        view.evaluateJavascript(displayConfiguration() + ";JSON.stringify(ReaderPages.beginOverviewPinch($count,$fromGrid,${x / scale},${y / scale}))") {
            if (token == generation && available) accept(it)
        }
    }

    fun pinch(progress: Float, target: Int) {
        if (!available) return
        pinchProgress = progress; pinchTarget = target
        if (!pinchScheduled) { pinchScheduled = true; view.postOnAnimation(renderPinch) }
    }

    private fun renderPinchNow() {
        view.removeCallbacks(renderPinch); pinchScheduled = false
        if (available) view.evaluateJavascript("ReaderPages.overviewPinch($pinchProgress,$pinchTarget)", null)
    }

    fun finishPinch(count: Int) {
        if (!available) return
        renderPinchNow()
        if (count > 0) PageLayouts.rememberColumns(app.reader404.reader.PageZoom.preferences(view.context), count)
        val token = generation
        view.evaluateJavascript("JSON.stringify(ReaderPages.finishOverviewPinch($count))") {
            if (token == generation && available) accept(it)
        }
    }

    fun turn(direction: Int) {
        if (!active) return
        motion.finish()
        if (page + direction !in 0 until count) boundary(direction)
        else settle(-direction * view.width.toFloat(), true)
    }

    @Suppress("DEPRECATION")
    private fun drag(value: Float) {
        offset = value
        if (!drawScheduled) { drawScheduled = true; view.postOnAnimation(renderDrag) }
    }

    @Suppress("DEPRECATION")
    private fun renderNow() {
        view.removeCallbacks(renderDrag)
        drawScheduled = false
        if (active) view.evaluateJavascript("window.ReaderPages&&ReaderPages.drag(${offset / view.scale.coerceAtLeast(.01f)})", null)
    }

    private fun settle(target: Float, commit: Boolean) {
        val direction = if (target < 0) 1 else -1
        val from = offset
        val layoutToken = generation
        val token = ++motionEpoch
        fun current() = layoutToken == generation && token == motionEpoch && active
        motion.settle(view.context, from, target, (abs(target - from) / view.width.coerceAtLeast(1)).coerceAtMost(1f),
            { if (current()) drag(it) }, finished@{
                if (!current()) return@finished
                renderNow()
                offset = 0f
                if (commit && page + direction in 0 until count) {
                    view.evaluateJavascript("JSON.stringify(ReaderPages.go(${page + direction}))") {
                        if (layoutToken == generation && active) accept(it)
                    }
                } else {
                    drag(0f)
                    if (commit) boundary(direction) else refresh()
                }
            })
    }

    /** Direction belongs to the pointer stream; permission belongs to the asynchronous hit test. */
    private fun claimHorizontal() {
        if (!touching || axis != Axis.HORIZONTAL || hitTest != HitTest.ALLOWED || !active) return
        if (!claimed) {
            claimed = true
            val cancel = MotionEvent.obtain(downTime, lastTime, MotionEvent.ACTION_CANCEL, lastX, lastY, 0)
            try { view.onTouchEvent(cancel) } finally { cancel.recycle() }
        }
        drag((lastX - x).coerceIn(-view.width.toFloat(), view.width.toFloat()))
    }

    fun touch(event: MotionEvent): Boolean {
        if (available && event.actionMasked == MotionEvent.ACTION_DOWN)
            view.evaluateJavascript(displayConfiguration() + ";ReaderPages.finishOverviewMotion()", null)
        if (!active) return false
        if (overview) { cancelInput(); return false }
        val density = view.resources.displayMetrics.density
        val slop = ViewConfiguration.get(view.context).scaledTouchSlop
        val width = view.width.coerceAtLeast(1)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            motion.finish(); drag(0f)
            cancelInput()
            touching = true
            x = event.x; y = event.y; axis = Axis.UNDECIDED; hitTest = HitTest.PENDING
            lastX = x; lastY = y; downTime = event.downTime; lastTime = event.eventTime
            velocity.start(event.eventTime)
            val token = inputEpoch
            val layoutToken = generation
            @Suppress("DEPRECATION") val scale = view.scale.coerceAtLeast(.01f)
            view.evaluateJavascript("(function(){if(getSelection()&&!getSelection().isCollapsed)return true;var e=document.elementFromPoint(${x / scale},${y / scale});while(e&&e!==document.body){if(e.matches('pre,.md-code,.md-table,video,audio,input,textarea')||e.scrollWidth>e.clientWidth+2&&/auto|scroll/.test(getComputedStyle(e).overflowX))return true;e=e.parentElement}return false})()") {
                if (layoutToken == generation && inputEpoch == token && touching && active && !overview) {
                    hitTest = if (it == "false") HitTest.ALLOWED else HitTest.BLOCKED
                    claimHorizontal()
                }
            }
            return false
        }
        if (event.pointerCount > 1 || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            cancelInput(); abortMotion(); drag(0f); return false
        }
        if (!touching) return false
        lastX = event.x; lastY = event.y; lastTime = event.eventTime
        val dx = event.x - x; val dy = event.y - y
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            velocity.sample(event.eventTime, dx / density)
            if (axis == Axis.UNDECIDED) {
                if (abs(dx) > slop && abs(dx) > abs(dy) * 1.3f) axis = Axis.HORIZONTAL
                else if (abs(dy) > slop) axis = Axis.VERTICAL
            }
            claimHorizontal()
            if (claimed) return true
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (claimed) {
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    drag(dx.coerceIn(-width.toFloat(), width.toFloat()))
                    velocity.sample(event.eventTime, dx / density)
                }
                val commit = event.actionMasked == MotionEvent.ACTION_UP &&
                    GesturePolicy.turnPage(offset / density, velocity.velocity(event.eventTime), width / density)
                cancelInput()
                settle(if (commit) (if (offset < 0) -width else width).toFloat() else 0f, commit)
                return true
            }
            cancelInput(); refresh()
        }
        return claimed
    }

    override fun close() {
        // The session destroys this WebView next. Do not wake an idle page for cleanup.
        resetPage()
        motion.close()
    }
}
