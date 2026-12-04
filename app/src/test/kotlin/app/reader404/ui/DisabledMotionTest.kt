package app.reader404.ui

import android.animation.ValueAnimator
import android.content.Context
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DisabledMotionTest {
    private class Inspector(context: Context) : WebView(context) {
        val scripts = mutableListOf<String>()
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            scripts.add(script)
            callback?.onReceiveValue("true")
        }
    }
    private fun withoutAnimations(block: () -> Unit) {
        val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
        setter.invoke(null, 0f)
        try { block() } finally { setter.invoke(null, 1f) }
    }
    @Test fun zoomAppliesOnlyItsFinalValueAndCompletesSynchronously() = withoutAnimations {
        val transition = ZoomTransition()
        val frames = mutableListOf<Float>()
        var finished = false
        transition.start(ApplicationProvider.getApplicationContext(), 1f, 2f,
            { frames.add(it) }, { finished = true })
        assertEquals(listOf(2f), frames)
        assertTrue(finished)
        assertFalse(transition.running())
        transition.close()
    }
    @Test fun textZoomAndCodeWrappingDoNotCreateAnAnimationCover() = withoutAnimations {
        val view = Inspector(ApplicationProvider.getApplicationContext())
        val zoom = TextZoomController(view, true, {})
        try {
            zoom.animateTo(150)
            assertEquals(150, view.settings.textZoom)
            assertEquals(TextZoomController.CAPTURE, view.scripts.first())
            assertFalse(WrapTransition.pending(view))
            assertNull(WrapTransition.hold(view))
            var result: String? = null
            WrapTransition.evaluate(view, CodeLayout.TOGGLE) { result = it }
            assertEquals("true", result)
            assertTrue(view.scripts.contains(CodeLayout.TOGGLE))
            assertFalse(WrapTransition.pending(view))
        } finally {
            zoom.close()
            view.destroy()
        }
    }
}
