package app.reader404.library

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import android.util.AtomicFile
import android.util.LruCache
import app.reader404.formats.*
import app.reader404.media.ImageCodec
import app.reader404.reader.DocumentKind
import app.reader404.storage.DocRef
import app.reader404.storage.StorageAccess
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.function.Function
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** Disposable list previews. No reader, WebView, OCR, SQL connection or reading position is created. */
internal class DocumentPreviews(context: Context, private val storage: StorageAccess,
    private val library: LibraryRepository, private val cacheReady: Deferred<Unit>) {
    private val context = context.applicationContext
    private val queue = Mutex()
    private val directory = File(this.context.cacheDir, "document-previews")
    private val session = java.util.UUID.randomUUID().toString()
    private val cache = object : LruCache<String, Preview>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Preview) = (value.bitmap?.allocationByteCount ?: 0) +
            256 + (value.title.length + value.author.length) * 2 + value.chapters.sumOf { 48 + it.first.length * 2 }
    }

    data class Preview(val title: String = "", val author: String = "", val pages: Int = 0,
        val chapters: List<Pair<String, Long>> = emptyList(), val bitmap: Bitmap? = null) {
        val available get() = title.isNotEmpty() || author.isNotEmpty() || pages > 0 || chapters.isNotEmpty() || bitmap != null
    }
    data class Item(val name: String, val format: String, val saved: DocumentSnapshot?,
        val preview: Preview = Preview()) {
        fun progress(): Float? {
            val ref = saved?.restore()?.takeIf { it.readingPositionKnown } ?: return null
            if (ref.overallProgress.isFinite() && ref.overallProgress in 0f..1f) return ref.overallProgress
            if (preview.pages > 0)
                return ((ref.pdfPage.coerceIn(0, preview.pages - 1) + 1f) / preview.pages).coerceIn(0f, 1f)
            return null
        }
    }

    suspend fun load(input: DocumentSnapshot, mode: ListCoverMode): Item {
        val ref = input.restore()
        val saved = library.document(ref.id())
        val source = saved?.restore()
        val name = ref.name.ifEmpty { source?.name.orEmpty() }.ifEmpty {
            runInterruptible(Dispatchers.IO) { storage.name(Uri.parse(ref.uri)) }
        }
        ref.name = name
        val base = Item(name, DocumentKind.extension(name).uppercase(java.util.Locale.ROOT), saved,
            Preview(source?.title.orEmpty(), source?.author.orEmpty()))
        if (mode == ListCoverMode.NONE || !supported(ref)) return base
        cacheReady.await()
        return queue.withLock {
            runInterruptible(Dispatchers.IO) {
                val (key, size) = key(ref)
                val preview = cache.get(key) ?: disk(key) ?: (if (size > INPUT_LIMIT) Preview() else extract(ref)).also { write(key, it) }
                if (preview.available) cache.put(key, preview)
                base.copy(preview = preview.copy(title = preview.title.ifEmpty { base.preview.title },
                    author = preview.author.ifEmpty { base.preview.author }))
            }
        }
    }

    private fun supported(ref: DocRef) = DocumentKind.extension(ref.name) in
        setOf("epub", "fb2", "fbz", "zip", "mobi", "azw", "azw3", "pdf", "djvu", "djv", "cbz", "cbr") ||
        ref.mime in setOf("application/pdf", "application/epub+zip", "application/x-fictionbook+xml") ||
        DocumentKind.djvu(ref.name, ref.mime) || DocumentKind.kindle(ref.name, ref.mime) || ComicArchive.supported(ref.name, ref.mime)

    private fun key(ref: DocRef): Pair<String, Long> {
        val uri = Uri.parse(ref.uri)
        var size = -1L
        var modified = 0L
        if (uri.scheme == "file") {
            val file = File(requireNotNull(uri.path)); size = file.length(); modified = file.lastModified()
        } else if (uri.scheme == "content") {
            try {
                storage.resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use {
                    if (it.moveToFirst()) { size = it.getLong(0); modified = it.getLong(1) }
                }
            } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
            catch (_: Exception) { /* Unknown provider versions are session-local. */ }
        }
        val version = if (modified > 0) "$size:$modified" else "$size:$session:${library.changes.value}"
        return MessageDigest.getInstance("SHA-256").digest("1:${ref.id()}:$version".toByteArray())
            .joinToString("") { "%02x".format(it) } to size
    }

    private fun extract(ref: DocRef): Preview {
        var temporary: File? = null
        try {
            val uri = Uri.parse(ref.uri)
            val file = if (uri.scheme == "file") File(requireNotNull(uri.path)) else {
                File.createTempFile("list-preview-", ".data", context.cacheDir).also { target ->
                    temporary = target
                    storage.open(uri).use { input -> target.outputStream().use { output ->
                        val bytes = ByteArray(64 * 1024); var total = 0L
                        while (true) {
                            check(); val count = input.read(bytes); if (count < 0) break
                            total += count; if (total > INPUT_LIMIT) throw IOException("preview_limit")
                            output.write(bytes, 0, count)
                        }
                    } }
                }
            }
            check()
            if (file.length() > INPUT_LIMIT) return Preview()
            val ext = DocumentKind.extension(ref.name)
            if (ext in setOf("pdf", "djvu", "djv") || ref.mime == "application/pdf") {
                val engine: PdfEngine = if (DocumentKind.djvu(ref.name, ref.mime)) DjvuEngine(context, file)
                    else PdfiumEngine(file, null)
                return engine.use {
                    check(); val size = it.sizes().first()
                    val ratio = minOf(160f / size.width, 224f / size.height)
                    val w = (size.width * ratio).toInt().coerceAtLeast(1)
                    val h = (size.height * ratio).toInt().coerceAtLeast(1)
                    Preview(it.title().take(512), pages = it.sizes().size, bitmap = it.render(0, w, h, 0, 0, w, h))
                }
            }
            if (ComicArchive.supported(ref.name, ref.mime)) {
                return ComicArchive.open(context, storage, Uri.fromFile(file)).use { comic ->
                    check()
                    ImageCodec(context, storage).use { codec ->
                        val first = comic.extract(0)
                        val info = codec.inspect(first, comic.pages.first().name)
                        val raster = codec.decode(first, info, android.graphics.RectF(0f, 0f, 1f, 1f), 224)
                        Preview(pages = comic.pages.size, bitmap = small(raster.bitmap))
                    }
                }
            }
            // Kindle conversion changes its input; never hand it the original user's file.
            var bookFile = file
            if (temporary == null) {
                bookFile = File.createTempFile("list-preview-", ".book", context.cacheDir)
                temporary = bookFile
                file.inputStream().use { input -> bookFile.outputStream().use { output ->
                    val bytes = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        check(); val count = input.read(bytes); if (count < 0) break
                        total += count; if (total > INPUT_LIMIT) throw IOException("preview_limit")
                        output.write(bytes, 0, count)
                    }
                } }
            }
            val fingerprint = if (DocumentKind.kindle(ref.name, ref.mime)) {
                MobiConverter.convert(context, bookFile)
            } else null
            return EbookBook(bookFile, ref.name, if (fingerprint == null) EbookBook.format(ref.name, ref.mime) else "epub",
                Function { null }, null, fingerprint).use { book ->
                check()
                val bitmap = try { BookCover.decode(book) } catch (failure: IOException) { null }
                val chapters = if (book.chapters.size <= 10000 && book.chapters.sumOf { it.length.toLong() } <= 128000)
                    book.chapters.map { it to (book.entry(it)?.length ?: 1L).coerceAtLeast(1) } else emptyList()
                Preview(book.title.take(512), book.author.take(512), chapters = chapters, bitmap = bitmap)
            }
        } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
        catch (interrupted: InterruptedException) { Thread.currentThread().interrupt(); throw java.util.concurrent.CancellationException() }
        catch (_: Exception) { check(); return Preview() }
        catch (_: OutOfMemoryError) { return Preview() }
        catch (_: LinkageError) { return Preview() }
        finally { temporary?.delete() }
    }

    private fun small(bitmap: Bitmap): Bitmap {
        val scale = minOf(1f, 160f / bitmap.width, 224f / bitmap.height)
        if (scale == 1f) return bitmap
        return Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1), true).also { if (it !== bitmap) bitmap.recycle() }
    }

    private fun disk(key: String): Preview? = try {
        val file = File(directory, "$key.json")
        if (!file.isFile || file.length() > 1024 * 1024) null else {
            val value = JSONObject(file.readText())
            val chapters = value.getJSONArray("chapters")
            if (chapters.length() > 10000) null else Preview(value.getString("title"), value.getString("author"), value.getInt("pages"),
                (0 until chapters.length()).map { chapters.getJSONArray(it).let { row -> row.getString(0) to row.getLong(1) } },
                File(directory, "$key.jpg").takeIf { it.isFile }?.let { android.graphics.BitmapFactory.decodeFile(it.path) })
                .takeIf { it.available }
        }
    } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }

    private fun write(key: String, preview: Preview) {
        if (!preview.available) return // Access/decoder failures must be retryable, never permanent cached misses.
        check(); directory.mkdirs()
        val value = JSONObject().put("title", preview.title).put("author", preview.author).put("pages", preview.pages)
            .put("chapters", JSONArray().apply { preview.chapters.forEach { put(JSONArray().put(it.first).put(it.second)) } })
        fun atomic(file: File, write: (java.io.OutputStream) -> Unit) {
            val atomic = AtomicFile(file); val stream = atomic.startWrite()
            try { write(stream); atomic.finishWrite(stream) } catch (error: Throwable) { atomic.failWrite(stream); throw error }
        }
        try {
            preview.bitmap?.let { bitmap -> atomic(File(directory, "$key.jpg")) { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
            atomic(File(directory, "$key.json")) { it.write(value.toString().toByteArray()) }
            val files = directory.listFiles().orEmpty().sortedBy { it.lastModified() }
            var bytes = files.sumOf { it.length() }
            for ((index, file) in files.withIndex()) {
                if (bytes <= DISK_LIMIT && files.size - index <= 1024) break
                if (file.name.startsWith(key)) continue
                val length = file.length(); if (file.delete()) bytes -= length
            }
        } catch (_: IOException) { /* A full cache must not prevent browsing. */ }
    }

    fun clear() = cache.evictAll()
    companion object {
        const val INPUT_LIMIT = 128L * 1024 * 1024
        const val DISK_LIMIT = 32L * 1024 * 1024
        private fun check() { if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException() }
    }
}
