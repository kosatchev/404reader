package app.reader404.reader

import app.reader404.formats.BookContent
import app.reader404.formats.ChmBook
import app.reader404.formats.ComicArchive
import app.reader404.formats.DjvuEngine
import app.reader404.formats.EbookBook
import app.reader404.formats.MobiConverter
import app.reader404.formats.OcrPdfEngine
import app.reader404.formats.PdfEngine
import app.reader404.formats.TextCodec
import app.reader404.formats.ThemeArchive
import app.reader404.formats.ZimDocument
import app.reader404.formats.zim.ZimException
import app.reader404.library.BookCover
import app.reader404.library.LibraryStore
import app.reader404.media.VideoKinds
import app.reader404.media.ImageMotion
import app.reader404.storage.DocRef
import app.reader404.storage.ImageLocation
import app.reader404.storage.SafePaths
import app.reader404.storage.StorageAccess
import app.reader404.storage.readWithCancellation

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.net.toUri
import java.io.*
import java.net.*
import java.util.*
import java.util.concurrent.CancellationException
import java.util.function.Function
import java.util.regex.Pattern
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

internal class DocumentLoader @JvmOverloads constructor(
    @JvmField val context: Context,
    @JvmField val storage: StorageAccess,
    @JvmField val store: LibraryStore,
    @JvmField val factory: PdfFactory,
    private val portablePreference: ((DocRef, String, String) -> String?)? = null,
) {
    private fun preference(ref: DocRef, logical: String, key: String): String? =
        portablePreference?.invoke(ref,logical,key) ?: context.getSharedPreferences("preferences",Context.MODE_PRIVATE).getString(key,"")
    fun interface PdfFactory {
        @Throws(Exception::class) fun open(file: File, password: String?): PdfEngine
    }

    fun interface DjvuFactory {
        @Throws(Exception::class) fun open(context: Context, file: File): PdfEngine
    }

    class Prepared
    @JvmOverloads
    constructor(
        val ref: DocRef,
        val text: Boolean,
        val archive: Boolean,
        val dependencies: Boolean,
        val cache: File?,
        val pdf: PdfEngine?,
        val chm: BookContent?,
        val image: Boolean = false,
        val comic: ComicArchive? = null,
        val animated: Boolean = false,
        val zim: ZimDocument? = null,
    ) {
        var missingZimPosition = false
            internal set

        fun ref() = ref

        fun text() = text

        fun archive() = archive

        fun dependencies() = dependencies

        fun cache() = cache

        fun pdf() = pdf

        fun chm() = chm

        fun image() = image

        fun comic() = comic

        private val discarded = java.util.concurrent.atomic.AtomicBoolean(false)

        fun discard() {
            if (!discarded.compareAndSet(false, true)) return
            var failure: Throwable? = null
            fun release(action: () -> Unit) {
                try {
                    action()
                } catch (problem: Throwable) {
                    if (failure == null) failure = problem else failure.addSuppressed(problem)
                }
            }
            release { comic?.close() }
            release { zim?.close() }
            release {
                pdf?.close()
                (pdf as? OcrPdfEngine)?.awaitClosed()
            }
            release { chm?.close() }
            release { cache?.delete() }
            failure?.let { throw it }
        }
    }

    /** Dedicated background preparation. UI routing is independent of the book-copy pipeline. */
    suspend fun prepareZim(ref: DocRef): Prepared {
        var pending: ZimDocument? = null
        val r = ref.copy()
        try {
            val result = readWithCancellation { cancel ->
                val uri = if (r.tree.isEmpty()) r.uri.toUri() else storage.resolve(r.tree, r.path, cancel)
                r.uri = uri.toString()
                if (r.name.isEmpty()) r.name = storage.name(uri, cancel)
                val zim = ZimDocument.open(storage, r, cancel)
                pending = zim
                Prepared(r, false, false, false, null, null, null, zim = zim)
            }
            pending = null
            return result
        } catch (failure: ZimException) {
            val message = when (failure.reason()) {
                ZimException.Reason.LIMIT -> "zim_limit"
                ZimException.Reason.UNSUPPORTED -> "zim_unsupported"
                else -> if (DocumentKind.zimPart(r.name) >= 0) "zim_parts" else "zim_invalid"
            }
            throw IOException(message, failure)
        } finally {
            // Cancellation can win the handoff from the IO dispatcher.
            pending?.let { document ->
                withContext(NonCancellable + Dispatchers.IO) { document.close() }
            }
        }
    }

    // DocumentOpening runs the synchronous loader inside runInterruptible on an IO worker.
    private fun openZim(ref: DocRef): Prepared {
        var pending: Prepared? = null
        try {
            val prepared = runBlocking { prepareZim(ref).also { pending = it } }
            val zim = requireNotNull(prepared.zim)
            val r = prepared.ref
            r.mime = "application/x-zim"
            r.title = zim.catalog.metadata("Title").ifEmpty { r.name.substringBeforeLast('.') }
            r.author = zim.catalog.metadata("Creator")
            r.cover = BookCover.saveZim(context, zim.version.toString(), zim.catalog::illustration)
            val page = zim.catalog.restore(r.chmPath)
            if (page == null) {
                prepared.missingZimPosition = true
                r.clearProgress()
            }
            r.chmPath = page ?: zim.catalog.home
            pending = null
            return prepared
        } finally {
            pending?.discard()
        }
    }

    @Throws(Exception::class)
    fun copyPdf(uri: Uri, target: File) {
        copyContainer(uri, target, true)
    }

    @Throws(Exception::class)
    fun copyContainer(uri: Uri, target: File, pdf: Boolean) {
        val invalid = if (pdf) "pdf_invalid" else "chm_invalid"
        var connection: HttpURLConnection? = null
        val input: InputStream
        if ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) {
            var url: URL = URL(uri.toString())
            var redirects: Int = 0
            while (true) {
                if (!listOf<String>("http", "https").contains(url.getProtocol()))
                    throw IOException(invalid)
                if (!WebAccess.read(context).allowsHost(url.host)) throw IOException("network")
                connection = url.openConnection() as HttpURLConnection
                connection.setConnectTimeout(15000)
                connection.setReadTimeout(20000)
                connection.setInstanceFollowRedirects(false)
                val status: Int = connection.getResponseCode()
                if (status >= 300 && status < 400) {
                    val location = connection.getHeaderField("Location")
                    connection.disconnect()
                    if (location == null || redirects >= 5) throw IOException(invalid)
                    url = URL(url, location)
                    redirects++
                    continue
                }
                if (status != 200) {
                    connection.disconnect()
                    throw IOException(invalid)
                }
                break
            }
            input = connection.getInputStream()
        } else input = storage.open(uri)
        try {
            input.use { `in` ->
                FileOutputStream(target).use { out ->
                    val head: ByteArray = readHead(`in`, 1024)
                    var magic: Boolean =
                        !pdf &&
                            head.size >= 4 &&
                            head[0] == 'I'.code.toByte() &&
                            head[1] == 'T'.code.toByte() &&
                            head[2] == 'S'.code.toByte() &&
                            head[3] == 'F'.code.toByte()
                    var i: Int = 0
                    while (i + 5 <= head.size) {
                        if (
                            pdf &&
                                head[i] == '%'.code.toByte() &&
                                head[i + 1] == 'P'.code.toByte() &&
                                head[i + 2] == 'D'.code.toByte() &&
                                head[i + 3] == 'F'.code.toByte() &&
                                head[i + 4] == '-'.code.toByte()
                        ) {
                            magic = true
                            break
                        }
                        i++
                    }
                    if (!magic) throw IOException(invalid)
                    out.write(head)
                    var total: Long = head.size.toLong()
                    val buffer: ByteArray = ByteArray(32768)
                    var n: Int
                    while ((`in`.read(buffer).also { n = it }) != -1) {
                        if (Thread.interrupted()) throw InterruptedException()
                        total += n.toLong()
                        if (total > PDF_LIMIT)
                            throw IOException(if (pdf) "pdf_limit" else "chm_limit")
                        out.write(buffer, 0, n)
                    }
                }
            }
        } finally {
            connection?.disconnect()
        }
    }

    @Throws(Exception::class)
    @JvmOverloads
    fun prepare(ref: DocRef, epoch: Int, password: String?, external: Boolean = false): DocumentLoader.Prepared {
        val r = ref.copy()
        r.title = ""
        var uri = Uri.parse(r.uri)
        if (DocumentKind.zim(r.name, r.mime) || DocumentKind.zim(uri.lastPathSegment.orEmpty(), "")) {
            return openZim(r)
        }
        if (!r.tree.isEmpty() && "content".equals(uri.getScheme())) {
            uri = storage.resolve(r.tree, r.path)
            r.uri = uri.toString()
        }
        if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme())) {
            r.name = storage.name(uri)
            if (r.mime.isEmpty()) r.mime = storage.mime(uri)
        }
        if (DocumentKind.zim(r.name, r.mime) || DocumentKind.zimPart(r.name) > 0) return openZim(r)
        if (ComicArchive.supported(r.name, r.mime)) {
            if (!listOf<String>("file", "content").contains(uri.getScheme()))
                throw IOException("unsupported")
            val comic = ComicArchive.open(context, storage, uri)
            return DocumentLoader.Prepared(r, false, false, false, null, null, null, true, comic)
        }
        if (VideoKinds.gallery(r.name, r.mime)) {
            if (r.mime.isEmpty()) r.mime = DocumentKind.mime(r.name)
            if (
                VideoKinds.supported(r.name, r.mime) &&
                    !listOf<String>("file", "content").contains(uri.getScheme())
            )
                throw IOException("unsupported")
            val original = r.uri
            ImageLocation.attach(context, storage, store, r)
            if (!original.equals(r.uri)) store.relocate(original, r)
            val animated = if (external && !VideoKinds.supported(r.name, r.mime)) {
                val motion = storage.open(Uri.parse(r.uri)).use { ImageMotion.probe(it).kind }
                motion == ImageMotion.Kind.ANIMATED || motion == ImageMotion.Kind.UNKNOWN &&
                    (DocumentKind.extension(r.name) == "gif" || r.mime == "image/gif")
            } else false
            return DocumentLoader.Prepared(
                r,
                false,
                false,
                r.tree.isEmpty(),
                null,
                null,
                null,
                true,
                animated = animated,
            )
        }
        if (
            DocumentKind.djvu(r.name, r.mime) ||
                DocumentKind.djvu(
                    uri.lastPathSegment.orEmpty(),
                    "",
                )
        ) {
            if (r.name.isEmpty()) r.name = uri.lastPathSegment.orEmpty()
            r.mime = "image/vnd.djvu"
            val file = File.createTempFile("djvu-" + epoch + "-", ".djvu", context.getCacheDir())
            try {
                copyBook(uri, file)
                val engine = djvuFactory.open(context, file)
                if (!engine.title().isEmpty()) r.title = engine.title()
                return DocumentLoader.Prepared(r, false, false, false, file, engine, null)
            } catch (failure: Throwable) {
                if (
                    failure !is Exception &&
                        failure !is LinkageError &&
                        failure !is OutOfMemoryError
                )
                    throw failure

                file.delete()
                if (failure is CancellationException) throw failure as RuntimeException
                if (failure is SecurityException) throw failure
                val message = failure.message
                throw IOException(
                    if (failure is LinkageError) "djvu_engine"
                    else if (failure is OutOfMemoryError || "book_limit".equals(message))
                        "djvu_limit"
                    else if (message != null && message.startsWith("djvu_")) message
                    else "djvu_invalid",
                    failure,
                )
            }
        }
        if (
            DocumentKind.pdf(r.name, r.mime) ||
                DocumentKind.extension(uri.lastPathSegment.orEmpty()).equals("pdf")
        ) {
            val remote: Boolean = "http".equals(uri.getScheme()) || "https".equals(uri.getScheme())
            if (r.name.isEmpty())
                r.name = if (remote) uri.lastPathSegment.orEmpty() else storage.name(uri)
            r.mime = "application/pdf"
            val file = File.createTempFile("pdf-" + epoch + "-", ".pdf", context.getCacheDir())
            try {
                copyPdf(uri, file)
                val engine = factory.open(file, password)
                if (!engine.title().isEmpty()) r.title = engine.title()
                return DocumentLoader.Prepared(r, false, false, false, file, engine, null)
            } catch (e: Throwable) {
                if (e !is Exception && e !is LinkageError) throw e

                file.delete()
                if (e is LinkageError) throw IOException("pdf_engine", e)
                throw e
            }
        }
        if (
            DocumentKind.chm(r.name, r.mime) ||
                DocumentKind.extension(uri.lastPathSegment.orEmpty()).equals("chm")
        ) {
            if (r.name.isEmpty()) r.name = uri.lastPathSegment.orEmpty()
            r.mime = "application/vnd.ms-htmlhelp"
            val file = File.createTempFile("chm-" + epoch + "-", ".chm", context.getCacheDir())
            var book: ChmBook? = null
            try {
                copyContainer(uri, file, false)
                book =
                    ChmBook(
                        file,
                        r.name,
                        Function { fingerprint: String ->
                            preference(r,"encoding","chm_encoding_"+fingerprint)
                        },
                    )
                r.title = book.title
                preference(r,"chmLayout","chm_layout_"+book.fingerprint)
                if (r.chmPath.isEmpty() || book.entry(r.chmPath) == null) {
                    val firstChapter: Boolean = r.chmPath.isEmpty()
                    r.chmPath = book.home
                    if (!firstChapter || r.fragment.isEmpty()) r.fragment = book.homeFragment
                    r.codeY = 0f
                    r.y = r.codeY
                    r.x = r.y
                }
                return DocumentLoader.Prepared(r, false, false, false, file, null, book)
            } catch (e: Exception) {
                if (book != null) book.close()
                file.delete()
                if (e is CancellationException || e is SecurityException) throw e
                throw IOException(
                    if (
                        e.message != null &&
                            (e.message.equals("chm_no_pages") || e.message.equals("chm_limit"))
                    )
                        e.message
                    else "chm_invalid",
                    e,
                )
            }
        }
        if (
            DocumentKind.ebook(r.name, r.mime) ||
                DocumentKind.ebook(
                    uri.lastPathSegment.orEmpty(),
                    "",
                )
        ) {
            if (r.name.isEmpty()) r.name = uri.lastPathSegment.orEmpty()
            val file = File.createTempFile("book-" + epoch + "-", ".book", context.getCacheDir())
            var book: EbookBook? = null
            try {
                copyBook(uri, file)
                val originalFingerprint =
                    if (DocumentKind.kindle(r.name, r.mime)) kindleFactory.convert(context, file)
                    else null
                if (r.tree.isEmpty() && "content".equals(uri.getScheme()))
                    for (folder in store.folders()) {
                        val relative = storage.relative(folder.uri, uri)
                        if (relative != null) {
                            r.tree = folder.uri
                            r.path = relative
                            break
                        }
                    }
                val location = r.copy()
                val neighbours: EbookBook.Neighbours =
                    object : EbookBook.Neighbours {
                        @Throws(IOException::class)
                        override fun document(path: String): DocRef {
                            if (location.tree.isEmpty()) {
                                val original = Uri.parse(location.uri)
                                if ("file".equals(original.getScheme())) {
                                    val parent =
                                        requireNotNull(
                                            File(requireNotNull(original.path)).parentFile
                                        )
                                    val child =
                                        File(parent, path.replaceFirst("^/".toRegex(), ""))
                                            .getCanonicalFile()
                                    if (
                                        !child
                                            .getPath()
                                            .startsWith(
                                                parent.getCanonicalPath() + File.separator
                                            ) || !child.isFile()
                                    )
                                        throw FileNotFoundException(path)
                                    val ref = DocRef(Uri.fromFile(child).toString())
                                    ref.name = child.getName()
                                    ref.mime = DocumentKind.mime(ref.name)
                                    return ref
                                }
                                throw FileNotFoundException(path)
                            }
                            val parent = SafePaths.parent(location.path)
                            val relative =
                                SafePaths.normalize(
                                    if (path.startsWith("/")) path.substring(1)
                                    else (if (parent.isEmpty()) "" else parent + "/") + path
                                )
                            val target = storage.resolve(location.tree, relative)
                            val ref = DocRef(target.toString())
                            ref.tree = location.tree
                            ref.path = relative
                            ref.name = storage.name(target)
                            ref.mime = storage.mime(target)
                            return ref
                        }

                        @Throws(IOException::class)
                        override fun open(path: String): InputStream {
                            return storage.open(Uri.parse(document(path).uri))
                        }

                        override fun remoteBase(): String {
                            return if (
                                location.uri.startsWith("http:") ||
                                    location.uri.startsWith("https:")
                            )
                                location.uri
                            else ""
                        }
                    }
                val format =
                    if (originalFingerprint == null) EbookBook.format(r.name, r.mime) else "epub"
                book =
                    EbookBook(
                        file,
                        r.name,
                        format,
                        Function { fingerprint: String ->
                            preference(r,"encoding","book_encoding_"+fingerprint)
                        },
                        neighbours,
                        originalFingerprint,
                    )
                r.title = book.title
                r.author = book.author
                if (r.chmPath.isEmpty() || book.entry(r.chmPath) == null) {
                    val firstChapter: Boolean = r.chmPath.isEmpty()
                    r.chmPath = book.home
                    if (!firstChapter || r.fragment.isEmpty()) r.fragment = book.homeFragment
                    r.codeY = 0f
                    r.y = r.codeY
                    r.x = r.y
                    r.bookAnchor = ""
                    r.bookProgress = 0f
                    r.bookOffset = r.bookProgress
                }
                val incoming = book.initialFragment(r.fragment)
                if (incoming != null) {
                    r.chmPath = incoming.path
                    r.fragment = incoming.fragment
                    r.y = 0f
                    r.x = r.y
                    r.bookAnchor = ""
                    r.bookProgress = 0f
                    r.bookOffset = r.bookProgress
                }
                r.cover = BookCover.save(context, book)
                return DocumentLoader.Prepared(
                    r,
                    false,
                    false,
                    format.equals("md") &&
                        r.tree.isEmpty() &&
                        TextCodec.localDependencies(book.html(book.home)),
                    file,
                    null,
                    book,
                )
            } catch (failure: Throwable) {
                if (
                    failure !is Exception &&
                        failure !is LinkageError &&
                        failure !is OutOfMemoryError
                )
                    throw failure

                if (book != null) book.close()
                file.delete()
                if (failure is CancellationException || failure is SecurityException)
                    throw failure
                if (failure is InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw CancellationException()
                }
                val word: Boolean = DocumentKind.word(r.name, r.mime)
                var message =
                    if (failure is OutOfMemoryError) "book_limit"
                    else if (failure is LinkageError) "book_engine" else failure.message
                if (word) {
                    if ("book_limit".equals(message)) message = "word_limit"
                    else if ("book_engine".equals(message)) message = "word_engine"
                    else if (message == null || !message.startsWith("word_"))
                        message = "word_invalid"
                }
                if (DocumentKind.richText(r.name, r.mime)) {
                    if ("book_limit".equals(message) || "word_limit".equals(message))
                        message = "document_limit"
                    else if (message == null || !message.startsWith("document_"))
                        message = "document_invalid"
                }
                throw IOException(
                    if (
                        message != null &&
                            (message.startsWith("book_") ||
                                message.startsWith("word_") ||
                                message.startsWith("document_"))
                    )
                        message
                    else "book_invalid",
                    failure,
                )
            }
        }
        if ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) {
            if (r.name.isEmpty()) r.name = uri.host.orEmpty()
            return DocumentLoader.Prepared(r, false, false, false, null, null, null)
        }
        val ext = DocumentKind.extension(r.name)
        val isArchive: Boolean = DocumentKind.archive(r.name, r.mime)
        val isText: Boolean = DocumentKind.text(r.name, r.mime)
        if (
            !isArchive &&
                !DocumentKind.supported(r.name) &&
                !listOf<String>(
                        "text/html",
                        "application/xhtml+xml",
                        "application/xml",
                        "text/xml",
                        "image/svg+xml",
                        "text/plain",
                        "text/css",
                        "text/javascript",
                        "application/javascript",
                        "application/json",
                    )
                    .contains(r.mime)
        )
            throw IOException("unsupported")
        val head: ByteArray
        storage.open(uri).use { `in` ->
            head = readHead(`in`, 8192)
        }
        val encoding = TextCodec.encoding(head)
        val sample = String(head, java.nio.charset.Charset.forName(encoding))
        if (!encoding.startsWith("UTF-16") && sample.indexOf('\u0000') >= 0)
            throw IOException("unsupported")
        var cache: File? = null
        if (isArchive) {
            var bytes: ByteArray
            try {
                bytes = TextCodec.read(storage.open(uri), TextCodec.ARCHIVE_LIMIT)
            } catch (e: IOException) {
                if ("limit".equals(e.message)) throw IOException("archive_limit")
                throw e
            }
            if (!TextCodec.isArchive(bytes)) throw IOException("archive")
            val prefs: SharedPreferences =
                context.getSharedPreferences("preferences", Context.MODE_PRIVATE)
            if (ReadingTheme.override(prefs, "html")) {
                val chrome: AppPalette = ReaderAppearance.palette(context, prefs)
                bytes =
                    ThemeArchive.apply(
                        bytes,
                        ReadingStyle(prefs, ReadingTheme.selected(prefs).palette(chrome), false),
                    )
            }
            cache = File(context.getCacheDir(), "archive-" + epoch + ".mht")
            FileOutputStream(cache).use { out ->
                out.write(bytes)
            }
        }
        if (r.tree.isEmpty() && "content".equals(uri.getScheme()))
            for (f in store.folders()) {
                val path = storage.relative(f.uri, uri)
                if (path != null) {
                    r.tree = f.uri
                    r.path = path
                    break
                }
            }
        val title = Pattern.compile("(?is)<title\\b[^>]*>(.*?)</title>").matcher(sample)
        if (!isArchive && title.find())
            r.title =
                android.text.Html.fromHtml(title.group(1), android.text.Html.FROM_HTML_MODE_LEGACY)
                    .toString()
                    .trim { it <= ' ' }
        return DocumentLoader.Prepared(
            r,
            isText,
            isArchive,
            !isText && !isArchive && r.tree.isEmpty() && TextCodec.localDependencies(sample),
            cache,
            null,
            null,
        )
    }

    @Throws(IOException::class)
    fun copyBook(uri: Uri, target: File) {
        var connection: HttpURLConnection? = null
        val stream: InputStream
        if ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) {
            var url: URL = URL(uri.toString())
            var redirects: Int = 0
            while (true) {
                if (!listOf<String>("http", "https").contains(url.getProtocol()))
                    throw IOException("book_invalid")
                if (!WebAccess.read(context).allowsHost(url.host)) throw IOException("network")
                connection = url.openConnection() as HttpURLConnection
                connection.setConnectTimeout(15000)
                connection.setReadTimeout(20000)
                connection.setInstanceFollowRedirects(false)
                val code: Int = connection.getResponseCode()
                if (code >= 300 && code < 400) {
                    val next = connection.getHeaderField("Location")
                    connection.disconnect()
                    if (next == null || redirects++ >= 5) throw IOException("book_invalid")
                    url = URL(url, next)
                    continue
                }
                if (code != 200) {
                    connection.disconnect()
                    throw IOException("book_invalid")
                }
                break
            }
            stream = connection.getInputStream()
        } else stream = storage.open(uri)
        try {
            stream.use { `in` ->
                FileOutputStream(target).use { out ->
                    val bytes: ByteArray = ByteArray(32768)
                    var total: Long = 0
                    var n: Int
                    while ((`in`.read(bytes).also { n = it }) != -1) {
                        BookContent.check()
                        if (
                            (n.let {
                                total += it
                                total
                            }) > PDF_LIMIT
                        )
                            throw IOException("book_limit")
                        out.write(bytes, 0, n)
                    }
                }
            }
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        const val PDF_LIMIT: Long = 256L * 1024 * 1024

        @Volatile
        @JvmField
        var djvuFactory: DocumentLoader.DjvuFactory =
            DocumentLoader.DjvuFactory { context: Context, file: File ->
                DjvuEngine(context, file)
            }
        @Volatile
        @JvmField
        var kindleFactory: MobiConverter.Factory =
            MobiConverter.Factory { context: Context, input: File ->
                MobiConverter.convert(context, input)
            }

        @JvmStatic
        @Throws(IOException::class)
        fun readHead(`in`: InputStream, limit: Int): ByteArray {
            val out: ByteArrayOutputStream = ByteArrayOutputStream()
            val b: ByteArray = ByteArray(minOf(8192, limit))
            while (out.size() < limit) {
                val n = `in`.read(b, 0, minOf(b.size, limit - out.size()))
                if (n == -1) break
                out.write(b, 0, n)
            }
            return out.toByteArray()
        }
    }
}
