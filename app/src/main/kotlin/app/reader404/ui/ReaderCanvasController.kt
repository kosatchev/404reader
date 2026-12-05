package app.reader404.ui

import android.content.Context
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.MotionEvent
import android.view.GestureDetector
import android.view.ViewConfiguration
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf

/** Session-owned drawing state. It has no View and outlives composition changes. */
internal abstract class ReaderCanvasController(val context: Context) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val redraw = mutableIntStateOf(0)
    private var pageCover: android.graphics.Bitmap? = null
    private var pageProgress = 0f
    private var pageDirection = 0
    private val pageTransition = ZoomTransition()
    private val coverPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val clearCover = Runnable { cancelPageTransition() }
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val dragVelocity = GestureVelocity()
    private var axis = 0 // undecided, vertical, horizontal, disabled
    private var downX = 0f
    private var downY = 0f
    private var dragOffset = 0f
    private var dragDirection = 0
    private var committingDrag = false
    private var dragCommitted = false
    var pageMotionActive by mutableStateOf(false)
        private set
    protected open fun pageTransitionReady(): Boolean = true
    protected open fun preparePageDrag(direction: Int): Boolean = false
    protected open fun drawPageNeighbor(canvas: Canvas) {}
    protected open fun drawPreviousPage(canvas: Canvas) {}
    protected open fun pageDragCommand(direction: Int): Runnable? = null
    protected open fun pageDragStarted() {}
    protected open fun pageDragFinished() {}

    protected fun overviewMotion(active: Boolean) {
        pageMotionActive = active
        invalidate()
    }

    private fun movePageDrag(dx: Float) {
        val direction = if (dx < 0) 1 else -1
        if (direction != dragDirection) dragDirection = if (preparePageDrag(direction)) direction else 0
        dragOffset = if (dragDirection == 0) 0f else dx.coerceIn(-width.toFloat(), width.toFloat())
        invalidate()
    }

    /** Lock one axis, then choose the adjacent page from distance and bounded braking travel. */
    protected fun handlePageDrag(event: MotionEvent, eligible: Boolean, gestures: GestureDetector): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            axis = if (eligible) 0 else 3
            downX = event.x
            downY = event.y
            dragVelocity.start(event.eventTime)
            return false
        }
        if (!eligible || event.pointerCount > 1) {
            dragVelocity.clear()
            if (axis == 2) cancelPageTransition()
            axis = 3
            return false
        }
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            val dx = event.x - downX
            val dy = event.y - downY
            dragVelocity.sample(event.eventTime, dx / width.coerceAtLeast(1))
            if (axis == 0) {
                if (kotlin.math.abs(dx) > touchSlop && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.3f) {
                    axis = 2
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    gestures.onTouchEvent(cancel)
                    cancel.recycle()
                    pageMotionActive = true
                    pageDragStarted()
                } else if (kotlin.math.abs(dy) > touchSlop) axis = 1
            }
            if (axis == 2) {
                movePageDrag(dx)
                return true
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (axis == 2) {
                axis = 3
                if (event.actionMasked == MotionEvent.ACTION_UP) movePageDrag(event.x - downX)
                dragVelocity.sample(event.eventTime, dragOffset / width.coerceAtLeast(1))
                val velocity = dragVelocity.velocity(event.eventTime)
                dragVelocity.clear()
                val density = context.resources.displayMetrics.density
                val projected = GestureInertia.project(dragOffset / width.coerceAtLeast(1), velocity,
                    400f * density / width.coerceAtLeast(1), 6000f * density / width.coerceAtLeast(1), .35f)
                val enoughTravel = kotlin.math.abs(dragOffset) >= maxOf(touchSlop * 2f, 25f * density)
                val command = if (event.actionMasked == MotionEvent.ACTION_UP && enoughTravel &&
                    projected * dragOffset > 0 && kotlin.math.abs(projected) > .5f)
                    pageDragCommand(dragDirection) else null
                if (command != null) {
                    // Keep rendering the same pair of cached pages through the release.
                    // No viewport capture or decoder-readiness gate belongs on this path.
                    dragCommitted = true
                    committingDrag = true
                    try { command.run() } finally { committingDrag = false }
                    val destination = -dragDirection * width.toFloat()
                    pageTransition.settle(context, dragOffset, destination,
                        kotlin.math.abs(destination - dragOffset) / width.coerceAtLeast(1),
                        { dragOffset = it; invalidate() }, { finishPageDrag() }, velocity * width)
                } else pageTransition.settle(context, dragOffset, 0f,
                    kotlin.math.abs(dragOffset) / width.coerceAtLeast(1),
                    { dragOffset = it; invalidate() }, {
                        finishPageDrag()
                    }, velocity * width)
                return true
            }
            axis = 3
            dragVelocity.clear()
        }
        return false
    }

    protected fun beginPageTransition(direction: Int = 0) {
        if (committingDrag) return
        cancelPageTransition()
        if (!attached || !android.animation.ValueAnimator.areAnimatorsEnabled() || width <= 0 || height <= 0) return
        pageMotionActive = direction != 0
        try {
            val scale = minOf(1.0, kotlin.math.sqrt(1_500_000.0 / (width.toDouble() * height)))
            val bitmap = android.graphics.Bitmap.createBitmap((width * scale).toInt().coerceAtLeast(1),
                (height * scale).toInt().coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.scale(scale.toFloat(), scale.toFloat())
            draw(canvas)
            pageCover = bitmap
            pageProgress = 1f
            pageDirection = direction.coerceIn(-1, 1)
            pageMotionActive = pageDirection != 0
            postDelayed(clearCover, 1500)
        } catch (_: OutOfMemoryError) { cancelPageTransition() }
    }

    protected fun beginDirectPageTransition(direction: Int, prepare: Runnable) {
        if (committingDrag) return
        cancelPageTransition()
        if (!attached || !android.animation.ValueAnimator.areAnimatorsEnabled() || width <= 0 || height <= 0) return
        prepare.run()
        dragDirection = direction.coerceIn(-1, 1)
        dragOffset = 0f
        dragCommitted = true
        pageMotionActive = true
        pageTransition.settle(context, 0f, -dragDirection * width.toFloat(), 1f,
            { dragOffset = it; invalidate() }, { finishPageDrag() })
    }

    protected fun cancelPageTransition() {
        if (committingDrag) return
        dragVelocity.clear()
        removeCallbacks(clearCover)
        pageTransition.cancel()
        pageCover = null
        pageProgress = 0f
        pageDirection = 0
        dragDirection = 0
        dragOffset = 0f
        dragCommitted = false
        pageMotionActive = false
        pageDragFinished()
        invalidate()
    }

    private fun finishPageDrag() {
        dragDirection = 0
        dragOffset = 0f
        dragCommitted = false
        pageMotionActive = false
        pageDragFinished()
        invalidate()
    }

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
        cancelPageTransition()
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

    protected fun attachedToUi(): Boolean = attached

    fun attach() {
        attached = true
        invalidate()
    }

    fun detach() {
        cancelPageTransition()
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
        if (pageCover != null && !android.animation.ValueAnimator.areAnimatorsEnabled()) cancelPageTransition()
        val cover = pageCover
        if (cover == null) {
            if (dragDirection == 0) draw(canvas)
            else {
                val saved = canvas.save()
                canvas.clipRect(0, 0, width, height)
                canvas.translate(dragOffset, 0f)
                canvas.clipRect(0, 0, width, height)
                if (dragCommitted) drawPreviousPage(canvas) else draw(canvas)
                canvas.restoreToCount(saved)
                val neighbor = canvas.save()
                canvas.clipRect(0, 0, width, height)
                canvas.translate(dragOffset + dragDirection * width, 0f)
                canvas.clipRect(0, 0, width, height)
                if (dragCommitted) draw(canvas) else drawPageNeighbor(canvas)
                canvas.restoreToCount(neighbor)
            }
            return
        }
        val incoming = pageDirection * width * pageProgress
        val saved = canvas.save()
        canvas.clipRect(0, 0, width, height)
        canvas.translate(incoming, 0f)
        canvas.clipRect(0, 0, width, height)
        // Drawing also publishes the new viewport's bounded decode demand while it is offscreen.
        draw(canvas)
        canvas.restoreToCount(saved)
        val previous = canvas.save()
        canvas.clipRect(0, 0, width, height)
        canvas.translate(pageDirection * width * (pageProgress - 1f), 0f)
        coverPaint.alpha = if (pageDirection == 0) (pageProgress * 255).toInt().coerceIn(0, 255) else 255
        canvas.drawBitmap(cover, null, android.graphics.Rect(0, 0, width, height), coverPaint)
        canvas.restoreToCount(previous)
        if (!pageTransition.running() && pageTransitionReady()) {
            pageTransition.start(context, pageProgress, 0f,
                { pageProgress = it; invalidate() },
                { pageCover = null; pageMotionActive = false; removeCallbacks(clearCover); invalidate() })
        }
    }

    override fun close() {
        detach()
    }
}
