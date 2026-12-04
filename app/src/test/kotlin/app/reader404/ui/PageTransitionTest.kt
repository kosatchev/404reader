package app.reader404.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageTransitionTest {
    private class Pages(context: Context) : ReaderCanvasController(context) {
        var color = Color.RED
        var ready = false
        override fun resized(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {}
        override fun touch(event: MotionEvent) = false
        override fun pageTransitionReady() = ready
        override fun draw(canvas: Canvas) { canvas.drawColor(color) }
        fun next() { beginPageTransition(); color = Color.BLUE }
        fun interrupt() = cancelPageTransition()
    }
    private fun pixel(pages: Pages): Int {
        val image = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        pages.drawFrame(Canvas(image))
        return image.getPixel(20, 20).also { image.recycle() }
    }
    @Test fun loadingPageKeepsPreviousPixelsAndInterruptionDropsCover() {
        val pages = Pages(ApplicationProvider.getApplicationContext())
        pages.attach(); pages.resize(40, 40); pages.next()
        assertEquals(Color.RED, pixel(pages))
        pages.interrupt()
        assertEquals(Color.BLUE, pixel(pages))
        pages.close()
    }
    @Test fun loadingTimeoutAndDetachReleaseCapturedPage() {
        val pages = Pages(ApplicationProvider.getApplicationContext())
        pages.attach(); pages.resize(40, 40); pages.next()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1600))
        assertEquals(Color.BLUE, pixel(pages))
        pages.color = Color.RED; pages.next(); pages.detach()
        assertEquals(Color.BLUE, pixel(pages))
        pages.close()
    }
    @Test fun disabledSystemAnimationsDoNotKeepTheOldPage() {
        val scale = android.animation.ValueAnimator::class.java.getDeclaredMethod(
            "setDurationScale", Float::class.javaPrimitiveType)
        scale.invoke(null, 0f)
        val pages = Pages(ApplicationProvider.getApplicationContext())
        try {
            pages.attach(); pages.resize(40, 40); pages.next()
            assertEquals(Color.BLUE, pixel(pages))
        } finally {
            pages.close()
            scale.invoke(null, 1f)
        }
    }

}
