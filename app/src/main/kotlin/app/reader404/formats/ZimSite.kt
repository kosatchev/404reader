package app.reader404.formats

import android.net.Uri
import android.webkit.WebResourceResponse
import androidx.core.net.toUri
import app.reader404.formats.zim.ZimEntry
import app.reader404.formats.zim.ZimException
import app.reader404.reader.ReadingStyle
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import org.jsoup.Jsoup
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Document

/** One non-routable HTTPS origin per renderer. No fallback to a network or filesystem loader. */
internal class ZimSite(
    private val zim: ZimDocument,
    private val indexTitle: String,
    private val previous: String,
    private val next: String,
    @Volatile var style: ReadingStyle?,
) : Closeable {
    private val catalog = zim.catalog
    private val host = "${UUID.randomUUID()}.zim.invalid"
    private val streams = mutableSetOf<Body>()
    @Volatile private var closed = false

    fun owns(uri: Uri): Boolean =
        !closed && uri.scheme == "https" && uri.encodedAuthority == host &&
            uri.toString().length <= 32768 && !uri.toString().contains('\\')

    fun url(key: String, fragment: String = ""): Uri {
        val uri = Uri.Builder().scheme("https").authority(host)
        val offset = catalog.indexOffset(key)
        if (offset != null) uri.path("/").appendQueryParameter("list", offset.toString())
        else {
            val path = if (zim.modern && key.startsWith("C/")) key.substring(2) else key
            uri.encodedPath("/" + Uri.encode(path, "/"))
        }
        if (fragment.isNotEmpty()) uri.fragment(fragment)
        return uri.build()
    }

    private fun index(uri: Uri): String? {
        if (uri.encodedPath != "/") return null
        val offset = uri.getQueryParameter("list") ?: return null
        return "@/$offset".takeIf { catalog.indexOffset(it) != null }
    }

    private fun lookup(uri: Uri): ZimEntry? {
        val raw = uri.encodedPath?.removePrefix("/") ?: return null
        val path = Uri.decode(raw)
        if (!ZimCatalog.valid(path)) return null
        // New archives omit the namespace from relative URLs. Legacy URLs include A/, I/, -/, etc.
        if (zim.modern) catalog.lookup("C/$path")?.let { return it }
        if (path.length >= 2 && path[1] == '/') catalog.lookup(path)?.let { return it }
        return if (!zim.modern) catalog.lookup("A/$path") else null
    }

    /** Resolve redirects before loading so relative resources use the destination's directory. */
    fun page(uri: Uri): String? {
        if (!owns(uri)) return null
        return index(uri) ?: lookup(uri)?.takeIf(ZimCatalog::article)?.let(ZimCatalog::key)
    }

    private fun listing(key: String): Document {
        val start = requireNotNull(catalog.indexOffset(key))
        val dom = Document.createShell("")
        dom.title(indexTitle)
        dom.body().appendElement("h1").text(indexTitle)
        val list = dom.body().appendElement("ul")
        for (entry in catalog.articles(start)) {
            list.appendElement("li").appendElement("a")
                .attr("href", url(ZimCatalog.key(entry)).toString()).text(entry.title().take(512))
        }
        fun link(offset: Long, label: String) {
            dom.body().appendElement("p").appendElement("a")
                .attr("href", url("@/$offset").toString()).text(label)
        }
        if (start > 0) link(start - ZimCatalog.WINDOW, previous)
        if (start + ZimCatalog.WINDOW < zim.entryCount) link(start + ZimCatalog.WINDOW, next)
        return dom
    }

    private fun html(dom: Document): WebResourceResponse {
        dom.outputSettings().prettyPrint(false)
        dom.select("base,script,iframe,frame,frameset,object,embed,applet,meta[http-equiv],meta[charset],link:not([rel=stylesheet])").remove()
        dom.select("form").unwrap()
        for (link in dom.select("a,area")) {
            link.removeAttr("target").removeAttr("ping").removeAttr("download")
            val href = link.attr("href").trim()
            when {
                href.startsWith('#') -> link.attr("href", "?anchor$href")
                href.startsWith("//") || href.contains('\\') || href.any { it < ' ' } ||
                    href.toUri().let { it.isAbsolute && !owns(it) } -> link.removeAttr("href")
            }
        }
        dom.head().prependElement("meta").attr("charset", "UTF-8")
        if (dom.head().selectFirst("meta[name=viewport]") == null)
            dom.head().appendElement("meta").attr("name", "viewport").attr("content", "width=device-width, initial-scale=1")
        // A style element takes raw CSS. Text nodes escape child selectors as &gt;.
        dom.head().appendElement("style").appendChild(DataNode(ARTICLE_CSS))
        style?.apply(dom)
        return response("text/html", dom.outerHtml().byteInputStream())
    }

    fun intercept(uri: Uri, main: Boolean, method: String): WebResourceResponse {
        if (method != "GET" || !owns(uri)) return denied(403)
        try {
            if (main) index(uri)?.let { return html(listing(it)) }
            val entry = lookup(uri) ?: return denied(404)
            val mime = ZimCatalog.mime(entry)
            val article = ZimCatalog.article(entry)
            if (main != article || !main && mime !in RESOURCES) return denied(403)
            val limit = if (article || mime == "text/css") 4L shl 20 else 16L shl 20
            val blob = zim.resource(entry.namespace(), entry.path(), limit) ?: return denied(404)
            if (article) {
                val dom = blob.use { Jsoup.parse(it, "UTF-8", "") }
                if (dom.title().isBlank()) dom.title(entry.title())
                return html(dom)
            }
            return synchronized(streams) {
                if (closed) {
                    blob.close()
                    denied(403)
                } else response(mime, Body(blob).also(streams::add))
            }
        } catch (_: SecurityException) {
            return denied(403)
        } catch (error: IOException) {
            val limited = (error as? ZimException)?.reason() == ZimException.Reason.LIMIT || error.message == "zim_limit"
            return denied(if (limited) 413 else 404)
        } catch (_: RuntimeException) {
            return denied(404)
        }
    }

    private inner class Body(source: InputStream) : FilterInputStream(source) {
        override fun close() {
            if (synchronized(streams) { streams.remove(this) }) super.close()
        }
    }

    override fun close() {
        closed = true
        synchronized(streams) { streams.toList() }.forEach { it.close() }
    }

    companion object {
        // Infobox row labels can reserve most of a phone's width. Keep data tables scrollable.
        private val ARTICLE_CSS = """
            img, video, svg { max-width: 100%; height: auto }
            body { overflow-wrap: anywhere }
            div.navbox { box-sizing: border-box; max-width: 100%; overflow-x: auto }
            @media (max-width: 640px) {
                table.infobox, table.wikitable, figure.noresize {
                    box-sizing: border-box;
                    float: none !important;
                    margin-left: 0 !important;
                    margin-right: 0 !important;
                    min-width: 0 !important;
                    max-width: 100% !important;
                }
                table.wikitable:not([hidden]), figure.noresize:not([hidden]) { display: block; overflow-x: auto }
                /* Image map coordinates are in pixels of the unscaled illustration. */
                figure.noresize img[usemap] { max-width: none }
                figure.noresize > figcaption:not([hidden]) { display: block; position: sticky; left: 0 }
                table.infobox:not([hidden]) { display: table; table-layout: fixed; width: 100% !important }
                table.infobox th, table.infobox td {
                    min-width: 0 !important;
                    width: auto !important;
                    overflow-wrap: break-word;
                    overflow-wrap: anywhere;
                }
                table.infobox div { min-width: 0; max-width: 100%; box-sizing: border-box }
                table.infobox .nowrap, .mw-references .nowrap { white-space: normal !important }
            }
        """.trimIndent()

        private val RESOURCES = setOf(
            "text/css", "image/png", "image/jpeg", "image/gif", "image/webp", "image/svg+xml",
            "image/avif", "image/bmp", "image/x-icon", "image/vnd.microsoft.icon",
            "font/woff", "font/woff2", "font/ttf", "font/otf", "application/font-woff",
            "application/x-font-woff", "application/x-font-ttf", "application/vnd.ms-fontobject",
        )
        private val HEADERS = mapOf(
            "Cache-Control" to "no-store",
            "Content-Security-Policy" to "default-src 'none'; script-src 'none'; style-src 'self' 'unsafe-inline'; " +
                "img-src 'self' data:; font-src 'self' data:; base-uri 'none'; form-action 'none'; frame-src 'none'",
            "Referrer-Policy" to "no-referrer",
            "X-Content-Type-Options" to "nosniff",
        )

        private fun response(mime: String, data: InputStream) =
            WebResourceResponse(mime, if (mime.startsWith("text/")) "UTF-8" else null,
                200, "OK", HEADERS, data)

        fun denied(status: Int) = WebResourceResponse("text/plain", "UTF-8", status,
            when (status) {
                403 -> "Forbidden"
                413 -> "Content Too Large"
                else -> "Not Found"
            }, HEADERS, ByteArrayInputStream(ByteArray(0)))
    }
}
