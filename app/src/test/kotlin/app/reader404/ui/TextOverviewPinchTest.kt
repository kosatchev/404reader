package app.reader404.ui

import android.view.MotionEvent
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import app.reader404.reader.PageLayouts
import app.reader404.reader.PageZoom
import app.reader404.reader.ZoomSettings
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
internal class TextOverviewPinchTest {
    /** Only the native/JS protocol is simulated here; real DOM rendering has separate browser/device checks. */
    private class Browser : WebView(ApplicationProvider.getApplicationContext()) {
        var grid = false
        var columns = 3
        var entries = 0
        var continuous = false
        override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            if (script.contains("Screen-sized slices")) continuous = true
            Regex("ReaderPages.initialColumns=(\\d+)").find(script)?.let { columns = it.groupValues[1].toInt() }
            Regex("JSON.stringify\\(ReaderPages.beginOverviewPinch\\((\\d+),(true|false),").find(script)?.let {
                if (it.groupValues[2] == "false") { columns = it.groupValues[1].toInt(); entries++ }
                grid = true
            }
            Regex("JSON.stringify\\(ReaderPages.finishOverviewPinch\\((\\d+)\\)").find(script)?.let {
                val target = it.groupValues[1].toInt()
                grid = target != 0
                if (target > 0) columns = target
            }
            if (script.contains("document.elementFromPoint") && callback != null) { callback.onReceiveValue("false"); return }
            callback?.onReceiveValue("{\"page\":40,\"count\":200,\"overview\":$grid,\"columns\":$columns,\"position\":{\"anchor\":\"75\",\"offset\":0.4,\"ratio\":0.2}}")
        }
    }

    private fun gestures() {
        for (paged in listOf(true, false)) for (width in listOf(360, 800)) {
            val view = Browser()
            val density = view.resources.displayMetrics.density
            Shadow.directlyOn<Boolean, android.view.View>(view, android.view.View::class.java, "setFrame",
                ClassParameter.from(Int::class.javaPrimitiveType, 0), ClassParameter.from(Int::class.javaPrimitiveType, 0),
                ClassParameter.from(Int::class.javaPrimitiveType, (width * density).toInt()),
                ClassParameter.from(Int::class.javaPrimitiveType, (640 * density).toInt()))
            view.settings.javaScriptEnabled = true
            val prefs = PageZoom.preferences(view.context)
            prefs.edit().clear().putString(PageLayouts.KEY, "grid2,grid3,grid4,grid5").commit()
            val pages = TextPages(view, { paged }, { fail("No chapter navigation") }, {})
            val zoom = TextZoomController(view, true) {}
            zoom.pages = pages
            pages.ready(DocRef("file:///pinch.txt")); pages.refresh()
            var clock = 100L
            fun event(action: Int, span: Float, count: Int, time: Long) {
                val properties = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
                val coords = Array(count) { i -> MotionEvent.PointerCoords().apply {
                    x = (width / 2f + (if (i == 0) -span else span) / 2) * density
                    y = 320 * density; pressure = 1f; size = 1f
                } }
                val e = MotionEvent.obtain(clock, time, action, count, properties, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
                try { pages.touch(e); zoom.touch(e) } finally { e.recycle() }
            }
            fun pinch(vararg spans: Float, cancel: Boolean = false) {
                event(MotionEvent.ACTION_DOWN, 240f, 1, clock)
                event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 240f, 2, clock + 20)
                event(MotionEvent.ACTION_MOVE, 200f, 2, clock + 40)
                spans.forEachIndexed { i, span -> event(MotionEvent.ACTION_MOVE, span, 2, clock + 60 + i * 20) }
                val end = spans.lastOrNull() ?: 200f
                event(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), end, 2, clock + 400)
                event(MotionEvent.ACTION_UP, end, 1, clock + 420)
                assertFalse(zoom.scaling)
                clock += 1000
            }
            try {
                assertEquals(!paged, view.continuous)
                pinch(10f)
                assertEquals(50, view.settings.textZoom)
                assertFalse(pages.overview)
                assertEquals(0, view.entries)
                pinch(137f)
                assertFalse(pages.overview)
                pinch(10f, 200f)
                assertFalse(pages.overview)
                pinch(136f, cancel = true)
                assertFalse(pages.overview)
                pinch(136f)
                assertTrue(pages.overview)
                assertEquals(2, pages.columns)
                for (expected in listOf(3, 4, 5, 5)) {
                    pinch(5f)
                    assertTrue(pages.overview); assertEquals(expected, pages.columns)
                    assertEquals(50, view.settings.textZoom)
                }
                for (expected in listOf(4, 3, 2)) {
                    pinch(1000f)
                    assertTrue(pages.overview); assertEquals(expected, pages.columns)
                }
                pinch(1000f)
                assertFalse(pages.overview)
                assertEquals(50, view.settings.textZoom)
                pinch(280f)
                assertFalse(pages.overview)
                assertEquals(70, view.settings.textZoom)
                val position = DocRef("file:///pinch.txt")
                pages.savePosition(position)
                assertEquals("75", position.bookAnchor)
                assertEquals(.4f, position.bookOffset, .0001f)
            } finally { zoom.close(); pages.close(); view.destroy() }
        }
    }
    @Test @Config(qualifiers = "mdpi") fun minimumTypographyAndOneStepLayoutsAtMdpi() = gestures()
    @Test @Config(qualifiers = "xhdpi") fun minimumTypographyAndOneStepLayoutsAtXhdpi() = gestures()
}
