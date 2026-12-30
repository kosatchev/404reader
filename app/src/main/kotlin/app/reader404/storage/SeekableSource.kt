package app.reader404.storage

import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import app.reader404.formats.zim.ZimSource
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer

/** A read-only local file or a bounded asset. No stream-to-file fallback. */
internal class SeekableSource private constructor(
    private val stream: FileInputStream,
    val start: Long,
    val length: Long,
    private val physicalSize: Long,
    private val file: File?,
    private val grant: (() -> Boolean)?,
) : ZimSource {
    class Changed : IOException("zim_changed")

    private val channel = stream.channel
    val modified: Long? = file?.lastModified()

    override fun isOpen() = channel.isOpen
    override fun size() = length

    override fun read(target: ByteBuffer, position: Long): Int {
        if (position < 0 || position > length - target.remaining()) throw IOException("zim_range")
        return channel.read(target, start + position)
    }

    override fun checkAccess() {
        if (grant?.invoke() == false) throw SecurityException("Document read permission revoked")
    }

    override fun checkCurrent() {
        checkAccess()
        if (channel.size() != physicalSize ||
            (file != null && (file.length() != physicalSize || file.lastModified() != modified))) {
            throw Changed()
        }
    }

    override fun close() = stream.close()

    /** A reopened part must still refer to the same asset range. */
    data class Identity(val start: Long, val length: Long, val size: Long, val modified: Long?, val granted: Boolean)
    val identity get() = Identity(start, length, physicalSize, modified, grant != null)

    companion object {
        fun open(storage: StorageAccess, uri: Uri, cancel: CancellationSignal): SeekableSource {
            cancel.throwIfCanceled()
            val file = when (uri.scheme) {
                "file" -> File(uri.path ?: throw FileNotFoundException())
                "content" -> null
                else -> throw IOException("unsupported")
            }
            // Own providers and broadly readable files may have no explicit URI grant.
            val granted = file == null && storage.hasReadGrant(uri)
            val asset = if (file == null) storage.openAsset(uri, cancel) else null
            val stream = try {
                if (asset == null) FileInputStream(requireNotNull(file))
                else ParcelFileDescriptor.AutoCloseInputStream(asset.parcelFileDescriptor)
            } catch (failure: Throwable) {
                asset?.close()
                throw failure
            }
            try {
                cancel.throwIfCanceled()
                val start = asset?.startOffset ?: 0L
                val declared = asset?.declaredLength ?: AssetFileDescriptor.UNKNOWN_LENGTH
                val size = try {
                    // Querying the position fails on pipes without consuming or blocking on data.
                    stream.channel.position()
                    stream.channel.size()
                } catch (failure: IOException) {
                    throw IOException("zim_seek", failure)
                }
                if (size < 0 || (asset != null && size == 0L && declared != 0L)) {
                    throw IOException("zim_seek")
                }
                if (start < 0 || start > size || declared < AssetFileDescriptor.UNKNOWN_LENGTH ||
                    declared > size - start) throw IOException("zim_range")
                val length = if (declared == AssetFileDescriptor.UNKNOWN_LENGTH) size - start else declared
                return SeekableSource(
                    stream, start, length, size, file, if (granted) ({ storage.hasReadGrant(uri) }) else null,
                )
            } catch (failure: Throwable) {
                try {
                    stream.close()
                } catch (cleanup: IOException) {
                    failure.addSuppressed(cleanup)
                }
                throw failure
            }
        }
    }
}
