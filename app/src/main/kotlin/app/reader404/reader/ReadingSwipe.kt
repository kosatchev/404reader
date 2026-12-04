package app.reader404.reader

import android.view.MotionEvent
import android.webkit.WebView
import java.util.function.IntConsumer
import kotlin.math.abs
import kotlin.math.max

/** Horizontal navigation yields to pinch, selection and nested code/table scrolling. */
internal class ReadingSwipe
@JvmOverloads
constructor(
    @JvmField val view: WebView,
    @JvmField val turn: IntConsumer,
    @JvmField val protectBlocks: Boolean = true,
) {
    @JvmField var x = 0f
    @JvmField var y = 0f
    @JvmField var time = 0L
    @JvmField var generation = 0
    @JvmField var multiple = false
    @JvmField var claimed = false
    @JvmField var blocked = false

    @Suppress("DEPRECATION")
    fun touch(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val density = view.resources.displayMetrics.density
        if (action == MotionEvent.ACTION_DOWN) {
            x = event.x
            y = event.y
            time = event.eventTime
            multiple = false
            claimed = false
            blocked = false
            val token = ++generation
            val scale = max(.01f, view.scale)
            if (protectBlocks && view.settings.javaScriptEnabled)
                view.evaluateJavascript(
                    "(function(){if(window.ReaderScroll)return ReaderScroll.protectAt(" +
                        (x / scale) + "," + (y / scale) + ");var e=document.elementFromPoint(" +
                        (x / scale) +
                        "," +
                        (y / scale) +
                        ");while(e&&e!==document.body){if(e.matches('pre,.md-code,.md-table,video,audio,input,textarea')||e.scrollWidth>e.clientWidth+2&&/auto|scroll/.test(getComputedStyle(e).overflowX))return true;e=e.parentElement}return false})()"
                ) {
                    if (token == generation) blocked = it == "true"
                }
        }
        if (event.pointerCount > 1 || action == MotionEvent.ACTION_POINTER_DOWN) multiple = true
        val dx = event.x - x
        val dy = event.y - y
        val horizontal =
            !multiple &&
                !blocked &&
                event.eventTime - time < 700 &&
                abs(dx) > 24 * density &&
                abs(dx) > abs(dy) * 1.4f &&
                !view.canScrollHorizontally(if (dx < 0) 1 else -1)
        if (action == MotionEvent.ACTION_MOVE && horizontal && !claimed) {
            claimed = true
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            view.onTouchEvent(cancel)
            cancel.recycle()
        }
        if (action == MotionEvent.ACTION_UP) {
            var consumed = claimed
            if ((claimed || horizontal) && !multiple && !blocked && abs(dx) > 50 * density) {
                turn.accept(if (dx < 0) 1 else -1)
                consumed = true
            }
            claimed = false
            return consumed
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            claimed = false
            generation++
        }
        return claimed
    }
}
