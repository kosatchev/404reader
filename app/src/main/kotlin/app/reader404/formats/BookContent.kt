package app.reader404.formats

import app.reader404.reader.DocumentKind
import app.reader404.reader.DocumentLoader
import app.reader404.reader.ReadingStyle

import android.net.Uri
import java.io.*
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Function
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/** One offline HTML namespace shared by CHM and all reflowable book formats. */
internal abstract class BookContent
@JvmOverloads
@Throws(IOException::class)
constructor(
    file: File,
    name: String,
    @JvmField val format: String,
    preference: Function<String, String?>,
    originalFingerprint: String? = null,
) : AutoCloseable {
    @JvmRecord data class Entry(val path: String, val length: Long)

    @JvmRecord data class Target(val path: String, val fragment: String)

    @JvmRecord data class Topic(val title: String, val target: Target?, val depth: Int)

    @JvmField val fingerprint: String
    @JvmField val host: String
    @JvmField val forcedEncoding: String
    @JvmField val entries = LinkedHashMap<String, Entry>()
    @JvmField val labels = ConcurrentHashMap<String, String>()
    @JvmField val contents = ArrayList<Topic>()
    @JvmField val index = ArrayList<Topic>()
    @JvmField val chapters = ArrayList<String>()
    @JvmField var title = name
    @JvmField var encoding = "windows-1252"
    @JvmField var home = ""
    @JvmField var homeFragment = ""
    @JvmField var author = ""
    @JvmField var cover = ""
    @Volatile @JvmField var readerCss = ""
    @Volatile @JvmField var readerStyle: ReadingStyle? = null
    @JvmField val readerNonce = UUID.randomUUID().toString()
    @JvmField var readerLanguage: String = Locale.getDefault().language
    @Volatile @JvmField var closed = false

    data class Presentation(val css: String, val style: ReadingStyle?, val language: String)
    fun presentation() = Presentation(readerCss, readerStyle, readerLanguage)

    init {
        if (file.length() > DocumentLoader.PDF_LIMIT) throw IOException("book_limit")
        fingerprint =
            originalFingerprint ?: OcrModels.hash(file) { Thread.currentThread().isInterrupted }
        host = "b" + fingerprint.substring(0, 24) + "." + format + ".reader404.invalid"
        forcedEncoding = ChmTextCodec.option(preference.apply(fingerprint))
    }

    private val imageMotion = object : LinkedHashMap<String, app.reader404.media.ImageMotion.Kind>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, app.reader404.media.ImageMotion.Kind>?) = size > 256
    }

    fun inspectImage(path: String, input: InputStream): app.reader404.media.ImageMotion.Probe {
        val known = synchronized(imageMotion) { imageMotion[path] }
        if (known != null) return app.reader404.media.ImageMotion.Probe(input, known)
        return app.reader404.media.ImageMotion.probe(input).also {
            synchronized(imageMotion) { imageMotion[path] = it.kind }
        }
    }

    @Throws(IOException::class) abstract fun read(path: String, limit: Int): ByteArray

    @Throws(IOException::class)
    open fun stream(path: String): InputStream = ByteArrayInputStream(read(path, MEMBER_LIMIT))

    open fun mime(path: String): String = DocumentKind.mime(path)

    open fun isPage(path: String): Boolean = readable(path) || path in chapters

    @Throws(IOException::class) open fun note(target: Target): String? = null

    open fun isNote(target: Target): Boolean = false

    @Throws(IOException::class) open fun decorate(doc: Document, path: String) {}

    abstract override fun close()

    open fun entry(path: String): Entry? = entries[key(path)]

    fun label(path: String): String = labels[key(path)] ?: path.substringAfterLast('/')

    fun firstExtension(extension: String): String =
        entries.values.firstOrNull { DocumentKind.extension(it.path) == extension }?.path ?: ""

    open fun searchChapters(): List<String> = chapters

    open fun searchIdentity(): String =
        fingerprint + ":" + forcedEncoding + if (format == "md") ":markdown-013" else ""

    @Throws(IOException::class)
    open fun decode(bytes: ByteArray): String = ChmTextCodec.decode(bytes, encoding, forcedEncoding)

    @Throws(IOException::class)
    open fun source(path: String): String = decode(read(path, TextCodec.SOURCE_LIMIT))

    @Throws(IOException::class) open fun html(path: String): String = decode(read(path, HTML_LIMIT))

    @Throws(IOException::class)
    fun plainText(path: String): String {
        if (DocumentKind.extension(path) == "txt") return html(path)
        val doc = Jsoup.parse(html(path))
        doc.select("script,style,noscript,object,iframe,[hidden],[aria-hidden=true]").remove()
        for (element in doc.select("[style]")) {
            if (
                element
                    .attr("style")
                    .replace(" ", "")
                    .lowercase(Locale.ROOT)
                    .contains("display:none")
            )
                element.remove()
        }
        return doc.body().text()
    }

    @Throws(IOException::class)
    fun unescape(raw: String): String {
        val result = StringBuilder()
        var i = 0
        while (i < raw.length) {
            if (raw[i] != '%') {
                result.append(raw[i++])
                continue
            }
            val bytes = ByteArrayOutputStream()
            while (i + 2 < raw.length && raw[i] == '%') {
                try {
                    bytes.write(raw.substring(i + 1, i + 3).toInt(16))
                } catch (invalid: NumberFormatException) {
                    throw IOException("chm_path", invalid)
                }
                i += 3
            }
            if (bytes.size() == 0) throw IOException("chm_path")
            val data = bytes.toByteArray()
            result.append(
                try {
                    TextCodec.decode(data, "UTF-8")
                } catch (_: IOException) {
                    ChmTextCodec.decode(data, encoding, forcedEncoding)
                }
            )
        }
        return result.toString()
    }

    @Throws(IOException::class)
    open fun target(address: String, from: String): Target? {
        var raw = address.trim { it <= ' ' }.replace('\\', '/')
        val separator = raw.indexOf("::")
        if (separator >= 0) raw = raw.substring(separator + 2)
        val uri = Uri.parse(raw)
        if (uri.scheme != null) {
            if (uri.scheme != "https" || uri.host != host) return null
        } else if (uri.host != null) return null
        var path = uri.encodedPath?.takeIf { it.isNotEmpty() }?.let(::unescape) ?: from
        if (!path.startsWith("/")) path = from.substring(0, from.lastIndexOf('/') + 1) + path
        path = normalize(path)
        // URL classification must not probe a neighbouring file/provider on the UI thread.
        path = entries[key(path)]?.path ?: path
        return Target(path, uri.encodedFragment?.let(::unescape) ?: "")
    }

    fun url(target: Target): String =
        Uri.Builder()
            .scheme("https")
            .authority(host)
            .path(target.path)
            .fragment(target.fragment.ifEmpty { null })
            .build()
            .toString()

    @Throws(IOException::class)
    @JvmOverloads
    fun renderedHtml(path: String, presentation: Presentation = this.presentation()): String {
        val doc = Jsoup.parse(html(path))
        doc.outputSettings().charset(Charsets.UTF_8).prettyPrint(false)
        doc.select("meta[charset]").attr("charset", "UTF-8")
        for (meta in doc.select("meta[http-equiv]")) {
            if (meta.attr("http-equiv").equals("content-type", ignoreCase = true))
                meta.attr("content", "text/html; charset=UTF-8")
        }
        doc.head().prependElement("meta").attr("charset", "UTF-8")
        doc.select("base").remove()
        doc.select("object[type=application/x-oleobject],object[type=text/sitemap]").remove()
        for (element in doc.allElements) {
            for (attribute in listOf("href", "src", "poster", "data")) {
                if (!element.hasAttr(attribute)) continue
                val value = element.attr(attribute)
                if (!value.contains("::") && !value.contains("\\")) continue
                try {
                    target(value, path)?.let { element.attr(attribute, url(it)) }
                } catch (_: IOException) {
                    element.removeAttr(attribute)
                }
            }
        }
        if (format != "chm") {
            doc.select(
                    "script,iframe,frame,object,embed,form,base,meta[http-equiv=refresh],meta[http-equiv=content-security-policy]"
                )
                .remove()
            for (element in doc.allElements) {
                for (attribute in element.attributes().asList().toList()) {
                    val name = attribute.key.lowercase(Locale.ROOT)
                    val value = attribute.value.trim { it <= ' ' }.lowercase(Locale.ROOT)
                    if (
                        name.startsWith("on") ||
                            name == "srcdoc" ||
                            ((name == "href" || name.endsWith(":href") || name == "src") &&
                                value.startsWith("javascript:"))
                    )
                        element.removeAttr(attribute.key)
                }
            }
        }
        decorate(doc, path)
        if (format == "md") doc.select("html").attr("lang", presentation.language)
        if (format != "chm") prepareImageMotion(doc)
        for ((anchor, element) in
            doc.select("p,li,h1,h2,h3,h4,h5,h6,blockquote,pre,img,.md-block").withIndex()) {
            element.attr("data-reader-anchor", anchor.toString())
        }
        if (presentation.css.isNotEmpty())
            doc.head().appendElement("style").attr("data-reader-style", "true").text(presentation.css)
        presentation.style?.apply(doc)
        return doc.outerHtml()
    }

    companion object {
        fun prepareImageMotion(doc: Document) {
            for (img in doc.select("img")) {
                img.removeAttr("data-reader-motion")
                val kind = app.reader404.media.ImageMotion.dataUri(img.attr("src"))
                if (kind != app.reader404.media.ImageMotion.Kind.UNKNOWN)
                    img.attr("data-reader-motion", kind.code.toString())
            }
        }
        const val MEMBER_LIMIT = 32 * 1024 * 1024
        const val HTML_LIMIT = 4 * 1024 * 1024

        @JvmStatic fun key(path: String): String = path.lowercase(Locale.ROOT)

        @JvmStatic
        fun readable(path: String): Boolean =
            DocumentKind.extension(path) in setOf("html", "htm", "xhtml", "xht", "shtml", "txt")

        @JvmStatic
        fun check() {
            if (Thread.currentThread().isInterrupted) throw CancellationException()
        }

        @JvmStatic
        @Throws(IOException::class)
        fun normalize(path: String): String {
            if (path.length > 4096 || path.any { it.code < 32 }) throw IOException("chm_path")
            val parts = ArrayDeque<String>()
            for (part in path.replace('\\', '/').split('/')) {
                when (part) {
                    "",
                    "." -> {}
                    ".." -> {
                        if (parts.isEmpty()) throw IOException("chm_path")
                        parts.removeLast()
                    }
                    else -> parts.addLast(part)
                }
            }
            return "/" + parts.joinToString("/")
        }
    }
}
