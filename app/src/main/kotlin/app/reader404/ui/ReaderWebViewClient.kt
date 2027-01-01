package app.reader404.ui

import android.webkit.WebView
import android.webkit.WebViewClient
import app.reader404.R

/** Scale belongs to the view. A new client is installed on each chapter or ZIM article. */
internal abstract class ReaderWebViewClient : WebViewClient() {
    final override fun onScaleChanged(view: WebView, oldScale: Float, newScale: Float) {
        if (newScale.isFinite() && newScale > 0f) view.setTag(R.id.reader_page_scale, newScale)
    }
}

/** Physical pixels per CSS pixel. At the default viewport WebView may never send a change. */
internal val WebView.pageScale: Float
    get() = getTag(R.id.reader_page_scale) as? Float ?: resources.displayMetrics.density

internal fun WebView.scrollToCss(x: Float, y: Float) {
    val scale = pageScale
    scrollTo(Math.round(x * scale), Math.round(y * scale))
}
