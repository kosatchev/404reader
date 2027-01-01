package app.reader404.reader

import app.reader404.R
import app.reader404.formats.CodeRenderer
import app.reader404.formats.TextCodec
import app.reader404.library.DocumentSnapshot
import app.reader404.storage.StorageAccess

import android.net.Uri
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class SourceRequest(
    val document: DocumentSnapshot,
    val palette: AppPalette,
    val archive: Boolean,
    val network: WebAccess,
) {
    val key: List<Any>
        get() = document.restore().let { listOf(it.uri, it.chmPath, palette, archive, network) }
}

internal data class SourcePayload(
    val text: String,
    val html: String,
    val rendered: ByteArray,
    val plain: Boolean,
)

internal sealed interface SourceLoadState {
    data object Idle : SourceLoadState

    data class Loading(val token: Int) : SourceLoadState

    data class Available(val token: Int, val payload: SourcePayload) : SourceLoadState

    data class Failed(val token: Int, val message: Int) : SourceLoadState
}

/** A single cancellable HTTP transfer. A retired transfer cannot disconnect a later request. */
internal class SourceTransfer : Closeable {
    private val cancelled = AtomicBoolean(false)
    private val connection = AtomicReference<HttpURLConnection>()

    fun check() {
        if (cancelled.get() || Thread.currentThread().isInterrupted) throw CancellationException()
    }

    fun connect(url: URL): HttpURLConnection {
        check()
        val value = url.openConnection() as HttpURLConnection
        value.connectTimeout = 15000
        value.readTimeout = 15000
        value.instanceFollowRedirects = false
        connection.set(value)
        if (cancelled.get()) {
            value.disconnect()
            throw CancellationException()
        }
        return value
    }

    fun disconnect(value: HttpURLConnection) {
        value.disconnect()
        connection.compareAndSet(value, null)
    }

    override fun close() {
        cancelled.set(true)
        connection.getAndSet(null)?.disconnect()
    }
}

/** App-context reads and CPU rendering; neither a request nor its worker contains an Activity. */
internal class SourceRenderer(private val storage: StorageAccess) {
    private data class Content(val bytes: ByteArray, val charset: String?)

    private fun bytes(
        request: SourceRequest,
        lease: ReadingDocument.Lease?,
        transfer: SourceTransfer,
    ): Content {
        transfer.check()
        val ref = request.document.restore()
        val book = lease?.prepared?.chm
        if (ref.chmPath.isNotEmpty() && book != null)
            return Content(book.source(ref.chmPath).toByteArray(Charsets.UTF_8), "UTF-8")
        if (!ref.uri.startsWith("http:") && !ref.uri.startsWith("https:"))
            return Content(
                storage.open(Uri.parse(ref.uri)).use { TextCodec.read(it, TextCodec.SOURCE_LIMIT) },
                null,
            )
        var url = ref.uri
        repeat(6) {
            transfer.check()
            val target = URL(url)
            if (target.protocol !in listOf("http", "https")) throw IOException("unsupported")
            if (!request.network.allowsHost(target.host)) throw IOException("network")
            val connection = transfer.connect(target)
            try {
                val status = connection.responseCode
                if (status in 300..399) {
                    url =
                        URL(
                                target,
                                connection.getHeaderField("Location")
                                    ?: throw IOException("network"),
                            )
                            .toString()
                } else {
                    if (status !in 200..299) throw IOException("network")
                    val charset =
                        Regex("(?i)charset\\s*=\\s*[\"']?([^;\\s\"']+)")
                            .find(connection.contentType.orEmpty())
                            ?.groupValues
                            ?.get(1)
                    return Content(
                        connection.inputStream.use { input ->
                            TextCodec.read(input, TextCodec.SOURCE_LIMIT)
                        },
                        charset,
                    )
                }
            } finally {
                transfer.disconnect(connection)
            }
        }
        throw IOException("network")
    }

    fun render(
        request: SourceRequest,
        lease: ReadingDocument.Lease?,
        transfer: SourceTransfer,
    ): SourcePayload {
        val content = bytes(request, lease, transfer)
        transfer.check()
        val text =
            try {
                TextCodec.decode(content.bytes, content.charset)
            } catch (failure: IOException) {
                if (!request.archive) throw failure else content.bytes.toString(Charsets.ISO_8859_1)
            }
        val html = CodeRenderer.render(text, request.palette)
        transfer.check()
        val plain =
            text.toByteArray(Charsets.UTF_8).size > TextCodec.HIGHLIGHT_LIMIT ||
                text.replace("\r\n", "\n").replace('\r', '\n').count { it == '\n' } >= 4000
        return SourcePayload(text, html, html.toByteArray(Charsets.UTF_8), plain)
    }
}

/**
 * Rendering and an in-flight transfer survive UI recreation. Content is retained only while open.
 */
internal class SourceLoading(
    private val scope: CoroutineScope,
    private val renderer: SourceRenderer,
) : Closeable {
    private val state = MutableStateFlow<SourceLoadState>(SourceLoadState.Idle)
    val changes = state.asStateFlow()
    private val jobs = ConcurrentHashMap.newKeySet<Job>()
    private val permits = Semaphore(2)
    private var serial = 0
    private var key: List<Any>? = null
    private var resource: ReadingDocument? = null
    private var transfer: SourceTransfer? = null
    private var task: Job? = null
    private var closed = false

    fun select(request: SourceRequest, document: ReadingDocument?): Int {
        check(!closed)
        val nextKey = request.key
        if (
            nextKey == key &&
                document === resource &&
                state.value !is SourceLoadState.Failed &&
                state.value !is SourceLoadState.Idle
        )
            return serial
        cancel()
        val token = ++serial
        key = nextKey
        resource = document
        val lease = document?.attach()
        val input = SourceTransfer()
        transfer = input
        state.value = SourceLoadState.Loading(token)
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val payload = permits.withPermit {
                        runInterruptible(Dispatchers.IO) { renderer.render(request, lease, input) }
                    }
                    ensureActive()
                    if (token == serial && !closed)
                        state.value = SourceLoadState.Available(token, payload)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (token == serial && !closed)
                        state.value =
                            SourceLoadState.Failed(
                                token,
                                when (failure.message) {
                                    "limit" -> R.string.source_limit
                                    "encoding" -> R.string.encoding_error
                                    else -> R.string.source_error
                                },
                            )
                } finally {
                    input.close()
                }
            }
        task = job
        jobs.add(job)
        job.invokeOnCompletion {
            lease?.close()
            jobs.remove(job)
        }
        job.start()
        return token
    }

    fun cancel() {
        ++serial
        transfer?.close()
        transfer = null
        task?.cancel()
        task = null
        key = null
        resource = null
        state.value = SourceLoadState.Idle
    }

    suspend fun awaitClosed() {
        ArrayList(jobs).joinAll()
    }

    override fun close() {
        if (!closed) {
            closed = true
            cancel()
        }
    }
}
