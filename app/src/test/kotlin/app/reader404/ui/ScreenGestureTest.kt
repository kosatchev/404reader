package app.reader404.ui

import android.view.MotionEvent
import app.reader404.MainActivity
import app.reader404.storage.DocRef
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [ActivityTest.Workers::class])
internal class ScreenGestureTest {
    @get:org.junit.Rule val readerUi = ReaderUiRule()

    private fun brightnessGestures() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().visible().windowFocusChanged(true)
        val app = activity.get()
        try {
            app.current = DocRef("file:///brightness.txt")
            app.ready = true
            val control = app.screenControls
            control.foreground(true)
            val density = app.resources.displayMetrics.density
            assertTrue(app.hasWindowFocus())
            for (height in listOf(400, 1000)) {
                app.root.layout(0, 0, (360 * density).toInt(), (height * density).toInt())
                control.change(ReaderScreen.Options(false, 50, true, 0))
                fun event(action: Int, y: Float, time: Long): Boolean {
                    val e = MotionEvent.obtain(100, time, action, 12 * density, y * density, 0)
                    return try { control.touch(e) } finally { e.recycle() }
                }
                assertFalse(event(MotionEvent.ACTION_DOWN, 200f, 100))
                assertTrue(event(MotionEvent.ACTION_MOVE, 176f, 120))
                assertEquals(.6f, app.window.attributes.screenBrightness, .0001f)
                assertEquals(50, control.options.percent)
                event(MotionEvent.ACTION_UP, 176f, 125)
                assertEquals(60, control.options.percent)
                assertEquals(.6f, app.window.attributes.screenBrightness, .0001f)
                event(MotionEvent.ACTION_DOWN, 200f, 1000)
                event(MotionEvent.ACTION_MOVE, 224f, 1020)
                assertEquals(.5f, app.window.attributes.screenBrightness, .0001f)
                event(MotionEvent.ACTION_CANCEL, 224f, 1030)
                assertEquals(60, control.options.percent)
                assertEquals(.6f, app.window.attributes.screenBrightness, .0001f)
            }
        } finally { activity.pause().stop().destroy() }
    }
    @Test @Config(qualifiers = "mdpi") fun brightnessTravelDoesNotDependOnWindowHeightAtMdpi() = brightnessGestures()
    @Test @Config(qualifiers = "xhdpi") fun brightnessTravelDoesNotDependOnWindowHeightAtXhdpi() = brightnessGestures()
}
