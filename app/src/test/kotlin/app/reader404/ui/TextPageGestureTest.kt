package app.reader404.ui

import android.animation.ValueAnimator
import android.view.MotionEvent
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import app.reader404.storage.DocRef
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class TextPageGestureTest {
    private class TextView : WebView(ApplicationProvider.getApplicationContext()) {
        var current = 1
        var blocked = false
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            if (callback == null) return
            if (script.contains("document.elementFromPoint")) { callback.onReceiveValue(blocked.toString()); return }
            Regex("ReaderPages\\.go\\((\\d+)\\)").find(script)?.let { current = it.groupValues[1].toInt() }
            callback.onReceiveValue("{\"page\":$current,\"count\":3}")
        }
    }

    private fun gestures() {
        val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
        setter.invoke(null, 0f)
        try {
            for (width in listOf(240, 800)) for (kind in listOf("short", "slow", "fast", "pause", "vertical", "blocked", "cancel")) {
                val view = TextView()
                view.settings.javaScriptEnabled = true
                val density = view.resources.displayMetrics.density
                // The headless WebView provider has no view delegate to apply setFrame.
                Shadow.directlyOn<Boolean, android.view.View>(view, android.view.View::class.java, "setFrame",
                    ClassParameter.from(Int::class.javaPrimitiveType, 0), ClassParameter.from(Int::class.javaPrimitiveType, 0),
                    ClassParameter.from(Int::class.javaPrimitiveType, (width * density).toInt()),
                    ClassParameter.from(Int::class.javaPrimitiveType, (600 * density).toInt()))
                val pages = TextPages(view, { true }, { fail("No chapter boundary expected") }, {})
                try {
                    pages.ready(DocRef("file:///gesture.txt")); pages.refresh()
                    assertEquals((width * density).toInt(), view.width)
                    view.blocked = kind == "blocked"
                    fun event(action: Int, x: Float, y: Float = 200f, time: Long) {
                        val e = MotionEvent.obtain(100, time, action, x * density, y * density, 0)
                        try { pages.touch(e) } finally { e.recycle() }
                    }
                    event(MotionEvent.ACTION_DOWN, 200f, time = 100)
                    val travel = if (kind == "slow") 96f else 60f
                    if (kind == "vertical") event(MotionEvent.ACTION_MOVE, 199f, 240f, 110)
                    for (i in 1..3) event(MotionEvent.ACTION_MOVE, 200f - travel * i / 3,
                        if (kind == "vertical") 280f else 200f, 100L + 20 * i)
                    event(if (kind == "cancel") MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP,
                        200f - travel, if (kind == "vertical") 280f else 200f,
                        if (kind == "fast") 170 else 400)
                    assertEquals("$kind, ${width}dp", if (kind in listOf("slow", "fast")) 2 else 1, pages.page)
                } finally { pages.close(); view.destroy() }
            }
        } finally { setter.invoke(null, 1f) }
    }
    @Test @Config(qualifiers = "mdpi") fun textPageGesturesAtMdpi() = gestures()
    @Test @Config(qualifiers = "xhdpi") fun textPageGesturesAtXhdpi() = gestures()
}
