package app.reader404.ui

import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView

/** Reading and nonvisual indexing must resolve the same document under the same browser policy. */
internal object ReaderWebSettings {
    fun apply(view: WebView, network: Boolean, inspector: Boolean = false, fileAccess: Boolean = false) {
        view.settings.apply {
            blockNetworkLoads = inspector || !network
            javaScriptEnabled = !inspector
            domStorageEnabled = !inspector
            allowContentAccess = false
            allowFileAccess = !inspector && fileAccess
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = if (network) WebSettings.MIXED_CONTENT_ALWAYS_ALLOW else WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            useWideViewPort = false
            loadWithOverviewMode = false
            layoutAlgorithm = if (inspector) WebSettings.LayoutAlgorithm.NORMAL else WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
            safeBrowsingEnabled = true
            if (Build.VERSION.SDK_INT >= 33) isAlgorithmicDarkeningAllowed = false
            else if (Build.VERSION.SDK_INT >= 29) forceDark = WebSettings.FORCE_DARK_OFF
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
    }
}
