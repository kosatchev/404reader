package app.reader404.formats

import android.content.Context
import android.net.Uri
import java.io.InputStream
import app.reader404.reader.DocumentKind

/** Identical rendered markup, local resources and CSP for reading and search. */
internal class BookResources(
    private val context: Context,
    private val book: BookContent,
    private val network: () -> Boolean,
    private val javascript: () -> Boolean,
    private val image: (String, Uri, InputStream) -> InputStream = { _, _, data -> data },
    private val presentation: () -> BookContent.Presentation = { book.presentation() },
) {
    fun intercept(uri: android.net.Uri): android.webkit.WebResourceResponse? {
        try {
            if (book.format.equals("md") && MarkdownAssets.owns(uri))
                return MarkdownAssets.intercept(context, uri)
            if (!book.host.equals(uri.getHost()) || !"https".equals(uri.getScheme())) {
                if (mutableListOf<String>("data", "blob").contains(uri.getScheme())) return null
                if (
                    mutableListOf<String>("http", "https").contains(uri.getScheme()) &&
                        network()
                )
                    return null
                return SiteServer.denied()
            }
            val target = book.target(uri.toString(), "/")
            if (target == null || book.entry(target.path) == null)
                return android.webkit.WebResourceResponse(
                    "text/plain",
                    "UTF-8",
                    404,
                    "Not found",
                    java.util.Collections.singletonMap<String, String>("Cache-Control", "no-store"),
                    java.io.ByteArrayInputStream(ByteArray(0)),
                )
            var mime = book.mime(target.path)
            var encoding: String? = null
            var data: java.io.InputStream
            if (book.isPage(target.path) && !DocumentKind.extension(target.path).equals("txt")) {
                mime = "text/html"
                encoding = "UTF-8"
                data =
                    java.io.ByteArrayInputStream(
                        book
                            .renderedHtml(target.path, presentation())
                            .toByteArray(java.nio.charset.StandardCharsets.UTF_8)
                    )
            } else if (
                mime.startsWith("text/") ||
                    mime.contains("xml") ||
                    mime.contains("javascript") ||
                    mime.contains("json")
            ) {
                encoding = "UTF-8"
                data =
                    java.io.ByteArrayInputStream(
                        book
                            .decode(book.read(target.path, BookContent.HTML_LIMIT))
                            .toByteArray(java.nio.charset.StandardCharsets.UTF_8)
                    )
            } else data = book.stream(target.path)
            if (mime.startsWith("image/")) data = image(target.path, uri, data)
            val headers = java.util.HashMap<String, String>()
            headers.put("Cache-Control", "no-store")
            headers.put("X-Content-Type-Options", "nosniff")
            val remote = if (network()) " http: https:" else ""
            headers.put(
                "Content-Security-Policy",
                ("default-src 'self' data: blob: 'unsafe-inline' 'unsafe-eval'" +
                    remote +
                    (if (book.format.equals("md"))
                        (";script-src 'nonce-" +
                            book.readerNonce +
                            "';style-src 'self' 'unsafe-inline' " +
                            MarkdownAssets.ORIGIN +
                            remote +
                            ";font-src 'self' " +
                            MarkdownAssets.ORIGIN +
                            ";connect-src 'none'")
                    else if (
                        !book.format.equals("chm") || !javascript()
                    )
                        "; script-src 'none'"
                    else "") +
                    "; object-src 'none'; base-uri 'self'; form-action 'none'; worker-src 'none'"),
            )
            return android.webkit.WebResourceResponse(mime, encoding, 200, "OK", headers, data)
        } catch (failure: java.lang.Exception) {
            return SiteServer.denied()
        } catch (failure: java.lang.OutOfMemoryError) {
            return SiteServer.denied()
        }
    }

}
