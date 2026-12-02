package app.reader404.formats

import app.reader404.reader.AppPalette

import android.content.Context
import android.net.Uri
import android.webkit.*
import java.io.IOException
import org.jsoup.nodes.Document

/** Only packaged nonce-authorized scripts execute; document pages have no Java bridge. */
internal object MarkdownAssets {
    const val ORIGIN = "https://markdown.reader404.invalid/"
    const val EXPANDED_URL = "https://inspector.reader404.invalid/expanded.html"

    @JvmStatic
    fun owns(uri: Uri): Boolean = uri.scheme == "https" && uri.host == "markdown.reader404.invalid"

    @JvmStatic
    fun intercept(context: Context, uri: Uri): WebResourceResponse {
        try {
            if (!owns(uri)) return SiteServer.denied()
            val path = uri.path ?: return SiteServer.denied()
            if (
                !path.matches(Regex("/[a-zA-Z0-9_./-]+")) ||
                    ".." in path.split('/') ||
                    !path.matches(Regex(".*\\.(js|css|woff2?|ttf)$"))
            )
                return SiteServer.denied()
            val mime =
                when {
                    path.endsWith(".js") -> "application/javascript"
                    path.endsWith(".css") -> "text/css"
                    path.endsWith(".ttf") -> "font/ttf"
                    path.endsWith(".woff2") -> "font/woff2"
                    else -> "font/woff"
                }
            return WebResourceResponse(
                mime,
                if (mime.startsWith("font/")) null else "UTF-8",
                200,
                "OK",
                mapOf(
                    "Access-Control-Allow-Origin" to "*",
                    "Cache-Control" to "max-age=86400",
                    "X-Content-Type-Options" to "nosniff",
                ),
                context.assets.open("md" + path),
            )
        } catch (_: IOException) {
            return SiteServer.denied()
        }
    }

    @JvmStatic
    fun decorate(doc: Document, book: BookContent) {
        doc.select("html").attr("lang", book.readerLanguage)
        doc.body().addClass("reader-md")
        for (file in listOf("katex/katex.min.css", "reader.css")) doc.head()
            .appendElement("link")
            .attr("rel", "stylesheet")
            .attr("href", ORIGIN + file)
        for (file in
            listOf("katex/katex.min.js", "mermaid.min.js", "highlight.min.js", "reader.js")) doc
            .head()
            .appendElement("script")
            .attr("nonce", book.readerNonce)
            .attr("src", ORIGIN + file)
            .attr("defer", "")
    }

    @JvmStatic
    fun css(palette: AppPalette): String {
        val dark = palette.dark()
        return "body{--md-dark:" +
            (if (dark) 1 else 0) +
            ";--md-accent:" +
            AppPalette.css(palette.accent) +
            ";--md-code-bg:" +
            AppPalette.css(palette.codeBackground) +
            ";--md-code-fg:" +
            AppPalette.css(palette.codeText) +
            ";--md-border:" +
            AppPalette.css(palette.outline) +
            ";--md-token:" +
            AppPalette.css(palette.codeToken) +
            ";--md-string:" +
            (if (dark) "#A8D8B0" else "#387044") +
            ";--md-number:" +
            (if (dark) "#E4BC85" else "#9B581A") +
            "}"
    }



    @JvmStatic
    fun expandedDocument(html: String, palette: AppPalette): String =
        "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport'" +
            " content='width=device-width,initial-scale=1,minimum-scale=0.1,maximum-scale=16,user-scalable=yes'><link" +
            " rel='stylesheet' href='" +
            ORIGIN +
            "katex/katex.min.css'>" +
            "<link rel='stylesheet' href='" +
            ORIGIN +
            "reader.css'><style>" +
            "body{margin:16px;background:" +
            AppPalette.css(palette.background) +
            ";color:" +
            AppPalette.css(palette.foreground) +
            ";width:max-content;min-width:calc(100% - 32px);font:18px/1.5 sans-serif}" +
            "table{border-collapse:collapse;table-layout:auto;width:max-content;max-width:none}" +
            "th,td{border:1px solid " +
            AppPalette.css(palette.outline) +
            ";padding:.6em;min-width:7em;max-width:24em;overflow-wrap:anywhere}" +
            "svg{max-width:none!important}.katex{white-space:nowrap}.katex-display{text-align:left}" +
            css(palette) +
            "</style></head><body class='reader-md'>" +
            html +
            "</body></html>"
}
