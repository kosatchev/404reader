package app.reader404.formats

import app.reader404.reader.WebAccess
import app.reader404.reader.DocumentKind
import app.reader404.reader.DocumentLoader
import app.reader404.reader.ReadingStyle
import app.reader404.storage.DocRef
import app.reader404.storage.SafePaths
import app.reader404.storage.StorageAccess

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.*
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Serves only user-granted trees and the selected standalone URI. No JavaScript bridge. */
internal class SiteServer(@JvmField val storage: StorageAccess) {
    @JvmField val trees = ConcurrentHashMap<String, String>()
    @Volatile @JvmField var single: DocRef? = null
    @Volatile @JvmField var access = WebAccess()
    @Volatile @JvmField var readingStyle: ReadingStyle? = null
    @Volatile @JvmField var archiveFile = ""
    @Volatile @JvmField var missingLocal: Runnable? = null

    fun url(ref: DocRef): String {
        if (ref.uri.startsWith("http:") || ref.uri.startsWith("https:")) return ref.uri
        val host =
            if (ref.tree.isEmpty()) {
                single = ref.copy()
                "single" + SUFFIX
            } else treeHost(ref.tree).also { trees[it] = ref.tree }
        val path = if (ref.tree.isEmpty()) ref.name else ref.path
        return Uri.Builder()
            .scheme("https")
            .authority(host)
            .encodedPath("/" + Uri.encode(path, "/"))
            .fragment(ref.fragment.ifEmpty { null })
            .build()
            .toString()
    }

    fun internal(uri: Uri): Boolean = uri.host?.endsWith(SUFFIX) == true

    @Throws(IOException::class)
    fun reference(uri: Uri): DocRef {
        val path = SafePaths.normalize(uri.path ?: "")
        val ref =
            if ("single" + SUFFIX == uri.host) {
                val selected = single
                if (selected == null || path != selected.name) {
                    missingLocal?.run()
                    throw FileNotFoundException()
                }
                selected.copy()
            } else {
                val tree = uri.host?.let { trees[it] } ?: throw FileNotFoundException()
                val resolved = storage.resolve(tree, path)
                DocRef(resolved.toString()).apply {
                    this.tree = tree
                    this.path = path
                    name = storage.name(resolved)
                    mime = storage.mime(resolved)
                }
            }
        ref.fragment = uri.fragment ?: ""
        return ref
    }

    fun intercept(uri: Uri): WebResourceResponse? {
        try {
            if (internal(uri)) {
                val ref = reference(uri)
                val document = Uri.parse(ref.uri)
                var mime = DocumentKind.mime(ref.name)
                if (mime == "application/octet-stream" && ref.mime.isNotEmpty()) mime = ref.mime
                var encoding: String? = null
                var source = storage.open(document)
                val theme = readingStyle
                if (theme != null && (mime == "text/html" || mime == "application/xhtml+xml")) {
                    try {
                        val original = TextCodec.read(source, BookContent.HTML_LIMIT)
                        source =
                            ByteArrayInputStream(
                                theme.html(TextCodec.decode(original)).toByteArray(Charsets.UTF_8)
                            )
                        encoding = "UTF-8"
                        mime = "text/html"
                    } catch (_: IOException) {
                        // Large authored pages are styled in their existing DOM.
                        source = storage.open(document)
                    }
                }
                if (
                    encoding == null &&
                        (mime.startsWith("text/") ||
                            mime.contains("xml") ||
                            mime.contains("json") ||
                            mime.contains("javascript"))
                ) {
                    val buffered = BufferedInputStream(source)
                    buffered.mark(8192)
                    val head = DocumentLoader.readHead(buffered, 8192)
                    buffered.reset()
                    encoding = TextCodec.encoding(head)
                    source = buffered
                }
                val headers = HashMap<String, String>()
                headers["Cache-Control"] = "no-store"
                headers["X-Content-Type-Options"] = "nosniff"
                if (!access.enabled)
                    headers["Content-Security-Policy"] =
                        "default-src 'self' data: blob: 'unsafe-inline' 'unsafe-eval'; connect-src 'none';" +
                            " worker-src 'none'; frame-src 'self' data: blob:; form-action 'none'; base-uri 'self'"
                else if (access.internet != access.local)
                    // WebView does not pass WebSocket handshakes through shouldInterceptRequest.
                    headers["Content-Security-Policy"] = "connect-src http: https:; worker-src 'none'"
                return WebResourceResponse(mime, encoding, 200, "OK", headers, source)
            }
            if (uri.scheme == "file") {
                if (archiveFile.isNotEmpty() && archiveFile == uri.path) return null
                return denied()
            }
            if (uri.scheme == "content") return denied()
            if ((uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) && !access.allows(uri))
                return denied()
            return null
        } catch (_: Exception) {
            return denied()
        }
    }

    companion object {
        const val SUFFIX = ".site.reader404.invalid"

        @JvmStatic
        fun treeHost(tree: String): String {
            try {
                val hash =
                    MessageDigest.getInstance("SHA-256").digest(tree.toByteArray(Charsets.UTF_8))
                return buildString {
                    append('t')
                    for (i in 0 until 12) append(String.format(Locale.ROOT, "%02x", hash[i]))
                    append(SUFFIX)
                }
            } catch (failure: Exception) {
                throw IllegalStateException(failure)
            }
        }

        @JvmStatic
        fun denied(): WebResourceResponse =
            WebResourceResponse(
                "text/plain",
                "UTF-8",
                403,
                "Access denied",
                mapOf("Cache-Control" to "no-store"),
                ByteArrayInputStream(ByteArray(0)),
            )
    }
}
