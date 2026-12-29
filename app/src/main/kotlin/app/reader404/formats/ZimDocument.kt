package app.reader404.formats

import android.net.Uri
import android.os.CancellationSignal
import app.reader404.formats.zim.ZimArchive
import app.reader404.formats.zim.ZimBlob
import app.reader404.formats.zim.ZimEntry
import app.reader404.formats.zim.ZimException
import app.reader404.storage.SeekableSource
import app.reader404.storage.StorageAccess
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.nio.channels.ClosedChannelException
import java.text.Normalizer
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** On-demand document for background resource requests. No book copy or directory materialization. */
internal class ZimDocument private constructor(
    private val source: SeekableSource,
    private val archive: ZimArchive,
    uri: Uri,
) : Closeable {
    data class Version(
        val uri: String, val start: Long, val length: Long, val modified: Long?,
        val uuid: UUID, val trailer: String,
    )

    private val checksum = archive.storedChecksum()
    val version = Version(
        uri.toString(), source.start, source.length, source.modified,
        archive.uuid(), checksum.toHexString(),
    )
    val entryCount = archive.entryCount()
    val modern = archive.majorVersion() == 6 && archive.minorVersion() >= 1
    val catalog = ZimCatalog(this)
    val bytesRead get() = archive.bytesRead()
    val cachedBytes get() = archive.cachedBytes()

    private val lifecycle = ReentrantReadWriteLock(true)
    private val closing = AtomicBoolean()
    private val titleSearch = Mutex()
    private var closed = false
    private val streams = mutableSetOf<Resource>()
    private var retained = 0

    private fun checkVersion() {
        source.checkCurrent()
        if (!checksum.contentEquals(archive.storedChecksum())) throw SeekableSource.Changed()
    }

    private inline fun <T> access(validate: Boolean = true, operation: () -> T): T {
        try {
            return lifecycle.read {
                if (closing.get()) throw ClosedChannelException()
                if (validate) checkVersion()
                operation()
            }
        } catch (failure: Exception) {
            if (failure is SecurityException || failure is SeekableSource.Changed) {
                try {
                    close()
                } catch (cleanup: IOException) {
                    failure.addSuppressed(cleanup)
                }
            }
            throw failure
        }
    }

    fun mainPage(): ZimEntry? = access { archive.mainPage().orElse(null) }
    fun entry(index: Long): ZimEntry = access { archive.entry(index) }
    fun resolve(index: Long): ZimEntry = access { archive.resolve(index) }
    fun find(namespace: Char, path: String): ZimEntry? =
        access { archive.find(namespace, path).orElse(null) }

    data class Hit(val title: String, val key: String)
    data class Matches(val items: List<Hit>, val limited: Boolean)

    /** A null response means that this archive has no usable title table. */
    suspend fun searchTitles(text: String): Matches? = withContext(Dispatchers.IO) {
        val caller = coroutineContext.job
        titleSearch.withLock {
            access {
                val titles = archive.titles().orElse(null) ?: return@access null
                val query = text.trim().take(128)
                val hits = linkedMapOf<String, Hit>()
                var limited = false
                // Never fold keys inside the binary search. Each spelling has its own sorted range.
                val lower = query.lowercase()
                val prefixes = linkedSetOf(query, lower.replaceFirstChar { it.titlecase() }, lower, query.uppercase())
                val variants = prefixes.flatMap {
                    listOf(it, Normalizer.normalize(it, Normalizer.Form.NFC), Normalizer.normalize(it, Normalizer.Form.NFD))
                }.distinct()
                search@ for (prefix in variants) {
                    if (prefix.isEmpty() || prefix.length > 1024) continue
                    val entries = titles.prefix(prefix, 64) { !caller.isActive || closing.get() }
                    if (entries.size == 64) limited = true
                    for (entry in entries) {
                        caller.ensureActive()
                        val target = try {
                            if (entry.isRedirect) archive.resolve(entry.index()) else entry
                        } catch (_: ZimException) {
                            continue
                        }
                        if (!ZimCatalog.article(target)) continue
                        val key = ZimCatalog.key(target)
                        if (key in hits) continue
                        if (hits.size == MAX_HITS) {
                            limited = true
                            break@search
                        }
                        hits[key] = Hit(entry.title().take(512), key)
                    }
                }
                checkVersion()
                Matches(hits.values.toList(), limited)
            }
        }
    }

    /** The caller supplies a decoded archive key. Redirects use the target's MIME type. */
    fun resource(namespace: Char, path: String, limit: Long): Resource? = access {
        val found = archive.find(namespace, path).orElse(null) ?: return@access null
        val target = if (found.isRedirect) archive.resolve(found.index()) else found
        synchronized(streams) {
            if (streams.size >= MAX_STREAMS) throw IOException("zim_limit")
            val blob = archive.openBlob(target.index(), limit)
            try {
                checkVersion()
                if (blob.retainedBytes() > MAX_RETAINED - retained) throw IOException("zim_limit")
                Resource(target, blob).also {
                    streams.add(it)
                    retained += blob.retainedBytes()
                }
            } catch (failure: Throwable) {
                blob.close()
                throw failure
            }
        }
    }

    /** This full-file integrity check is never part of preparation. Do not interrupt a shared channel. */
    suspend fun verifyChecksum(): Boolean = withContext(Dispatchers.IO) {
        val caller = coroutineContext.job
        access {
            var blocks = 0
            archive.verifyChecksum {
                // Recheck the grant during long scans without a provider call on every 64 KiB block.
                if (++blocks % 16 == 0) source.checkCurrent()
                !caller.isActive || closing.get()
            }.also { checkVersion() }
        }
    }

    inner class Resource internal constructor(val entry: ZimEntry, private val blob: ZimBlob) :
        InputStream() {
        val length = blob.length()
        private var untilVersionCheck = 0

        // Avoid rereading the trailer for every byte when a consumer uses read().
        private inline fun readChunk(operation: () -> Int): Int = access(validate = false) {
            synchronized(blob) {
                if (untilVersionCheck <= 0) {
                    checkVersion()
                    untilVersionCheck = 64 * 1024
                } else source.checkGrant()
                operation()
            }
        }

        override fun read(): Int = readChunk {
            blob.read().also { if (it >= 0) untilVersionCheck-- }
        }
        override fun read(bytes: ByteArray, off: Int, len: Int): Int =
            readChunk {
                blob.read(bytes, off, len).also { if (it > 0) untilVersionCheck -= it }
            }

        override fun close() {
            synchronized(streams) {
                if (streams.remove(this)) {
                    retained -= blob.retainedBytes()
                    synchronized(blob) { blob.close() }
                }
            }
        }
    }

    /** Wait for accepted reads, then detach idle streams even if a renderer forgot to close one. */
    override fun close() {
        closing.set(true)
        lifecycle.write {
            if (closed) return
            closed = true
            synchronized(streams) { streams.toList().forEach { it.close() } }
            try {
                archive.close()
            } finally {
                source.close()
            }
        }
    }

    companion object {
        private const val MAX_HITS = 32
        private const val MAX_STREAMS = 32
        private const val MAX_RETAINED = 32 * 1024 * 1024

        internal fun open(storage: StorageAccess, uri: Uri, cancel: CancellationSignal): ZimDocument {
            val source = SeekableSource.open(storage, uri, cancel)
            try {
                val archive = ZimArchive.openRange(source.channel, source.start, source.length) {
                    cancel.isCanceled
                }
                try {
                    return ZimDocument(source, archive, uri).also {
                        source.checkCurrent()
                        cancel.throwIfCanceled()
                    }
                } catch (failure: Throwable) {
                    archive.close()
                    throw failure
                }
            } catch (failure: Throwable) {
                source.close()
                throw failure
            }
        }
    }
}
