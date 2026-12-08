package app.reader404.ui

import android.os.Looper
import android.webkit.ValueCallback
import android.webkit.WebView
import app.reader404.reader.BookSearchFixture
import java.time.Duration
import org.robolectric.Shadows
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** Robolectric records scripts without executing the DOM or invoking their callbacks.
 * UI tests supply the rendered-text boundary explicitly; browser/device tests exercise it.
 */
internal object HeadlessBookSearch {
    @Implements(WebView::class)
    class Browser : ChmActivityTest.ScaledWeb() {
        @Implementation override fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
            super.evaluateJavascript(script, callback)
            if (script.contains("ReaderTextFind.count(")) callback?.onReceiveValue("{\"ready\":false,\"total\":0}")
        }
    }

    @JvmStatic fun prepare(reader: BookReaderSession) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        reader.searchModel.configure(BookSearchFixture.source(reader.book))
    }

    @JvmStatic fun advanceQuery() = Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
}
