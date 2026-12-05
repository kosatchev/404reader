package app.reader404.ui

import app.reader404.reader.PageZoom
import app.reader404.reader.ZoomSettings

import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.webkit.WebView
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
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

    init {
        view.settings.setSupportZoom(false)
        view.settings.builtInZoomControls = false
        view.settings.textZoom = ZoomSettings.textValue(prefs)
        pinch =
            ScaleGestureDetector(
                view.context,
                object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                        transition.cancel()
                        generation++
                        scaling = true
                        pinchValue = view.settings.textZoom.toFloat()
                        view.evaluateJavascript(CAPTURE, null)
                        cancelNative()
                        return true
                    }

                    override fun onScale(detector: ScaleGestureDetector): Boolean {
                        pinchValue =
                            max(
                                ZoomSettings.min(prefs).toFloat(),
                                min(
                                    ZoomSettings.max(prefs).toFloat(),
                                    pinchValue * detector.scaleFactor,
                                ),
                            )
                        apply(Math.round(pinchValue))
                        return true
                    }

                    override fun onScaleEnd(detector: ScaleGestureDetector) {
                        scaling = false
                        persist()
                        restore()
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
                        WrapTransition.evaluate(
                            view,
                            "(function(){return !!((window.ReaderScroll||window.ReaderMd)&&(window.ReaderScroll||window.ReaderMd).wrapAt(" +
                                x +
                                "," +
                                y +
                                "))})()",
                        ) { wrapped ->
                            if (!closed && token == generation && wrapped != "true")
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
            if (transition.running()) {
                transition.cancel()
                persist()
            }
        }
        val was = scaling
        pinch.onTouchEvent(event)
        if (!pinch.isInProgress && event.pointerCount == 1 && !was) taps.onTouchEvent(event)
        val consumed = was || scaling || doubleSequence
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
        if (!closed) prefs.edit().putInt(ZoomSettings.TEXT_VALUE, view.settings.textZoom).apply()
    }

    fun refresh() {
        apply(ZoomSettings.textValue(prefs))
        persist()
    }

    override fun close() {
        persist()
        closed = true
        generation++
        transition.close()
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
