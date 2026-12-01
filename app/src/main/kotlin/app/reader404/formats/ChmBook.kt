package app.reader404.formats

import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.function.Function
import org.jchmlib.ChmFile
import org.jchmlib.EncodingHelper
import org.jsoup.Jsoup

/** An immutable CHM namespace; members are never extracted to a shared directory. */
internal class ChmBook
@JvmOverloads
@Throws(IOException::class)
constructor(
    file: File,
    name: String,
    encodingPreference: Function<String, String?> = Function { "" },
) : BookContent(file, name, "chm", encodingPreference) {
    private val decoder: ChmFile

    init {
        if (file.length() < 96) throw IOException("chm_invalid")
        decoder = ChmFile(file.absolutePath)
        try {
            decoder.enumerate(ChmFile.CHM_ENUMERATE_ALL) { unit ->
                BookContent.check()
                var path = unit.path
                if (
                    !path.startsWith("/") ||
                        path.startsWith("/#") ||
                        path.startsWith("/$") ||
                        path.endsWith("/")
                )
                    return@enumerate
                try {
                    path = BookContent.normalize(path)
                    entries.putIfAbsent(BookContent.key(path), Entry(path, unit.length))
                } catch (_: IOException) {}
            }
            if (entries.size > 50000) throw IOException("chm_limit")
            val metadata = metadata()
            var language =
                metadata[4]
                    ?.takeIf { it.size >= 4 }
                    ?.let { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).getInt() } ?: 0
            if (language == 0)
                RandomAccessFile(file, "r").use { input ->
                    input.seek(20)
                    language = Integer.reverseBytes(input.readInt())
                }
            val selected: String? = EncodingHelper.findEncoding(language)
            encoding =
                if (selected != null && Charset.isSupported(selected)) selected else "windows-1252"
            // Russian books can carry the help compiler's English locale identifier.
            if (ChmTextCodec.western(encoding)) {
                metadata[3]?.let {
                    if (ChmTextCodec.detect(it, encoding) == "windows-1251")
                        encoding = "windows-1251"
                }
            }
            if (ChmTextCodec.western(encoding) && forcedEncoding.isEmpty()) {
                var checked = 0
                for (page in entries.values) {
                    if (!BookContent.readable(page.path) || page.length == 0L) continue
                    if (checked++ >= 8) break
                    try {
                        val prefix =
                            decoder.retrieveObject(
                                decoder.resolveObject(page.path),
                                0,
                                minOf(8192L, page.length),
                            ) ?: continue
                        val header = ByteArray(prefix.remaining())
                        prefix.get(header)
                        val declared = TextCodec.declaredEncoding(header)
                        if (
                            declared != null &&
                                !ChmTextCodec.western(declared) &&
                                !declared.equals("UTF-8", ignoreCase = true)
                        ) {
                            encoding = declared
                            break
                        }
                    } catch (_: RuntimeException) {}
                }
            }
            title = metadataText(metadata, 3).ifEmpty { name }
            for (entry in entries.values) if (BookContent.readable(entry.path))
                chapters.add(entry.path)
            if (chapters.isEmpty()) throw IOException("chm_no_pages")
            if (chapters.size > 20000) throw IOException("chm_limit")
            val toc = metadataText(metadata, 0).ifEmpty { firstExtension("hhc") }
            val indexPath = metadataText(metadata, 1).ifEmpty { firstExtension("hhk") }
            parseMap(toc, contents)
            parseMap(indexPath, index)
            val order = LinkedHashSet<String>()
            for (topic in contents) topic.target
                ?.takeIf { BookContent.readable(it.path) }
                ?.let { order.add(it.path) }
            order.addAll(chapters)
            chapters.clear()
            chapters.addAll(order)
            val defaultTopic = metadataText(metadata, 2)
            val start = if (defaultTopic.isEmpty()) null else target(defaultTopic, "/")
            home = if (start != null && entry(start.path) != null) start.path else chapters.first()
            if (start != null && home == start.path) homeFragment = start.fragment
            if (contents.isEmpty())
                for (path in chapters) contents.add(Topic(label(path), Target(path, ""), 0))
            BookContent.check()
        } catch (failure: IOException) {
            decoder.close()
            throw failure
        } catch (failure: RuntimeException) {
            decoder.close()
            throw failure
        } catch (failure: Error) {
            decoder.close()
            throw failure
        }
    }

    private fun metadata(): Map<Int, ByteArray> {
        val result = HashMap<Int, ByteArray>()
        try {
            val system = decoder.resolveObject("/#SYSTEM") ?: return result
            if (system.length > 2 * 1024 * 1024) return result
            val buffer = decoder.retrieveObject(system) ?: return result
            if (buffer.remaining() < 4) return result
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            buffer.getInt()
            while (buffer.remaining() >= 4) {
                val type = buffer.getShort().toInt() and 65535
                val length = buffer.getShort().toInt() and 65535
                if (length > buffer.remaining()) break
                val value = ByteArray(length)
                buffer.get(value)
                result[type] = value
            }
        } catch (_: RuntimeException) {}
        return result
    }

    private fun metadataText(metadata: Map<Int, ByteArray>, type: Int): String {
        val bytes = metadata[type] ?: return ""
        var end = 0
        while (end < bytes.size && bytes[end] != 0.toByte()) end++
        return try {
            decode(bytes.copyOf(end)).trim { it <= ' ' }
        } catch (_: IOException) {
            ""
        }
    }

    @Synchronized
    @Throws(IOException::class)
    override fun read(path: String, limit: Int): ByteArray {
        BookContent.check()
        if (closed) throw IOException("closed")
        val entry = entry(path) ?: throw FileNotFoundException(path)
        if (entry.length < 0 || entry.length > limit) throw IOException("chm_limit")
        if (entry.length == 0L) return ByteArray(0)
        try {
            val buffer = decoder.retrieveObject(decoder.resolveObject(entry.path))
            if (buffer == null || buffer.remaining().toLong() != entry.length)
                throw IOException("chm_invalid")
            return ByteArray(buffer.remaining()).also { buffer.get(it) }
        } catch (invalid: IllegalArgumentException) {
            throw IOException("chm_invalid", invalid)
        } catch (invalid: IndexOutOfBoundsException) {
            throw IOException("chm_invalid", invalid)
        }
    }

    @Throws(IOException::class)
    override fun stream(path: String): InputStream {
        val member = entry(path) ?: throw FileNotFoundException(path)
        if (member.length > BookContent.MEMBER_LIMIT) throw IOException("chm_limit")
        return object : InputStream() {
            var position = 0L
            var buffer = ByteArray(0)
            var at = 0
            var ended = false

            fun fill(): Boolean {
                if (ended) throw IOException("closed")
                if (at < buffer.size) return true
                if (position >= member.length) return false
                synchronized(this@ChmBook) {
                    BookContent.check()
                    if (closed) throw IOException("closed")
                    val amount = minOf(65536L, member.length - position).toInt()
                    val bytes =
                        decoder.retrieveObject(
                            decoder.resolveObject(member.path),
                            position,
                            amount.toLong(),
                        )
                    if (bytes == null || bytes.remaining() != amount)
                        throw IOException("chm_invalid")
                    buffer = ByteArray(amount)
                    bytes.get(buffer)
                    at = 0
                    position += amount
                }
                return true
            }

            override fun read(): Int = if (fill()) buffer[at++].toInt() and 255 else -1

            override fun read(bytes: ByteArray, offset: Int, count: Int): Int {
                if (offset < 0 || count < 0 || count > bytes.size - offset)
                    throw IndexOutOfBoundsException()
                if (count == 0) return 0
                if (!fill()) return -1
                val amount = minOf(count, buffer.size - at)
                buffer.copyInto(bytes, offset, at, at + amount)
                at += amount
                return amount
            }

            override fun close() {
                ended = true
                buffer = ByteArray(0)
            }
        }
    }

    private fun parseMap(path: String, result: MutableList<Topic>) {
        if (path.isEmpty()) return
        try {
            val location = target(path, "/") ?: return
            if (entry(location.path) == null) return
            val doc = Jsoup.parse(decode(read(location.path, 2 * 1024 * 1024)))
            for (objectNode in doc.select("object")) {
                if (result.size >= 20000) break
                var name = ""
                val links = ArrayList<String>()
                for (param in objectNode.select("param")) {
                    if (param.attr("name").equals("name", ignoreCase = true))
                        name = param.attr("value")
                    if (param.attr("name").equals("local", ignoreCase = true))
                        links.add(param.attr("value"))
                }
                if (name.isEmpty()) continue
                val depth =
                    (objectNode.parents().count { it.tagName() == "ul" } - 1).coerceIn(0, 32)
                if (links.isEmpty()) result.add(Topic(name, null, depth))
                for (link in links) {
                    val target = target(link, location.path)
                    if (target != null && entry(target.path) != null) {
                        result.add(Topic(name, target, depth))
                        labels.putIfAbsent(BookContent.key(target.path), name)
                    }
                }
            }
        } catch (_: IOException) {} catch (_: IllegalArgumentException) {}
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            decoder.close()
        } catch (_: IOException) {}
    }
}
