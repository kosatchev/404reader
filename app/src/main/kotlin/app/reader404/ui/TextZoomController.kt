package app.reader404.ui

import app.reader404.reader.PageZoom
import app.reader404.reader.ZoomSettings
import app.reader404.reader.LayoutPinch
import app.reader404.reader.PageLayouts

import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.webkit.WebView
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.hypot
import org.json.JSONObject

/**
 * Typography gestures preserve reflow and anchor position instead of changing WebView page scale.
 */
internal class TextZoomController(
    @JvmField val view: WebView,
    @JvmField val reflow: Boolean,
    @JvmField val layoutChanged: Runnable,
) : AutoCloseable {
    @JvmField val prefs = PageZoom.preferences(view.context)
    @JvmField val pinch: ScaleGestureDetector
    @JvmField val taps: GestureDetector
    @JvmField val transition = ZoomTransition()
    @JvmField var closed = false
    @JvmField var scaling = false
    @JvmField var doubleSequence = false
    @JvmField var codeAware = false
    @JvmField var pinchValue = 0f
    @JvmField var generation = 0
    var pages: TextPages? = null
    private var startSpan = 0f
    private var startText = 100
    private var layoutPinch: LayoutPinch? = null
    private var layoutStarted = false
    private var wasGrid = false
    private var layoutColumns = 0
    private var releasePending = false
    private val pinchVelocity = GestureVelocity()
    private var persistedText = ZoomSettings.textValue(prefs)

    init {
        view.settings.setSupportZoom(false)
        view.settings.builtInZoomControls = false
        view.settings.textZoom = persistedText
        pinch =
            ScaleGestureDetector(
                view.context,
                object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                        if (scaling) return true
                        transition.cancel()
                        generation++
                        scaling = true
                        pinchValue = view.settings.textZoom.toFloat()
                        startText = view.settings.textZoom
                        startSpan = detector.currentSpan.coerceAtLeast(1f)
                        wasGrid = pages?.overview == true
                        layoutColumns = pages?.columns ?: 0
                        layoutStarted = false
                        val columns = PageLayouts.columns(prefs)
                        val density = view.resources.displayMetrics.density
                        layoutPinch = if (pages?.available == true && (wasGrid || startText == ZoomSettings.min(prefs) && columns.isNotEmpty()))
                            LayoutPinch(1f, startSpan / density, 1f, min(view.width, view.height) / density,
                                false, emptyList(), columns, pages?.columns, if (wasGrid) pages?.columns else null)
                            else null
                        pinchVelocity.start(detector.eventTime)
                        if (wasGrid) {
                            pages?.beginPinch(layoutColumns, true, detector.focusX, detector.focusY)
                            layoutStarted = true
                        }
                        view.evaluateJavascript(CAPTURE, null)
                        cancelNative()
                        return true
                    }

                    override fun onScale(detector: ScaleGestureDetector): Boolean {
                        return true
                    }
                },
            )
        pinch.isQuickScaleEnabled = false
        taps =
            GestureDetector(
                view.context,
                object : GestureDetector.SimpleOnGestureListener() {
                    override fun onDown(event: MotionEvent): Boolean = true

                    @Suppress("DEPRECATION")
                    override fun onDoubleTap(event: MotionEvent): Boolean {
                        doubleSequence = true
                        if (!codeAware) {
                            animateTo(ZoomSettings.nextText(view.settings.textZoom, prefs))
                            cancelNative()
                            return true
                        }
                        val density = view.resources.displayMetrics.density
                        val scale = max(.01f, view.scale / density)
                        val x = event.x / density / scale
                        val y = event.y / density / scale
                        val token = generation
                        view.evaluateJavascript(
                            "(function(){return !!((window.ReaderScroll||window.ReaderMd)&&(window.ReaderScroll||window.ReaderMd).codeAt(" +
                                x +
                                "," +
                                y +
                                "))})()",
                        ) { onCode ->
                            if (!closed && token == generation && onCode != "true")
                                animateTo(ZoomSettings.nextText(view.settings.textZoom, prefs))
                        }
                        cancelNative()
                        return true
                    }
                },
            )
    }

    fun cancelNative() {
        val cancel =
            MotionEvent.obtain(
                SystemClock.uptimeMillis(),
                SystemClock.uptimeMillis(),
                MotionEvent.ACTION_CANCEL,
                0f,
                0f,
                0,
            )
        view.onTouchEvent(cancel)
        cancel.recycle()
    }

    fun touch(event: MotionEvent): Boolean {
        if (closed) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            generation++
            doubleSequence = false
            releasePending = false
            if (transition.running()) {
                transition.cancel()
                persist()
            }
        }
        val was = scaling
        pinch.onTouchEvent(event)
        if (scaling && event.pointerCount == 2 &&
            (event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_POINTER_UP)) {
            val span = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
            val ratio = span / startSpan
            val policy = layoutPinch
            if (policy != null) {
                policy.update(ratio)
                if (!layoutStarted && policy.distance < 0) layoutPinch = null
                else if (policy.distance > 0 || layoutStarted) {
                    if (!layoutStarted) {
                        val target = policy.closing as? LayoutPinch.Target.Grid
                        if (target != null) {
                            pages?.beginPinch(target.columns, false, pinch.focusX, pinch.focusY)
                            layoutStarted = true
                        }
                    }
                    if (layoutStarted) {
                        val target = (if (policy.distance >= 0) policy.closing else policy.opening)
                        pages?.pinch(policy.progress, (target as? LayoutPinch.Target.Grid)?.columns ?: if (wasGrid && target is LayoutPinch.Target.Scale) 0 else layoutColumns)
                        pinchVelocity.sample(event.eventTime, policy.distance)
                    }
                }
            }
            if (!layoutStarted) {
                pinchValue = (startText * ratio).coerceIn(ZoomSettings.min(prefs).toFloat(), ZoomSettings.max(prefs).toFloat())
                apply(Math.round(pinchValue))
            }
        }
        if (scaling && ((event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.pointerCount <= 2) ||
                event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)) {
            val policy = layoutPinch
            if (layoutStarted && policy != null) {
                val target = policy.finish(pinchVelocity.velocity(event.eventTime), event.actionMasked == MotionEvent.ACTION_CANCEL)
                pages?.finishPinch(when (target) {
                    is LayoutPinch.Target.Grid -> target.columns
                    is LayoutPinch.Target.Scale -> 0
                    null -> if (wasGrid) layoutColumns else 0
                })
            } else restore()
            scaling = false; releasePending = true; layoutStarted = false; layoutPinch = null
            pinchVelocity.clear(); persist()
        }
        if (!pinch.isInProgress && event.pointerCount == 1 && !was && !releasePending && pages?.overview != true) taps.onTouchEvent(event)
        val consumed = was || scaling || doubleSequence || releasePending
        if (
            event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
        )
            doubleSequence = false
        return consumed
    }

    fun ready() {
        if (closed) return
        if (reflow)
            view.evaluateJavascript(
                "(function(){var s=document.getElementById('readerTextReflow');if(!s){s=document.createElement('style');s.id='readerTextReflow';document.head.appendChild(s)}s.textContent=" +
                    JSONObject.quote(REFLOW) +
                    "})()",
                null,
            )
        layoutChanged.run()
    }

    fun apply(value: Int) {
        if (closed) return
        val bounded = ZoomSettings.clamp(value, prefs)
        if (view.settings.textZoom != bounded) view.settings.textZoom = bounded
        restore()
    }

    fun restore() {
        if (!closed) view.evaluateJavascript(RESTORE) { if (!closed) layoutChanged.run() }
    }

    fun animateTo(value: Int) {
        if (closed) return
        transition.cancel()
        val token = ++generation
        val target = ZoomSettings.clamp(value, prefs)
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            WrapTransition.cancel(view)
            // Capture the anchor before reflow, but do not schedule animation delays or snapshots.
            view.evaluateJavascript(CAPTURE) {
                if (!closed && token == generation) {
                    apply(target)
                    persist()
                }
            }
            return
        }
        val started = AtomicBoolean()
        val start = Runnable {
            if (!closed && token == generation && started.compareAndSet(false, true)) {
                // Reflow once, then reveal the completed layout instead of relaying it every frame.
                WrapTransition.hold(view)
                apply(target)
                persist()
                restore()
                view.postDelayed({
                    if (!closed && token == generation) {
                        restore()
                        WrapTransition.reveal(view)
                    }
                }, 80)
            }
        }
        view.evaluateJavascript(CAPTURE) { start.run() }
        view.postDelayed(start, 80)
    }

    fun persist() {
        if (!closed) {
            persistedText = view.settings.textZoom
            prefs.edit().putInt(ZoomSettings.TEXT_VALUE, persistedText).apply()
        }
    }

    fun refresh() {
        if (closed) return
        generation++
        transition.cancel()
        WrapTransition.cancel(view)
        apply(ZoomSettings.textValue(prefs))
        persist()
    }

    override fun close() {
        if (closed) return
        // A profile may have replaced this preference while the outgoing view still has old text.
        if (ZoomSettings.textValue(prefs) == persistedText) persist()
        closed = true
        generation++
        transition.close()
        pinchVelocity.clear()
        WrapTransition.cancel(view)
    }

    companion object {
        const val REFLOW =
            "html,body{width:auto!important;max-width:100%!important;min-width:0!important}p,li,td,th{overflow-wrap:anywhere}pre{white-space:pre-wrap!important;overflow-wrap:anywhere!important}img,svg{max-width:100%;height:auto}table{display:table!important;width:100%!important;max-width:100%!important;table-layout:fixed!important}td,th{min-width:0}"
        const val CAPTURE =
            "(function(){if(window.ReaderPages){ReaderPages.captureZoom();return}if(window.ReaderScroll){ReaderScroll.captureZoom();return}var" +
                " y=12,e=document.elementFromPoint(innerWidth*.5,y);if(e&&e.closest)e=e.closest('[data-reader-anchor]')||e;var" +
                " r=e?e.getBoundingClientRect():null;window.__readerTextZoom={node:e,fraction:r?(y-r.top)/Math.max(1,r.height):0,y:y}})()"
        const val RESTORE =
            "(function(){if(window.ReaderPages){ReaderPages.restoreZoom();return}if(window.ReaderScroll){ReaderScroll.restoreZoom();return}var" +
                " a=window.__readerTextZoom;if(!a||!a.node||!a.node.isConnected)return;requestAnimationFrame(function(){var" +
                " r=a.node.getBoundingClientRect();window.scrollTo(window.scrollX,window.scrollY+r.top+a.fraction*r.height-a.y)})})()"
    }
}
