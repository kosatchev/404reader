package app.reader404.ui

import app.reader404.formats.SiteServer

import android.net.Uri
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream

/** Serve one in-memory inspector document, without network or file access. */
internal class SourceViewClient(
    private val html: ByteArray,
    private val onReady: Runnable,
    private val onError: Runnable,
) : WebViewClient() {
    @Volatile private var served = false
    private var failed = false
    private var completed = false

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        true

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse {
        if (!request.isForMainFrame || request.method != "GET" || !document(request.url.toString()))
            return SiteServer.denied()
        val headers =
            mapOf(
                "Cache-Control" to "no-store",
                "X-Content-Type-Options" to "nosniff",
                "Content-Security-Policy" to
                    "default-src 'none'; script-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
            )
        served = true
        return WebResourceResponse(
            "text/html",
            "UTF-8",
            200,
            "OK",
            headers,
            ByteArrayInputStream(html),
        )
    }

    override fun onPageFinished(view: WebView, url: String?) {
        if (served && !failed && !completed && document(url)) {
            completed = true
            onReady.run()
        }
    }

    private fun fail() {
        if (!failed) {
            failed = true
            onError.run()
        }
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
    ) {
        if (request.isForMainFrame) fail()
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        response: WebResourceResponse,
    ) {
        if (request.isForMainFrame) fail()
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
        fail()
    }

    companion object {
        const val DOCUMENT_URL = "https://inspector.reader404.invalid/source.html"

        private fun document(url: String?): Boolean =
            url != null &&
                DOCUMENT_URL == Uri.parse(url).buildUpon().fragment(null).build().toString()
    }
}
