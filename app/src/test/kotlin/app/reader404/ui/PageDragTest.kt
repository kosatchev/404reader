package app.reader404.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.GestureDetector
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class PageDragTest {
    private class Pages : ReaderCanvasController(ApplicationProvider.getApplicationContext()) {
        var page = 1
        var neighbor = -1
        var prepares = 0
        var commits = 0
        var previous = -1
        var draws = 0
        private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
        })
        val colors = intArrayOf(Color.GREEN, Color.RED, Color.BLUE)
        override fun resized(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {}
        override fun draw(canvas: Canvas) { draws++; canvas.drawColor(colors[page]) }
        override fun drawPreviousPage(canvas: Canvas) { canvas.drawColor(colors[previous]) }
        override fun pageTransitionReady() = false
        override fun drawPageNeighbor(canvas: Canvas) { canvas.drawColor(colors[neighbor]) }
        override fun preparePageDrag(direction: Int): Boolean {
            prepares++
            previous = page
            neighbor = page + direction
            return neighbor in colors.indices
        }
        override fun pageDragFinished() { neighbor = -1 }
        override fun pageDragCommand(direction: Int): Runnable {
            val target = neighbor
            return Runnable { page = target; commits++ }
        }
        override fun touch(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelPageTransition()
            if (!handlePageDrag(event, true, gestures)) gestures.onTouchEvent(event)
            return true
        }
    }

    private fun pages() = Pages().apply { attach(); resize(400, 400) }
    private fun event(pages: Pages, action: Int, x: Float, y: Float, time: Long = 100) {
        MotionEvent.obtain(100, time, action, x, y, 0).let { try { pages.touch(it) } finally { it.recycle() } }
    }
    private fun sample(pages: Pages, left: Int, right: Int) {
        val image = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
        try {
            pages.drawFrame(Canvas(image))
            assertEquals(left, image.getPixel(20, 200))
            assertEquals(right, image.getPixel(380, 200))
        } finally { image.recycle() }
    }

    @Test fun slowDragFollowsTheFingerAndCommitsAtNinetySixDpInBothDirections() {
        for (direction in intArrayOf(1, -1)) for (distance in intArrayOf(95, 96, 97)) {
            val pages = pages()
            try {
                val start = if (direction > 0) 350f else 50f
                val end = start - direction * distance
                event(pages, MotionEvent.ACTION_DOWN, start, 100f)
                event(pages, MotionEvent.ACTION_MOVE, end, 103f, 600)
                assertEquals(1, pages.page)
                assertEquals(0, pages.commits)
                assertTrue(pages.pageMotionActive)
                sample(pages, if (direction > 0) Color.RED else Color.GREEN,
                    if (direction > 0) Color.BLUE else Color.RED)
                event(pages, MotionEvent.ACTION_UP, end, 103f, 800)
                assertEquals(if (distance >= 96) 1 + direction else 1, pages.page)
                assertEquals(if (distance >= 96) 1 else 0, pages.commits)
            } finally { pages.close() }
        }
    }


    private fun densityAndWindowSizes() {
        val density = ApplicationProvider.getApplicationContext<android.content.Context>().resources.displayMetrics.density
        for (width in listOf(240, 800)) for (distance in listOf(64f, 96f)) {
            val pages = Pages().apply { attach(); resize((width * density).toInt(), (400 * density).toInt()) }
            try {
                val start = 200f * density
                val end = start - distance * density
                event(pages, MotionEvent.ACTION_DOWN, start, 100f * density)
                event(pages, MotionEvent.ACTION_MOVE, end, 100f * density, 600)
                event(pages, MotionEvent.ACTION_UP, end, 100f * density, 800)
                assertEquals(if (distance >= 96) 1 else 0, pages.commits)
            } finally { pages.close() }
        }
    }
    @Test fun phoneAndTabletWidthsUseTheSameDpAtMdpi() = densityAndWindowSizes()
    @Test @Config(qualifiers = "xhdpi") fun phoneAndTabletWidthsUseTheSameDpAtXhdpi() = densityAndWindowSizes()

    @Test fun verticalGestureStaysVerticalEvenWhenItsEndMovesSideways() {
        val pages = pages()
        try {
            event(pages, MotionEvent.ACTION_DOWN, 350f, 50f)
            event(pages, MotionEvent.ACTION_MOVE, 348f, 130f, 110)
            event(pages, MotionEvent.ACTION_MOVE, 30f, 200f, 120)
            event(pages, MotionEvent.ACTION_UP, 20f, 210f, 130)
            assertEquals(1, pages.page)
            assertEquals(0, pages.prepares)
            assertFalse(pages.pageMotionActive)
        } finally { pages.close() }
    }

    @Test fun cancelledAndShortGesturesReturnWithoutChangingThePage() {
        for (action in intArrayOf(MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP)) {
            val pages = pages()
            try {
                event(pages, MotionEvent.ACTION_DOWN, 350f, 100f)
                event(pages, MotionEvent.ACTION_MOVE, 286f, 100f, 110)
                event(pages, action, 286f, 100f, 400)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
                sample(pages, Color.RED, Color.RED)
                assertEquals(0, pages.commits)
                assertFalse(pages.pageMotionActive)
            } finally { pages.close() }
        }
    }

    @Test fun pointerMovementStillWorksWithAnimationsDisabledButReleaseIsImmediate() {
        val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
        setter.invoke(null, 0f)
        val pages = pages()
        try {
            event(pages, MotionEvent.ACTION_DOWN, 350f, 100f)
            event(pages, MotionEvent.ACTION_MOVE, 300f, 100f, 110)
            event(pages, MotionEvent.ACTION_MOVE, 260f, 100f, 120)
            event(pages, MotionEvent.ACTION_MOVE, 218f, 100f, 130)
            sample(pages, Color.RED, Color.BLUE)
            assertEquals(1, pages.page)
            event(pages, MotionEvent.ACTION_UP, 218f, 100f, 140)
            sample(pages, Color.BLUE, Color.BLUE)
            assertEquals(2, pages.page)
            assertFalse(pages.pageMotionActive)
        } finally { pages.close(); setter.invoke(null, 1f) }
    }

    @Test fun repeatedMovementUsesOneNeighborWithoutRepeatedPreparation() {
        val pages = pages()
        try {
            event(pages, MotionEvent.ACTION_DOWN, 350f, 100f)
            repeat(100) { event(pages, MotionEvent.ACTION_MOVE, 340f - it, 100f, 110L + it) }
            assertEquals(1, pages.prepares)
            assertEquals(1, pages.page)
            assertEquals(0, pages.commits)
        } finally { pages.close() }
    }

    @Test fun releaseContinuesImmediatelyWithoutCapturingOrWaitingForTheDecoder() {
        val pages = pages()
        try {
            event(pages, MotionEvent.ACTION_DOWN, 350f, 100f)
            event(pages, MotionEvent.ACTION_MOVE, 100f, 100f, 110)
            sample(pages, Color.RED, Color.BLUE)
            val draws = pages.draws
            event(pages, MotionEvent.ACTION_UP, 100f, 100f, 120)
            assertEquals(draws, pages.draws)
            val cover = ReaderCanvasController::class.java.getDeclaredField("pageCover").apply { isAccessible = true }
            assertNull(cover.get(pages))
            val field = ReaderCanvasController::class.java.getDeclaredField("pageTransition").apply { isAccessible = true }
            val animator = requireNotNull((field.get(pages) as ZoomTransition).animator)
            val short = pages.context.resources.getInteger(android.R.integer.config_shortAnimTime)
            assertTrue(animator.duration in 1..(short * .375f).toLong())
            sample(pages, Color.RED, Color.BLUE)
            val offset = ReaderCanvasController::class.java.getDeclaredField("dragOffset").apply { isAccessible = true }
            animator.currentPlayTime = animator.duration / 4
            assertTrue(offset.getFloat(pages) < -250f)
            animator.end()
            sample(pages, Color.BLUE, Color.BLUE)
            assertFalse(pages.pageMotionActive)
        } finally { pages.close() }
    }

    @Test fun briskSixtyDpSwipeTurnsOnePageButAPauseOrReversalCancelsIt() {
        for (direction in intArrayOf(-1, 1)) for (stop in listOf("fling", "pause", "reverse", "tiny")) {
            val pages = pages()
            try {
                val start = if (direction > 0) 350f else 50f
                event(pages, MotionEvent.ACTION_DOWN, start, 100f)
                if (stop == "tiny") {
                    event(pages, MotionEvent.ACTION_MOVE, start - direction * 20, 100f, 120)
                    event(pages, MotionEvent.ACTION_UP, start - direction * 20, 100f, 130)
                } else {
                    for (i in 1..3) event(pages, MotionEvent.ACTION_MOVE, start - direction * i * 20f, 100f, 100L + i * 20)
                    val end = if (stop == "reverse") start - direction * 40f else start - direction * 60f
                    if (stop == "reverse") event(pages, MotionEvent.ACTION_MOVE, end, 100f, 180)
                    event(pages, MotionEvent.ACTION_UP, end, 100f, if (stop == "pause") 400 else 190)
                }
                assertEquals(if (stop == "fling") 1 + direction else 1, pages.page)
                assertEquals(if (stop == "fling") 1 else 0, pages.commits)
            } finally { pages.close() }
        }
    }
}
