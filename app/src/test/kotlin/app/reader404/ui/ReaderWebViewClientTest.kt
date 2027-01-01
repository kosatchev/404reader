package app.reader404.ui

import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], qualifiers = "xhdpi")
class ReaderWebViewClientTest {
    @Test
    fun pageScaleSurvivesNavigationAndIsIndependentOfTheInspector() {
        val page = WebView(ApplicationProvider.getApplicationContext())
        val source = WebView(page.context)
        try {
            page.webViewClient = object : ReaderWebViewClient() {}
            source.webViewClient = SourceViewClient(byteArrayOf(), {}, {})
            assertEquals(2f, page.pageScale, 0f)
            page.scrollToCss(3f, 27f)
            assertEquals(54, page.scrollY)
            page.webViewClient.onScaleChanged(page, 2f, 1.5f)
            page.webViewClient = object : ReaderWebViewClient() {}
            for (invalid in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
                page.webViewClient.onScaleChanged(page, 1.5f, invalid)
            }
            source.webViewClient.onScaleChanged(source, 2f, 3f)
            page.scrollToCss(4f, 30f)
            source.scrollToCss(4f, 30f)
            assertEquals(6, page.scrollX)
            assertEquals(45, page.scrollY)
            assertEquals(90, source.scrollY)
        } finally {
            source.destroy()
            page.destroy()
        }
    }
}
