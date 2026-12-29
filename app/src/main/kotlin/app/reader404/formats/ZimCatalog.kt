package app.reader404.formats

import app.reader404.formats.zim.ZimEntry
import app.reader404.formats.zim.ZimException
import app.reader404.reader.DocumentKind

/** Stable keys use the namespace as the first component, independent of the WebView origin. */
internal class ZimCatalog(private val document: ZimDocument) {
    companion object {
        const val INDEX = "@/0"
        const val WINDOW = 128L
        private const val PUBLIC = "CAI-J"

        fun valid(path: String): Boolean =
            path.length <= 8192 && path.none { it < ' ' || it == '\\' || it == '\u007f' } &&
                path.split('/').none { it == "." || it == ".." }

        fun key(entry: ZimEntry) = "${entry.namespace()}/${entry.path()}"

        fun mime(entry: ZimEntry): String {
            val value = entry.mimeType().substringBefore(';').trim().lowercase()
            return if (value == "application/octet-stream") DocumentKind.mime(entry.path()) else value
        }

        fun article(entry: ZimEntry): Boolean =
            !entry.isRedirect && entry.namespace() in "CA" && valid(entry.path()) &&
                mime(entry) in listOf("text/html", "application/xhtml+xml")
    }

    private inline fun <T> optional(block: () -> T): T? = try {
        block()
    } catch (_: ZimException) {
        null
    }

    val home by lazy {
        optional { document.mainPage() }?.takeIf(::article)?.let(::key) ?: INDEX
    }

    fun metadata(name: String): String = optional {
        document.resource('M', name, 16 * 1024)?.use {
            it.readBytes().decodeToString().trim(' ', '\n', '\r', '\t', '\u0000').take(1024)
        }
    }.orEmpty()

    fun illustration(): ByteArray? {
        for (address in listOf("M/Illustration_48x48@1", "M/Illustration_96x96@1",
            "M/Illustration_48x48@2", "-/favicon", "I/favicon.png", "C/favicon.png")) {
            optional {
                document.resource(address[0], address.substring(2), 4L * 1024 * 1024)?.use {
                    it.readBytes().takeIf { data -> data.isNotEmpty() }
                }
            }?.let { return it }
        }
        return null
    }

    fun indexOffset(key: String): Long? =
        if (key.startsWith("@/")) key.substring(2).toLongOrNull()?.takeIf {
            it >= 0 && (it == 0L || it < document.entryCount) && it % WINDOW == 0L
        } else null

    /** Do not scan the whole archive if the well-known page is missing. */
    fun articles(offset: Long): List<ZimEntry> = buildList {
        val end = minOf(document.entryCount, offset + WINDOW)
        for (i in offset until end) {
            val item = optional { document.entry(i) } ?: continue
            if (article(item)) add(item)
        }
    }

    fun lookup(key: String): ZimEntry? {
        if (key.length < 2 || key[1] != '/' || key[0] !in PUBLIC || !valid(key)) return null
        val found = document.find(key[0], key.substring(2)) ?: return null
        val target = if (found.isRedirect) document.resolve(found.index()) else found
        return target.takeIf { it.namespace() in PUBLIC && valid(it.path()) }
    }

    fun page(key: String): String? =
        if (indexOffset(key) != null) key else lookup(key)?.takeIf(::article)?.let(::key)

    fun restore(key: String): String {
        // Resolve home on the preparation worker even when reopening another article.
        val first = home
        return if (key.isEmpty()) first else optional { page(key) } ?: first
    }
}
