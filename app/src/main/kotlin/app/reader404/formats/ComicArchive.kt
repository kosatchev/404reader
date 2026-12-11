package app.reader404.formats

import app.reader404.R
import app.reader404.media.ImageKinds
import app.reader404.reader.DocumentKind
import app.reader404.reader.DocumentLoader
import app.reader404.storage.DirectoryIndex
import app.reader404.storage.NaturalOrder
import app.reader404.storage.StorageAccess

import android.content.Context
import android.net.Uri
import app.reader404.formats.rar.RarArchive
import app.reader404.formats.rar.RarEntry
import app.reader404.formats.rar.RarException
import app.reader404.formats.rar.RarLimits
import java.io.*
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.zip.*

/**
 * Metadata-only comic index and demand-driven extraction. Archive paths never become filesystem
 * paths.
 */
internal class ComicArchive
private constructor(
    @JvmField val source: File,
    @JvmField val directory: File,
    @JvmField val owned: Boolean,
) : AutoCloseable {
    @JvmRecord
    data class Entry(val name: String, val size: Long, val zip: ZipEntry?, val rar: RarEntry?, val rarIndex: Int = -1)

    @JvmRecord data class Cached(val file: File, val bytes: Long)

    @JvmField val pages = ArrayList<Entry>()
    @JvmField val cached = LinkedHashMap<Int, Cached>(16, .75f, true)
    @JvmField var zip: ZipFile? = null
    @JvmField var rar: RarArchive? = null
    @Volatile @JvmField var canceled = false
    @Volatile @JvmField var extracting: Thread? = null
    @JvmField var cacheBytes = 0L
    @JvmField var extractedPages = 0
    private var resetRar = false
    private var headerArchive: RarArchive? = null
    private var rarHeaders: List<RarEntry> = emptyList()

    fun check() {
        checkThread()
        if (canceled) throw CancellationException()
    }

    @Throws(Exception::class)
    fun index() {
        val head = FileInputStream(source).use { DocumentLoader.readHead(it, 8) }
        var expanded = 0L
        var count = 0
        if (head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
            checkZipDirectory(source)
            val archive =
                try {
                    ZipFile(source)
                } catch (_: ZipException) {
                    ZipFile(source, Charset.forName("IBM437"))
                }
            zip = archive
            val entries = archive.entries()
            while (entries.hasMoreElements()) {
                check()
                val entry = entries.nextElement()
                if (++count > ENTRY_LIMIT) throw IOException("comic_limit")
                val name = safeName(entry.name)
                if (entry.isDirectory || !image(name)) continue
                val size = entry.size
                expanded += size
                if (size < 0 || size > PAGE_LIMIT || expanded > EXPANDED_LIMIT)
                    throw IOException("comic_limit")
                if (entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED)
                    throw IOException("comic_unsupported")
                pages.add(Entry(name, size, entry, null))
            }
        } else if (
            head.size >= 7 &&
                head[0] == 'R'.code.toByte() &&
                head[1] == 'a'.code.toByte() &&
                head[2] == 'r'.code.toByte() &&
                head[3] == '!'.code.toByte()
        ) {
            val archive = RarArchive(source, RarLimits.DEFAULT) { canceled }
            rar = archive
            headerArchive = archive
            rarHeaders = archive.entries()
            for ((ordinal, entry) in rarHeaders.withIndex()) {
                check()
                if (++count > ENTRY_LIMIT) throw IOException("comic_limit")
                val name = safeName(entry.name())
                if (entry.directory()) continue
                val size = entry.size()
                expanded += size
                if (size < 0 || size > PAGE_LIMIT || expanded > EXPANDED_LIMIT)
                    throw IOException("comic_limit")
                if (image(name) && entry.regular())
                    pages.add(Entry(name, size, null, entry, ordinal))
            }
        } else throw IOException("comic_invalid")
        if (pages.isEmpty()) throw IOException("comic_empty")
        if (pages.size > PAGE_COUNT_LIMIT) throw IOException("comic_limit")
        pages.sortWith { a, b ->
            NaturalOrder.compare(a.name, b.name).takeIf { it != 0 } ?: a.name.compareTo(b.name)
        }
    }

    fun file(page: Int) =
        File(
            directory,
            String.format(
                Locale.ROOT,
                "page-%05d.%s",
                page,
                DocumentKind.extension(pages[page].name),
            ),
        )

    fun row(page: Int): DirectoryIndex.Row? {
        if (page !in pages.indices) return null
        val entry = pages[page]
        return DirectoryIndex.Row(
            page,
            page,
            entry.name,
            DocumentKind.mime(entry.name),
            Uri.fromFile(file(page)).toString(),
            false,
            0,
        )
    }

    @Synchronized
    @Throws(IOException::class)
    fun extract(page: Int): Uri {
        check()
        val hit = cached[page]
        if (hit != null && hit.file.isFile) return Uri.fromFile(hit.file)
        if (hit != null) {
            cached.remove(page)
            cacheBytes -= hit.bytes
        }
        val entry = pages[page]
        trim(entry.size)
        val target = file(page)
        val part = File(directory, "partial-" + page)
        extracting = Thread.currentThread()
        try {
            for (attempt in 0..1) {
                try {
                    writePage(entry, part)
                    break
                } catch (failure: Exception) {
                    part.delete()
                    // Do not pass a partial solid dictionary to the next page.
                    if (zip == null) resetRar = true
                    check()
                    if (failure is CancellationException) throw failure
                    val reason = comicError(failure)
                    if (zip != null || attempt != 0 || reason != "comic_invalid")
                        throw IOException(reason, failure)
                }
            }
        } catch (failure: Throwable) {
            if (zip == null) resetRar = true
            part.delete()
            throw failure
        } finally {
            extracting = null
        }
        if (!part.renameTo(target)) {
            part.delete()
            throw IOException("comic_invalid")
        }
        cached[page] = Cached(target, target.length())
        cacheBytes += target.length()
        extractedPages++
        return Uri.fromFile(target)
    }

    private fun writePage(entry: Entry, part: File) {
        if (zip == null && resetRar) {
            rar?.close()
            rar = null
            check()
            rar = RarArchive(source, RarLimits.DEFAULT) { canceled }
            resetRar = false
        }
        val crc = if (entry.zip != null) CRC32() else null
        var bytes = 0L
        FileOutputStream(part).use { file ->
            val output =
                object : OutputStream() {
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

                    override fun write(b: ByteArray, offset: Int, size: Int) {
                        check()
                        bytes += size
                        if (bytes > entry.size || bytes > PAGE_LIMIT)
                            throw IOException("comic_limit")
                        file.write(b, offset, size)
                        crc?.update(b, offset, size)
                    }
                }
            output.use { out ->
                val archive = zip
                if (archive != null)
                    archive.getInputStream(entry.zip).use { input ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val n = input.read(buffer)
                            if (n == -1) break
                            out.write(buffer, 0, n)
                        }
                    }
                else {
                    val archive = requireNotNull(rar)
                    // Scan archive metadata once per decoder, not once per displayed page.
                    if (headerArchive !== archive) {
                        val headers = archive.entries()
                        if (headers != rarHeaders)
                            throw IOException("comic_invalid")
                        rarHeaders = headers
                        headerArchive = archive
                    }
                    val header = rarHeaders.getOrNull(entry.rarIndex)
                    if (header == null ||
                        safeName(header.name()) != entry.name || header.size() != entry.size || !header.regular())
                        throw IOException("comic_invalid")
                    archive.extract(header.index(), out)
                }
                check()
                if (bytes != entry.size || (entry.zip != null && entry.zip.crc != requireNotNull(crc).value))
                    throw IOException("comic_invalid")
            }
        }
    }

    fun trim(requested: Long) {
        val iterator = cached.entries.iterator()
        while (
            iterator.hasNext() &&
                (cacheBytes + requested > CACHE_LIMIT || cached.size >= CACHE_FILES)
        ) {
            val entry = iterator.next().value
            cacheBytes -= entry.bytes
            entry.file.delete()
            iterator.remove()
        }
    }

    /** Interrupt the outgoing UI request without invalidating the retained archive. */
    fun cancelExtraction() {
        extracting?.interrupt()
    }

    fun cancel() {
        canceled = true
        extracting?.interrupt()
    }

    @Synchronized
    override fun close() {
        canceled = true
        try {
            zip?.close()
        } catch (_: IOException) {}
        try {
            rar?.close()
        } catch (_: IOException) {}
        headerArchive = null
        rarHeaders = emptyList()
        EbookBook.delete(directory)
        cached.clear()
        cacheBytes = 0
        if (owned) source.delete()
    }

    companion object {
        const val INPUT_LIMIT = 1024L * 1024 * 1024
        const val PAGE_LIMIT = 64L * 1024 * 1024
        const val CACHE_LIMIT = 128L * 1024 * 1024
        const val EXPANDED_LIMIT = 2L * 1024 * 1024 * 1024
        const val ENTRY_LIMIT = 25000
        const val PAGE_COUNT_LIMIT = 20000
        const val CACHE_FILES = 64

        @JvmStatic
        fun supported(name: String, mime: String): Boolean =
            DocumentKind.extension(name) in listOf("cbz", "cbr") ||
                mime in
                    listOf(
                        "application/vnd.comicbook+zip",
                        "application/vnd.comicbook-rar",
                        "application/x-cbz",
                        "application/x-cbr",
                    )

        @JvmStatic
        @Throws(IOException::class)
        fun open(context: Context, storage: StorageAccess, uri: Uri): ComicArchive {
            checkThread()
            val owned = uri.scheme != "file"
            val source =
                if (owned) File.createTempFile("comic-source-", ".data", context.cacheDir)
                else File(requireNotNull(uri.path))
            var directory: File? = null
            var comic: ComicArchive? = null
            try {
                if (owned) copySource(storage, uri, source)
                checkThread()
                if (source.length() > INPUT_LIMIT) throw IOException("comic_limit")
                val pages = Files.createTempDirectory(context.cacheDir.toPath(), "comic-pages-").toFile()
                directory = pages
                val opened = ComicArchive(source, pages, owned)
                comic = opened
                opened.index()
                return opened
            } catch (failure: Throwable) {
                // Acquisition is one transaction, including provider copying and index creation.
                // Until the completed archive is returned, every resource belongs to this call.
                if (comic != null) comic.close()
                else {
                    directory?.let { EbookBook.delete(it) }
                    if (owned) source.delete()
                }
                throw when (failure) {
                    is CancellationException -> failure
                    is OutOfMemoryError -> IOException("comic_limit", failure)
                    is IOException -> if (failure.message?.startsWith("comic_") == true) failure
                        else IOException(comicError(failure), failure)
                    is RuntimeException -> failure
                    is Exception -> IOException(comicError(failure), failure)
                    else -> failure
                }
            }
        }

        private fun copySource(storage: StorageAccess, uri: Uri, source: File) {
            storage.open(uri).use { input ->
                FileOutputStream(source).use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        checkThread()
                        val count = input.read(buffer)
                        if (count == -1) break
                        total += count
                        if (total > INPUT_LIMIT || source.parentFile!!.usableSpace < 16L * 1024 * 1024)
                            throw IOException("comic_limit")
                        output.write(buffer, 0, count)
                    }
                }
            }
        }

        @JvmStatic
        fun comicError(error: Throwable): String {
            if (error is RarException) return when (error.reason()) {
                RarException.Reason.PASSWORD -> "comic_password"
                RarException.Reason.VOLUMES -> "comic_volumes"
                RarException.Reason.LIMIT -> "comic_limit"
                RarException.Reason.UNSUPPORTED -> "comic_unsupported"
                else -> "comic_invalid"
            }
            val message = error.message.toString().lowercase(Locale.ROOT)
            return when {
                "password" in message || "encrypt" in message -> "comic_password"
                "dictionary" in message || "comic_limit" in message -> "comic_limit"
                else -> "comic_invalid"
            }
        }

        @JvmStatic
        fun checkThread() {
            if (Thread.currentThread().isInterrupted) throw CancellationException()
        }

        @JvmStatic
        @Throws(IOException::class)
        fun safeName(raw: String): String {
            val name = raw.replace('\\', '/')
            if (
                name.startsWith('/') ||
                    '\u0000' in name ||
                    name.matches(Regex("^[A-Za-z]:.*")) ||
                    ".." in name.split('/')
            )
                throw IOException("comic_invalid")
            return name
        }

        @JvmStatic
        fun image(name: String): Boolean =
            name.split('/').none { it.startsWith('.') || it == "__MACOSX" } &&
                ImageKinds.supported(name, "")

        @JvmStatic
        fun u16(bytes: ByteArray, index: Int): Long =
            (bytes[index].toLong() and 255) or ((bytes[index + 1].toLong() and 255) shl 8)

        @JvmStatic
        fun u32(bytes: ByteArray, index: Int): Long =
            u16(bytes, index) or (u16(bytes, index + 2) shl 16)

        @JvmStatic
        @Throws(IOException::class)
        fun u64(bytes: ByteArray, index: Int): Long {
            val low = u32(bytes, index)
            val high = u32(bytes, index + 4)
            if (high > 0x7fffffffL) throw IOException("comic_limit")
            return low or (high shl 32)
        }

        @JvmStatic
        @Throws(IOException::class)
        fun checkZipDirectory(file: File) {
            RandomAccessFile(file, "r").use { input ->
                val n = minOf(input.length(), 65557L).toInt()
                val tail = ByteArray(n)
                input.seek(input.length() - n)
                input.readFully(tail)
                var at = -1
                for (i in n - 22 downTo 0) if (
                    u32(tail, i) == 0x06054b50L && i + 22L + u16(tail, i + 20) == n.toLong()
                ) {
                    at = i
                    break
                }
                if (at < 0) throw IOException("comic_invalid")
                var entries = u16(tail, at + 10)
                var size = u32(tail, at + 12)
                if (entries == 65535L || size == 0xffffffffL) {
                    if (at < 20 || u32(tail, at - 20) != 0x07064b50L)
                        throw IOException("comic_invalid")
                    val offset = u64(tail, at - 12)
                    if (offset < 0 || offset > input.length() - 56)
                        throw IOException("comic_invalid")
                    val record = ByteArray(56)
                    input.seek(offset)
                    input.readFully(record)
                    if (u32(record, 0) != 0x06064b50L) throw IOException("comic_invalid")
                    entries = u64(record, 32)
                    size = u64(record, 40)
                }
                if (entries > ENTRY_LIMIT || size > 32L * 1024 * 1024)
                    throw IOException("comic_limit")
            }
        }
    }
}
