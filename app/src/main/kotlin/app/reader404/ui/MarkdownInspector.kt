package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.BookContent
import app.reader404.formats.CodeRenderer
import app.reader404.formats.CodeStyles
import app.reader404.formats.MarkdownAssets

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.net.http.SslError
import android.webkit.*
import java.io.ByteArrayInputStream
import java.util.Locale
import org.json.JSONObject
import org.jsoup.Jsoup

internal object MarkdownInspector {
    @JvmStatic
    fun prompt(
        reader: BookReaderSession,
        url: String?,
        message: String?,
        payload: String?,
        result: JsPromptResult,
    ): Boolean {
        if (message != "reader404-md-v1") return false
        result.confirm("")
        if (url == null) return true
        val current = reader.app.current ?: return true
        if (
            reader.closed ||
                reader.app.screen != "home" ||
                reader.book.format != "md" ||
                reader.book.host != Uri.parse(url).host ||
                (current.chmPath != Uri.parse(url).path &&
                    !(reader.scrollMode && Uri.parse(url).path in reader.book.chapters))
        )
            return true
        val token = reader.loadToken
        try {
            require(payload != null && payload.length <= 1_500_000)
            val data = JSONObject(payload)
            val action = data.optString("action")
            val id = data.optString("id")
            val source = data.optString("source")
            val html = data.optString("html")
            if (!id.matches(Regex("[0-9]{1,6}")) || action !in setOf("open", "copy")) return true
            if (source.length > 262144 || html.length > 1024 * 1024) {
                reader.app.toast(R.string.md_block_limit)
                return true
            }
            reader.app.main.post {
                if (reader.active() && token == reader.loadToken) {
                    if (action == "copy") {
                        (reader.app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                            .setPrimaryClip(ClipData.newPlainText("404reader", source))
                        reader.app.toast(R.string.copied)
                    } else viewer(reader, source, html, data.optString("kind"))
                }
            }
        } catch (_: Exception) {
            reader.app.toast(R.string.open_error)
        }
        return true
    }

    @JvmStatic
    fun expandedClient(app: MainActivity, document: ByteArray, code: Boolean = false): WebViewClient =
        object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                if (code && url == MarkdownAssets.EXPANDED_URL) CodeLayout.restore(view)
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse {
                if (
                    request.url.toString() == MarkdownAssets.EXPANDED_URL &&
                        request.isForMainFrame &&
                        request.method == "GET"
                )
                    return WebResourceResponse(
                        "text/html",
                        "UTF-8",
                        200,
                        "OK",
                        mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
                        ByteArrayInputStream(document),
                    )
                return MarkdownAssets.intercept(app, request.url)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean =
                !(request.isForMainFrame &&
                    request.url.toString() == MarkdownAssets.EXPANDED_URL &&
                    request.method == "GET")

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: SslError,
            ) {
                handler.cancel()
            }
        }

    @JvmStatic
    @JvmOverloads
    fun viewer(reader: BookReaderSession, source: String, html: String, kind: String = "") {
        val app = reader.app
        reader.dismissDialog()
        reader.inspector?.takeIf { it.isShowing }?.dismiss()
        val safe = Jsoup.parseBodyFragment(html)
        safe.select("script,iframe,object,embed,form,base,link,meta").remove()
        for (element in safe.allElements) for (attribute in
            element.attributes().asList().toList()) {
            if (
                attribute.key.lowercase(Locale.ROOT).startsWith("on") ||
                    attribute.key.equals("srcdoc", ignoreCase = true) ||
                    attribute.value
                        .trim { it <= ' ' }
                        .lowercase(Locale.ROOT)
                        .startsWith("javascript:")
            )
                element.removeAttr(attribute.key)
        }
        for (svg in safe.select("svg")) {
            val box = svg.attr("viewBox").trim { it <= ' ' }.split(Regex("[ ,]+"))
            if (box.size == 4)
                try {
                    val width = minOf(8192f, maxOf(1f, box[2].toFloat()))
                    val height = minOf(8192f, maxOf(1f, box[3].toFloat()))
                    svg.attr("width", width.toString())
                        .attr("height", height.toString())
                        .attr(
                            "style",
                            "width:" + width + "px;height:" + height + "px;max-width:none",
                        )
                } catch (_: NumberFormatException) {}
        }
        BookContent.prepareImageMotion(safe)
        val web = EnergyWebView(app, app.webPower)
        web.setOnLongClickListener { app.display.active() }
        web.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = false
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, progress: Int) { web.progress(progress) }
            override fun onJsPrompt(view: WebView, url: String, message: String,
                defaultValue: String, result: JsPromptResult): Boolean = web.prompt(message, defaultValue, result)
        }
        web.setBackgroundColor(ReadingThemeUi.palette(app).background)
        web.webViewClient =
            object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse = MarkdownAssets.intercept(app, request.url)

                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean = true
            }
        val raw = EnergyWebView(app, app.webPower)
        app.configure(raw, true)
        val codeDocument =
            try {
                CodeRenderer.render(source, ReadingThemeUi.palette(app)).toByteArray(Charsets.UTF_8)
            } catch (_: Exception) {
                raw.destroy()
                web.destroy()
                app.toast(R.string.md_block_limit)
                return
            }
        raw.webViewClient = SourceViewClient(codeDocument, { CodeLayout.restore(raw) }, { app.toast(R.string.open_error) })
        raw.loadUrl(SourceViewClient.DOCUMENT_URL)
        val dialog = MarkdownInspectorDialog(app, web, raw, source)
        reader.inspector = dialog
        dialog.show()
        dialog.window?.setLayout(-1, -1)
        var document =
            if (kind == "code") {
                web.settings.javaScriptEnabled = true
                if (safe.select("code.hljs").isEmpty()) codeDocument.toString(Charsets.UTF_8)
                else
                    MarkdownAssets.expandedDocument(
                            "<section class='md-code'>" + safe.body().html() + "</section>",
                            ReadingThemeUi.palette(app),
                        )
                        .replace("</style>", CodeStyles.CSS + "</style>")
            } else MarkdownAssets.expandedDocument(safe.body().html(), ReadingThemeUi.palette(app))
        document =
            document.replace(
                "<head>",
                "<head><meta http-equiv='Content-Security-Policy' content=\"default-src 'none';" +
                    " script-src 'none'; style-src 'unsafe-inline' " +
                    MarkdownAssets.ORIGIN +
                    ";font-src " +
                    MarkdownAssets.ORIGIN +
                    ";img-src data:\">",
            )
        web.webViewClient = expandedClient(app, document.toByteArray(Charsets.UTF_8), kind == "code")
        web.loadUrl(MarkdownAssets.EXPANDED_URL)
    }

}
