package app.reader404.formats

import android.content.Context
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.RectF
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.function.BooleanSupplier
import java.util.function.Function
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sqrt

/** Persistent OCR layer; preserves native text when no selected OCR layer exists. */
internal class OcrPdfEngine(
    private val nativePdf: PdfEngine,
    private val cache: OcrCache,
    private val fingerprint: String,
    profile: OcrProfile,
    private val revision: Function<OcrProfile, String>,
    private val recognizers: OcrRecognizer.Factory,
) : PdfEngine {
    @JvmRecord
    data class Outcome(
        val recognized: Int,
        val skipped: Int,
        val failed: Int,
        val cancelled: Boolean,
        val error: String,
    )

    interface Listener {
        fun progress(completed: Int, total: Int, page: Int, percent: Int)

        fun finished(outcome: Outcome)
    }

    private val ocrThread = java.util.concurrent.atomic.AtomicReference<Thread>()
    @Volatile private var closeFailure: Throwable? = null
    private val ocrWorker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "reader404-ocr").apply {
            priority = Thread.MIN_PRIORITY
            ocrThread.set(this)
        }
    }
    @Volatile private var profile = profile
    @Volatile private var currentJob: Job? = null
    @Volatile private var closed = false
    fun interface PortableRead { fun get(profile: OcrProfile, revision: String, page: Int): OcrPage? }
    fun interface PortableWrite { fun put(profile: OcrProfile, revision: String, page: Int, result: String, epoch: Long) }
    @Volatile private var portableRead: PortableRead? = null
    @Volatile private var portableWrite: PortableWrite? = null
    @Volatile private var portableFlush: (() -> Unit)? = null
    @Volatile private var portableRevision: () -> Long = { 0L }
    private data class LayerKey(val profile: OcrProfile, val model: String, val page: Int,
        val epoch: Long, val portable: Long)
    private val portableLayers = object : android.util.LruCache<LayerKey, OcrPage>(8 * 1024 * 1024) {
        override fun sizeOf(key: LayerKey, value: OcrPage) = value.text.length * 2 + value.words.size * 80 + 128
    }
    private val recognizedRevision = java.util.concurrent.atomic.AtomicLong()
    private data class TextVersion(val profile: OcrProfile, val model: String, val epoch: Long,
        val portable: Long, val recognized: Long)
    override fun textVersion(): Any = profile.let {
        TextVersion(it, revision.apply(it), OcrCache.epoch(), portableRevision(), recognizedRevision.get())
    }
    @JvmOverloads
    fun portable(read: PortableRead, write: PortableWrite, flush: () -> Unit = {}, version: () -> Long = { 0L }) {
        portableLayers.evictAll()
        recognizedRevision.incrementAndGet()
        portableRead=read; portableWrite=write; portableFlush=flush; portableRevision=version
    }
    fun eachSaved(action: (OcrProfile,String,Int,String)->Unit) {cache.each(fingerprint,action)}
    fun fingerprint(): String = fingerprint
    private fun cached(selected: OcrProfile,page: Int): OcrPage? {
        val model=revision.apply(selected)
        cache.get(fingerprint,selected,model,page)?.let { return it }
        val key = LayerKey(selected, model, page, OcrCache.epoch(), portableRevision())
        portableLayers.get(key)?.let { return it }
        val value = portableRead?.get(selected,model,page) ?: return null
        if (key.epoch == OcrCache.epoch() && key.portable == portableRevision()) portableLayers.put(key,value)
        return value
    }

    fun profile(): OcrProfile = profile

    fun profile(next: OcrProfile) {
        if (profile != next) {
            cancel()
            profile = next
            portableLayers.evictAll()
        }
    }

    fun layer(page: Int): OcrPage? {
        if (closed) return null
        return try {
            val selected = profile
            cached(selected, page)
        } catch (_: SQLiteException) {
            null
        }
    }

    override fun sizes() = nativePdf.sizes()

    override fun title() = nativePdf.title()

    override fun outline() = nativePdf.outline()

    override fun render(
        page: Int,
        width: Int,
        height: Int,
        left: Int,
        top: Int,
        tileWidth: Int,
        tileHeight: Int,
    ) = nativePdf.render(page, width, height, left, top, tileWidth, tileHeight)

    override fun links(page: Int) = nativePdf.links(page)

    override fun text(page: Int): String =
        layer(page)?.takeIf { it.text.isNotEmpty() }?.text ?: nativePdf.text(page)

    override fun textRegion(page: Int, area: RectF, start: Int, end: Int, cancelled: BooleanSupplier): String {
        val ocr = layer(page)?.takeIf { it.text.isNotEmpty() }
        return if (ocr == null) nativePdf.textRegion(page, area, start, end, cancelled)
        else PdfTextRegion.extract(ocr.text, area, start, end, cancelled, ocr::bounds)
    }

    override fun search(
        page: Int,
        query: String,
        cancelled: BooleanSupplier,
    ): List<PdfEngine.Match> =
        layer(page)?.takeIf { it.text.isNotEmpty() }?.search(page, query, cancelled)
            ?: nativePdf.search(page, query, cancelled)

    override fun bounds(match: PdfEngine.Match): List<RectF> =
        if (!match.ocr) nativePdf.bounds(match)
        else layer(match.page)?.bounds(match.start, match.count) ?: emptyList()

    override fun select(page: Int, x: Float, y: Float, anchor: Int?): PdfEngine.Selection? {
        val ocr = layer(page)
        return if (ocr != null && ocr.text.isNotEmpty()) ocr.select(page, x, y, anchor)
        else nativePdf.select(page, x, y, anchor)
    }

    fun busy(): Boolean = currentJob?.let { !it.done } == true

    @Synchronized
    fun recognize(first: Int, last: Int, skipReady: Boolean, listener: Listener) {
        if (closed) return
        cancel()
        val job = Job(first, last, skipReady, profile, listener)
        currentJob = job
        ocrWorker.execute(job)
    }

    fun cancel() {
        currentJob?.cancel()
    }

    private inner class Job(
        first: Int,
        last: Int,
        val skipReady: Boolean,
        val selected: OcrProfile,
        val listener: Listener,
    ) : Runnable {
        val first = first.coerceAtLeast(0)
        val last = last.coerceAtMost(sizes().lastIndex)
        val modelRevision = revision.apply(selected)
        val cacheEpoch = OcrCache.epoch()
        @Volatile var cancellationRequested = false
        @Volatile var done = false
        @Volatile var active: OcrRecognizer? = null
        var recognized = 0
        var skipped = 0
        var failed = 0
        var lastError = ""

        fun cancelled(): Boolean =
            cancellationRequested || closed || profile != selected || cacheEpoch != OcrCache.epoch()

        fun cancel() {
            cancellationRequested = true
            active?.cancel()
        }

        override fun run() {
            val total = (last - first + 1).coerceAtLeast(0)
            var completed = 0
            try {
                for (page in first..last) {
                    OcrModels.check(::cancelled)
                    val finished = completed
                    listener.progress(completed, total, page, 0)
                    var ready = cached(selected, page) != null
                    if (skipReady && !ready) {
                        try {
                            ready = nativePdf.text(page).trim().isNotEmpty()
                        } catch (_: RuntimeException) {}
                    }
                    if (skipReady && ready) {
                        skipped++
                        completed++
                        listener.progress(completed, total, page, 100)
                        continue
                    }
                    if (active == null) {
                        try {
                            active = recognizers.open(selected, ::cancelled)
                            OcrModels.check(::cancelled)
                        } catch (failure: CancellationException) {
                            throw failure
                        } catch (failure: Exception) {
                            failed++
                            lastError = errorCode(failure)
                            break
                        } catch (failure: LinkageError) {
                            failed++
                            lastError = errorCode(failure)
                            break
                        } catch (failure: OutOfMemoryError) {
                            failed++
                            lastError = errorCode(failure)
                            break
                        }
                    }
                    var bitmap: Bitmap? = null
                    try {
                        val size = rasterSize(sizes()[page])
                        bitmap = nativePdf.render(page, size[0], size[1], 0, 0, size[0], size[1])
                        OcrModels.check(::cancelled)
                        var previous = -1
                        val text =
                            active!!.recognize(bitmap, ::cancelled) { percent ->
                                if (cancelled()) {
                                    active?.cancel()
                                } else {
                                    val step = percent.coerceIn(0, 100)
                                    if (step / 5 != previous / 5) {
                                        previous = step
                                        listener.progress(finished, total, page, step)
                                    }
                                }
                            }
                        OcrModels.check(::cancelled)
                        cache.put(fingerprint, selected, modelRevision, page, text, cacheEpoch)
                        recognizedRevision.incrementAndGet()
                        portableWrite?.put(selected,modelRevision,page,text.json(),cacheEpoch)
                        recognized++
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        failed++
                        lastError = errorCode(failure)
                    } catch (failure: LinkageError) {
                        failed++
                        lastError = errorCode(failure)
                    } catch (failure: OutOfMemoryError) {
                        failed++
                        lastError = errorCode(failure)
                    } finally {
                        bitmap?.recycle()
                    }
                    completed++
                    listener.progress(completed, total, page, 100)
                }
            } catch (_: CancellationException) {
                cancellationRequested = true
            } catch (failure: RuntimeException) {
                failed++
                lastError = errorCode(failure)
            } catch (failure: LinkageError) {
                failed++
                lastError = errorCode(failure)
            } catch (failure: OutOfMemoryError) {
                failed++
                lastError = errorCode(failure)
            } finally {
                active?.close()
                active = null
                done = true
                portableFlush?.invoke()
                listener.finished(Outcome(recognized, skipped, failed, cancelled(), lastError))
            }
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        portableLayers.evictAll()
        cancel()
        ocrWorker.execute {
            var failure: Throwable? = null
            try {
                cache.close()
            } catch (problem: Throwable) {
                failure = problem
            }
            try {
                nativePdf.close()
            } catch (problem: Throwable) {
                if (failure == null) failure = problem else failure.addSuppressed(problem)
            }
            closeFailure = failure
        }
        ocrWorker.shutdown()
    }

    /** Called by the document owner on IO, after requesting close. */
    fun awaitClosed() {
        check(closed)
        check(Thread.currentThread() !== ocrThread.get())
        ocrWorker.awaitTermination(Long.MAX_VALUE, java.util.concurrent.TimeUnit.NANOSECONDS)
        closeFailure?.let { throw it }
    }

    companion object {
        @JvmStatic
        @Throws(Exception::class)
        fun open(context: Context, file: File, password: String?): PdfEngine {
            val pdf = PdfiumEngine(file, password)
            try {
                val models = OcrModels(context)
                return OcrPdfEngine(
                    pdf,
                    OcrCache(context),
                    OcrModels.hash(file) { Thread.currentThread().isInterrupted },
                    OcrProfile.selected(
                        context.getSharedPreferences("preferences", Context.MODE_PRIVATE)
                    ),
                    models::revision,
                    { profile, cancelled -> TesseractRecognizer(models, profile, cancelled) },
                )
            } catch (failure: Exception) {
                pdf.close()
                throw failure
            } catch (failure: LinkageError) {
                pdf.close()
                throw failure
            }
        }

        @JvmStatic
        fun rasterSize(page: PdfEngine.PageSize): IntArray {
            val scale =
                min(
                    300.0 / 72,
                    min(
                        4000.0 / maxOf(page.width, page.height),
                        sqrt(8_000_000.0 / (page.width.toDouble() * page.height)),
                    ),
                )
            return intArrayOf(
                floor(page.width * scale).toInt().coerceAtLeast(1),
                floor(page.height * scale).toInt().coerceAtLeast(1),
            )
        }

        @JvmStatic
        fun errorCode(error: Throwable): String =
            when {
                error is OutOfMemoryError -> "memory"
                error is LinkageError -> "engine"
                error is IllegalArgumentException && error.message == "ocr_limit" -> "limit"
                error is IOException -> "models"
                else -> "page"
            }
    }
}
