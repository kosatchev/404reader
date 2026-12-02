package app.reader404.ui

import android.content.Context
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf

/** Session-owned drawing state. It has no View and outlives composition changes. */
internal abstract class ReaderCanvasController(val context: Context) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val redraw = mutableIntStateOf(0)
    private val description = mutableStateOf("")
    private var width = 0
    private var height = 0
    private var attached = false
    private var framePosted = false
    private val frame = Choreographer.FrameCallback {
        framePosted = false
        if (attached) {
            computeScroll()
            invalidate()
        }
    }

    fun getWidth(): Int = width

    fun getHeight(): Int = height

    fun resize(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || this.width == width && this.height == height) return
        val oldWidth = this.width
        val oldHeight = this.height
        this.width = width
        this.height = height
        resized(width, height, oldWidth, oldHeight)
    }

    protected abstract fun resized(width: Int, height: Int, oldWidth: Int, oldHeight: Int)

    abstract fun draw(canvas: Canvas)

    abstract fun touch(event: MotionEvent): Boolean

    open fun computeScroll() {}

    open fun accessibilityTurn(direction: Int): Boolean = false

    protected open fun detached() {}

    fun attach() {
        attached = true
        invalidate()
    }

    fun detach() {
        attached = false
        if (framePosted) Choreographer.getInstance().removeFrameCallback(frame)
        framePosted = false
        main.removeCallbacksAndMessages(this)
        detached()
    }

    fun invalidate() {
        if (attached) redraw.intValue++
    }

    fun postInvalidateOnAnimation() {
        if (attached && !framePosted) {
            framePosted = true
            Choreographer.getInstance().postFrameCallback(frame)
        }
    }

    protected fun postDelayed(action: Runnable, delay: Long) {
        if (attached)
            main.postAtTime(action, this, SystemClock.uptimeMillis() + delay.coerceAtLeast(0))
    }

    protected fun removeCallbacks(action: Runnable) {
        main.removeCallbacks(action)
    }

    fun setContentDescription(value: String) {
        description.value = value
    }

    fun contentDescription(): String = description.value

    fun drawFrame(canvas: Canvas) {
        // Observe only during drawing: a tile or animation frame does not recompose the screen.
        redraw.intValue
        draw(canvas)
    }

    override fun close() {
        detach()
    }
}
