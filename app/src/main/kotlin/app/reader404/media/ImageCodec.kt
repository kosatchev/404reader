package app.reader404.media

import app.reader404.TiffNative
import app.reader404.formats.TextCodec
import app.reader404.reader.DocumentKind
import app.reader404.reader.DocumentLoader
import app.reader404.storage.StorageAccess

import android.content.Context
import android.graphics.*
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.caverock.androidsvg.SVG
import com.github.penfeizhou.animation.FrameAnimationDrawable
import com.github.penfeizhou.animation.apng.APNGDrawable
import com.github.penfeizhou.animation.gif.GifDrawable
import com.github.penfeizhou.animation.webp.WebPDrawable
import com.radzivon.bartoshyk.avif.coder.*
import java.io.*
import java.util.*
import java.util.zip.GZIPInputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

internal class ImageCodec(@JvmField val context: Context, @JvmField val storage: StorageAccess) : AutoCloseable {
    private data class CachedSource(val file: File, val generation: Long, val bytes: Long)
    private val sourceGeneration = java.util.concurrent.atomic.AtomicLong()
    private val seekableSources = LinkedHashMap<String, CachedSource>(4, .75f, true)
    private var sourceBytes = 0L
    private var sourcesClosed = false

    /** Refresh is main-thread safe; copying/eviction remain on the owning decoder. */
    fun invalidateSources() { sourceGeneration.incrementAndGet() }

    private fun removeSource(key: String) {
        seekableSources.remove(key)?.let { sourceBytes -= it.bytes; it.file.delete() }
    }

    @Synchronized override fun close() {
        sourcesClosed = true
        seekableSources.values.forEach { it.file.delete() }
        seekableSources.clear(); sourceBytes = 0
    }
    @JvmRecord
    data class Metadata(
        val width: Int,
        val height: Int,
        val orientation: Int,
        val animated: Boolean,
        val kind: String,
    ) {
        fun ratio(): Float = height / maxOf(1, width).toFloat()
    }

    @JvmRecord data class Raster(val bitmap: Bitmap, val area: RectF)

    @JvmRecord
    data class Animation(val drawable: FrameAnimationDrawable<*>, val file: File) : AutoCloseable {
        override fun close() {
            drawable.setCallback(null)
            drawable.stop()
            file.delete()
        }
    }

    @Throws(IOException::class)
    fun bytes(uri: Uri, limit: Long): ByteArray {
        storage.open(uri).use { `in` ->
            ByteArrayOutputStream().use { out ->
                val buffer = ByteArray(32768)
                var n: Int
                var total: Long = 0
                while ((`in`.read(buffer).also { n = it }) != -1) {
                    check()
                    if (
                        (n.let {
                            total += it
                            total
                        }) > limit
                    )
                        throw IOException("image_limit")
                    out.write(buffer, 0, n)
                }
                return out.toByteArray()
            }
        }
    }

    @Throws(Exception::class)
    fun inspect(uri: Uri, name: String): ImageCodec.Metadata {
        var kind = DocumentKind.extension(name)
        val signature: ByteArray
        storage.open(uri).use { `in` ->
            signature = DocumentLoader.readHead(`in`, 128)
        }
        val asciiSignature = String(signature, java.nio.charset.StandardCharsets.ISO_8859_1)
        if (
            signature.size >= 3 &&
                (signature[0].toInt() and 255) == 255 &&
                (signature[1].toInt() and 255) == 216
        )
            kind = "jpg"
        else if (asciiSignature.startsWith("GIF8")) kind = "gif"
        else if (
            signature.size >= 8 &&
                (signature[0].toInt() and 255) == 137 &&
                asciiSignature.substring(1).startsWith("PNG")
        )
            kind = "png"
        else if (asciiSignature.startsWith("RIFF") && asciiSignature.contains("WEBP")) kind = "webp"
        else if (
            asciiSignature.startsWith("II*\u0000") ||
                asciiSignature.startsWith("MM\u0000*") ||
                asciiSignature.startsWith("II+\u0000") ||
                asciiSignature.startsWith("MM\u0000+")
        )
            kind = "tiff"
        else if (asciiSignature.contains("ftypavif") || asciiSignature.contains("ftypavis"))
            kind = "avif"
        else if (
            asciiSignature.contains("ftypheic") ||
                asciiSignature.contains("ftypheix") ||
                asciiSignature.contains("ftypmif1") ||
                asciiSignature.contains("ftypmsf1")
        )
            kind = "heif"
        else if (!ImageKinds.EXTENSIONS.contains(kind) && "image/svg+xml".equals(storage.mime(uri)))
            kind = "svg"
        if (kind.equals("svg") || kind.equals("svgz")) {
            val svg = svg(uri, kind)
            var w: Float = svg.getDocumentWidth()
            var h: Float = svg.getDocumentHeight()
            val vb: RectF? = svg.getDocumentViewBox()
            if (w <= 0 || h <= 0) {
                w = if (vb == null) 800f else vb.width()
                h = if (vb == null) 1000f else vb.height()
            }
            return valid(ceil(w.toDouble()).toInt(), ceil(h.toDouble()).toInt(), 1, false, "svg")
        }
        if (kind.equals("tif") || kind.equals("tiff")) {
            tiffInput(uri).use { input ->
                val info = TiffNative.info(input.fd.getFd())
                if (info == null || info.size != 3) throw IOException("image_invalid")
                val o: Int = info[2]
                return valid(
                    if (o >= 5) info[1] else info[0],
                    if (o >= 5) info[0] else info[1],
                    o,
                    false,
                    "tiff",
                )
            }
        }
        if (mutableListOf<String>("avif", "heic", "heif").contains(kind)) {
            try {
                val data = bytes(uri, CONTAINER_LIMIT)
                val size = Coder().getSize(data)
                if (size == null || size.getWidth().toLong() * size.getHeight() > 32000000)
                    throw IOException("image_limit")
                return valid(size.getWidth(), size.getHeight(), 1, false, kind)
            } catch (failure: Exception) {
                val bounds: BitmapFactory.Options = BitmapFactory.Options()
                bounds.inJustDecodeBounds = true
                storage.open(uri).use { `in` ->
                    BitmapFactory.decodeStream(`in`, null, bounds)
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw failure
                if (bounds.outWidth.toLong() * bounds.outHeight > 32000000)
                    throw IOException("image_limit")
                return valid(bounds.outWidth, bounds.outHeight, 1, false, kind)
            } catch (failure: LinkageError) {
                val bounds: BitmapFactory.Options = BitmapFactory.Options()
                bounds.inJustDecodeBounds = true
                storage.open(uri).use { `in` ->
                    BitmapFactory.decodeStream(`in`, null, bounds)
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw failure
                if (bounds.outWidth.toLong() * bounds.outHeight > 32000000)
                    throw IOException("image_limit")
                return valid(bounds.outWidth, bounds.outHeight, 1, false, kind)
            }
        }
        val options: BitmapFactory.Options = BitmapFactory.Options()
        options.inJustDecodeBounds = true
        storage.open(uri).use { `in` ->
            BitmapFactory.decodeStream(`in`, null, options)
        }
        var orientation: Int = 1
        if (mutableListOf<String>("jpg", "jpeg", "jpe", "jfif").contains(kind))
            storage.open(uri).use { `in` ->
                orientation = ExifInterface(`in`).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
            }
        var animated: Boolean = false
        if (mutableListOf<String>("gif", "webp", "png", "apng").contains(kind)) {
            val motion = storage.open(uri).use { ImageMotion.probe(it).kind }
            animated = motion == ImageMotion.Kind.ANIMATED ||
                motion == ImageMotion.Kind.UNKNOWN && kind == "gif"
            if (kind == "png" && motion == ImageMotion.Kind.ANIMATED) kind = "apng"
        }
        return valid(
            if (orientation >= 5) options.outHeight else options.outWidth,
            if (orientation >= 5) options.outWidth else options.outHeight,
            orientation,
            animated,
            kind,
        )
    }

    fun dpi(uri: Uri): Float {
        try {
            storage.open(uri).use { `in` ->
                val exif: ExifInterface = ExifInterface(`in`)
                var resolution: Double = exif.getAttributeDouble("XResolution", 0.0)
                if (exif.getAttributeInt("ResolutionUnit", 2) == 3) resolution *= 2.54
                return if (resolution >= 36 && resolution <= 4800) resolution.toFloat() else 160f
            }
        } catch (ignored: Exception) {
            return 160f
        }
    }

    @JvmRecord
    data class TiffInput(val fd: ParcelFileDescriptor, val cache: File?) : AutoCloseable {
        @Throws(IOException::class)
        override fun close() {
            fd.close()
        }
    }

    @Throws(IOException::class)
    @Synchronized
    fun tiffInput(uri: Uri): ImageCodec.TiffInput {
        check()
        if (sourcesClosed) throw IOException("image_closed")
        val generation = sourceGeneration.get()
        for (key in seekableSources.keys.toList())
            if (seekableSources[key]?.generation != generation) removeSource(key)
        val key = uri.toString()
        seekableSources[key]?.let {
            if (it.file.isFile) return TiffInput(ParcelFileDescriptor.open(it.file, ParcelFileDescriptor.MODE_READ_ONLY), it.file)
            removeSource(key)
        }
        val fd = openDescriptor(uri)
        try {
            android.system.Os.lseek(fd.getFileDescriptor(), 0, android.system.OsConstants.SEEK_SET)
            return ImageCodec.TiffInput(fd, null)
        } catch (nonseekable: android.system.ErrnoException) {
            fd.close()
        }
        val file: File = File.createTempFile("image-seekable-", ".data", context.getCacheDir())
        try {
            while (seekableSources.size >= 4) removeSource(seekableSources.keys.first())
            storage.open(uri).use { `in` ->
                FileOutputStream(file).use { out ->
                    val buffer = ByteArray(65536)
                    var n: Int
                    var total: Long = 0
                    while ((`in`.read(buffer).also { n = it }) != -1) {
                        check()
                        if (
                            (n.let {
                                total += it
                                total
                            }) > 256L * 1024 * 1024
                        )
                            throw IOException("image_limit")
                        while (sourceBytes + total > 256L * 1024 * 1024 && seekableSources.isNotEmpty())
                            removeSource(seekableSources.keys.first())
                        out.write(buffer, 0, n)
                    }
                }
            }
            if (generation != sourceGeneration.get()) throw InterruptedIOException("image_changed")
            val input = ImageCodec.TiffInput(
                ParcelFileDescriptor.open(
                    file,
                    ParcelFileDescriptor.MODE_READ_ONLY,
                ),
                file,
            )
            seekableSources[key] = CachedSource(file, generation, file.length())
            sourceBytes += file.length()
            return input
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    @Throws(IOException::class)
    fun openDescriptor(uri: Uri): ParcelFileDescriptor {
        val fd =
            if ("file".equals(uri.getScheme()))
                ParcelFileDescriptor.open(
                    File(requireNotNull(uri.path)),
                    ParcelFileDescriptor.MODE_READ_ONLY,
                )
            else storage.resolver.openFileDescriptor(uri, "r")
        if (fd == null) throw IOException("access")
        return fd
    }

    @Throws(Exception::class)
    fun svg(uri: Uri, kind: String): SVG {
        val data: ByteArray
        if (kind.equals("svgz")) {
            storage.open(uri).use { raw ->
                GZIPInputStream(raw).use { `in` ->
                    ByteArrayOutputStream().use { out ->
                        val b = ByteArray(8192)
                        var n: Int
                        while ((`in`.read(b).also { n = it }) != -1) {
                            check()
                            if (out.size() + n > 4 * 1024 * 1024) throw IOException("image_limit")
                            out.write(b, 0, n)
                        }
                        data = out.toByteArray()
                    }
                }
            }
        } else data = bytes(uri, (4 * 1024 * 1024).toLong())
        val text = TextCodec.decode(data)
        val lower = text.lowercase(Locale.ROOT)
        if (lower.contains("<!doctype") || lower.contains("<!entity"))
            throw IOException("image_invalid")
        val embedded: java.util.regex.Matcher =
            java.util.regex.Pattern.compile(
                    "(?is)<image\\b[^>]*?(?:href|xlink:href)\\s*=\\s*[\"']data:image/[^;\"']+;base64,([^\"']*)"
                )
                .matcher(text)
        var pixels: Long = 0
        while (embedded.find()) {
            val encoded = android.util.Base64.decode(embedded.group(1), android.util.Base64.DEFAULT)
            val options: BitmapFactory.Options = BitmapFactory.Options()
            options.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(encoded, 0, encoded.size, options)
            if (options.outWidth > 0 && options.outHeight > 0)
                pixels += options.outWidth.toLong() * options.outHeight
            if (pixels > 4000000) throw IOException("image_limit")
        }
        return SVG.getFromInputStream(ByteArrayInputStream(data))
    }

    @Throws(Exception::class)
    fun decode(uri: Uri, meta: ImageCodec.Metadata, wanted: RectF, pixels: Int): ImageCodec.Raster {
        var pixels: Int = pixels
        check()
        pixels = minOf(MAX_PIXELS, maxOf(1024, pixels))
        val full: RectF = RectF(0f, 0f, 1f, 1f)
        val area: RectF = RectF(wanted)
        if (!area.intersect(full) || area.width() <= 0 || area.height() <= 0)
            throw IOException("image_invalid")
        if (meta.kind.equals("svg")) {
            val size =
                bounded(
                    maxOf(1, (meta.width * area.width()).toInt()),
                    maxOf(1, (meta.height * area.height()).toInt()),
                    pixels,
                )
            val b = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888)
            val canvas: Canvas = Canvas(b)
            canvas.scale(
                size[0] / (meta.width * area.width()),
                size[1] / (meta.height * area.height()),
            )
            canvas.translate(-area.left * meta.width, -area.top * meta.height)
            val svg =
                svg(
                    uri,
                    if (storage.name(uri).lowercase(Locale.ROOT).endsWith("svgz")) "svgz"
                    else "svg",
                )
            svg.setDocumentWidth(meta.width.toFloat())
            svg.setDocumentHeight(meta.height.toFloat())
            svg.renderToCanvas(canvas)
            return ImageCodec.Raster(b, area)
        }
        if (meta.kind.equals("tiff")) {
            val rawW: Int = if (meta.orientation >= 5) meta.height else meta.width
            val rawH: Int = if (meta.orientation >= 5) meta.width else meta.height
            val size = bounded(rawW, rawH, pixels)
            tiffInput(uri).use { input ->
                val raw = TiffNative.decode(input.fd.getFd(), size[0], size[1])
                if (raw == null) throw IOException("image_invalid")
                return ImageCodec.Raster(orient(raw, meta.orientation), full)
            }
        }
        if (mutableListOf<String>("avif", "heic", "heif").contains(meta.kind)) {
            val size = bounded(meta.width, meta.height, pixels)
            try {
                val b =
                    Coder()
                        .decodeSampled(
                            bytes(uri, CONTAINER_LIMIT),
                            size[0],
                            size[1],
                            PreferredColorConfig.RGBA_8888,
                            ScaleMode.FIT,
                            ScalingQuality.DEFAULT,
                        )
                if (b == null) throw IOException("image_invalid")
                return ImageCodec.Raster(b, full)
            } catch (failure: Exception) {
                val options: BitmapFactory.Options = BitmapFactory.Options()
                options.inPreferredConfig = Bitmap.Config.ARGB_8888
                options.inSampleSize = sample(meta.width, meta.height, pixels)
                storage.open(uri).use { `in` ->
                    val b = BitmapFactory.decodeStream(`in`, null, options)
                    if (b == null) throw failure
                    return ImageCodec.Raster(b, full)
                }
            } catch (failure: LinkageError) {
                val options: BitmapFactory.Options = BitmapFactory.Options()
                options.inPreferredConfig = Bitmap.Config.ARGB_8888
                options.inSampleSize = sample(meta.width, meta.height, pixels)
                storage.open(uri).use { `in` ->
                    val b = BitmapFactory.decodeStream(`in`, null, options)
                    if (b == null) throw failure
                    return ImageCodec.Raster(b, full)
                }
            }
        }
        val regional: Boolean =
            mutableListOf<String>("jpg", "jpeg", "jpe", "jfif", "png", "webp").contains(meta.kind)
        if (regional) {
            val matrix: Matrix = orientation(meta.orientation)
            val inverse: Matrix = Matrix()
            matrix.invert(inverse)
            val rawArea: RectF = RectF(area)
            inverse.mapRect(rawArea)
            val rw: Int = if (meta.orientation >= 5) meta.height else meta.width
            val rh: Int = if (meta.orientation >= 5) meta.width else meta.height
            val region: Rect =
                Rect(
                    maxOf(0, floor((rawArea.left * rw).toDouble()).toInt()),
                    maxOf(0, floor((rawArea.top * rh).toDouble()).toInt()),
                    minOf(rw, ceil((rawArea.right * rw).toDouble()).toInt()),
                    minOf(rh, ceil((rawArea.bottom * rh).toDouble()).toInt()),
                )
            try {
                storage.open(uri).use { `in` ->
                    @Suppress("deprecation")
                    val decoder = BitmapRegionDecoder.newInstance(`in`, false)
                    if (decoder != null)
                        try {
                            val opt: BitmapFactory.Options = BitmapFactory.Options()
                            opt.inSampleSize = sample(region.width(), region.height(), pixels)
                            opt.inPreferredConfig = Bitmap.Config.ARGB_8888
                            val b = decoder.decodeRegion(region, opt)
                            if (b != null) {
                                val actual: RectF =
                                    RectF(
                                        region.left / rw.toFloat(),
                                        region.top / rh.toFloat(),
                                        region.right / rw.toFloat(),
                                        region.bottom / rh.toFloat(),
                                    )
                                matrix.mapRect(actual)
                                return ImageCodec.Raster(orient(b, meta.orientation), actual)
                            }
                        } finally {
                            decoder.recycle()
                        }
                }
            } catch (ignored: IOException) {
                /* A provider/codec may require the sampled whole-file path. */
            } catch (ignored: IllegalArgumentException) {}
        }
        val opt: BitmapFactory.Options = BitmapFactory.Options()
        opt.inSampleSize = sample(meta.width, meta.height, pixels)
        opt.inPreferredConfig = Bitmap.Config.ARGB_8888
        storage.open(uri).use { `in` ->
            val b = BitmapFactory.decodeStream(`in`, null, opt)
            if (b == null) throw IOException("image_invalid")
            return ImageCodec.Raster(orient(b, meta.orientation), full)
        }
    }

    @Throws(Exception::class)
    fun animation(uri: Uri, meta: ImageCodec.Metadata): ImageCodec.Animation? {
        if (!meta.animated) return null
        val file: File = File.createTempFile("image-animation-", ".data", context.getCacheDir())
        try {
            storage.open(uri).use { `in` ->
                FileOutputStream(file).use { out ->
                    val b = ByteArray(32768)
                    var n: Int
                    var total: Long = 0
                    while ((`in`.read(b).also { n = it }) != -1) {
                        check()
                        if (
                            (n.let {
                                total += it
                                total
                            }) > 16 * 1024 * 1024
                        )
                            throw IOException("image_animation_limit")
                        out.write(b, 0, n)
                    }
                }
            }
            animationBudget(file, meta)
            val d =
                when (meta.kind) {
                    "gif" -> GifDrawable.fromFile(file.getPath())
                    "webp" -> WebPDrawable.fromFile(file.getPath())
                    "apng" -> APNGDrawable.fromFile(file.getPath())
                    else -> null
                }
            if (d == null) {
                file.delete()
                return null
            }
            d.setAutoPlay(false)
            val size = bounded(meta.width, meta.height, 250000)
            d.setBounds(0, 0, size[0], size[1])
            if (d.getFrameSeqDecoder().getFrameCount() > 5000) {
                d.stop()
                throw IOException("image_animation_limit")
            }
            return ImageCodec.Animation(d, file)
        } catch (e: Exception) {
            file.delete()
            throw e
        } catch (e: LinkageError) {
            file.delete()
            throw e
        } catch (e: OutOfMemoryError) {
            file.delete()
            throw e
        }
    }

    companion object {
        private val REGIONAL_KINDS = setOf("jpg", "jpeg", "jpe", "jfif", "png", "webp", "svg")
        @JvmStatic fun supportsRegions(kind: String) = kind in REGIONAL_KINDS
        const val MAX_PIXELS: Int = 2000000
        const val MAX_EDGE: Int = 3072
        const val CONTAINER_LIMIT: Long = 32L * 1024 * 1024

        @JvmStatic
        fun sample(width: Int, height: Int, target: Int): Int {
            var n: Int = 1
            while (
                ((width + n - 1) / n).toLong() * ((height + n - 1) / n) > target && n < (1 shl 28)
            ) n *= 2
            return n
        }

        @JvmStatic
        fun bounded(width: Int, height: Int, pixels: Int): IntArray {
            val scale: Double =
                minOf(
                    1.0,
                    minOf(
                        sqrt(pixels / (width.toDouble() * height)),
                        MAX_EDGE / maxOf(width, height).toDouble(),
                    ),
                )
            return intArrayOf(maxOf(1, (width * scale).toInt()), maxOf(1, (height * scale).toInt()))
        }

        @JvmStatic
        @Throws(InterruptedIOException::class)
        fun check() {
            if (Thread.currentThread().isInterrupted()) throw InterruptedIOException()
        }

        @JvmStatic
        @Throws(IOException::class)
        fun valid(w: Int, h: Int, o: Int, animated: Boolean, kind: String): ImageCodec.Metadata {
            if (w <= 0 || h <= 0 || w > 2000000 || h > 2000000) throw IOException("image_invalid")
            return ImageCodec.Metadata(w, h, maxOf(1, minOf(8, o)), animated, kind)
        }

        @JvmStatic
        fun orientation(o: Int): Matrix {
            val values =
                arrayOf(
                    floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f),
                    floatArrayOf(-1f, 0f, 1f, 0f, 1f, 0f, 0f, 0f, 1f),
                    floatArrayOf(-1f, 0f, 1f, 0f, -1f, 1f, 0f, 0f, 1f),
                    floatArrayOf(1f, 0f, 0f, 0f, -1f, 1f, 0f, 0f, 1f),
                    floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f),
                    floatArrayOf(0f, -1f, 1f, 1f, 0f, 0f, 0f, 0f, 1f),
                    floatArrayOf(0f, -1f, 1f, -1f, 0f, 1f, 0f, 0f, 1f),
                    floatArrayOf(0f, 1f, 0f, -1f, 0f, 1f, 0f, 0f, 1f),
                )
            val matrix: Matrix = Matrix()
            matrix.setValues(values[maxOf(0, minOf(7, o - 1))])
            return matrix
        }

        @JvmStatic
        fun orient(raw: Bitmap, o: Int): Bitmap {
            if (o <= 1) return raw
            val m: Matrix = orientation(o)
            val v = FloatArray(9)
            m.getValues(v)
            v[5] = 0f
            v[2] = v[5]
            m.setValues(v)
            val result = Bitmap.createBitmap(raw, 0, 0, raw.getWidth(), raw.getHeight(), m, true)
            if (result != raw) raw.recycle()
            return result
        }

        @JvmStatic
        @Throws(IOException::class)
        fun animationBudget(file: File, meta: ImageCodec.Metadata) {
            if (meta.width.toLong() * meta.height > 32000000)
                throw IOException("image_animation_limit")
            if (meta.kind.equals("apng")) {
                RandomAccessFile(file, "r").use { `in` ->
                    `in`.seek(8)
                    var frames: Int = 0
                    while (`in`.getFilePointer() + 12 <= `in`.length()) {
                        val length: Long = Integer.toUnsignedLong(`in`.readInt())
                        val type: Int = `in`.readInt()
                        val end: Long = `in`.getFilePointer() + length + 4
                        if (end > `in`.length()) throw IOException("image_invalid")
                        if (
                            type == 0x6163544c &&
                                (length < 8 || Integer.toUnsignedLong(`in`.readInt()) > 5000)
                        )
                            throw IOException("image_animation_limit")
                        if (type == 0x6663544c && ++frames > 5000)
                            throw IOException("image_animation_limit")
                        `in`.seek(end)
                    }
                }
                return
            }
            if (meta.kind.equals("webp")) {
                RandomAccessFile(file, "r").use { `in` ->
                    `in`.seek(12)
                    var frames: Int = 0
                    while (`in`.getFilePointer() + 8 <= `in`.length()) {
                        val type: Int = `in`.readInt()
                        val length: Long =
                            Integer.toUnsignedLong(Integer.reverseBytes(`in`.readInt()))
                        val end: Long = `in`.getFilePointer() + length + (length and 1L)
                        if (end > `in`.length()) throw IOException("image_invalid")
                        if (type == 0x414e4d46 && ++frames > 5000)
                            throw IOException("image_animation_limit")
                        `in`.seek(end)
                    }
                }
                return
            }
            if (!meta.kind.equals("gif")) return
            RandomAccessFile(file, "r").use { `in` ->
                if (`in`.length() < 13) throw IOException("image_invalid")
                `in`.seek(10)
                val flags: Int = `in`.readUnsignedByte()
                `in`.skipBytes(2)
                if ((flags and 128) != 0)
                    `in`.seek(`in`.getFilePointer() + 3L * (1 shl ((flags and 7) + 1)))
                var frames: Int = 0
                var pixels: Long = 0
                while (`in`.getFilePointer() < `in`.length()) {
                    val block: Int = `in`.readUnsignedByte()
                    if (block == 0x3b) break
                    if (block == 0x21) {
                        `in`.readUnsignedByte()
                        skipBlocks(`in`)
                    } else if (block == 0x2c) {
                        `in`.skipBytes(4)
                        val w: Int = `in`.readUnsignedByte() or (`in`.readUnsignedByte() shl 8)
                        val h: Int = `in`.readUnsignedByte() or (`in`.readUnsignedByte() shl 8)
                        val packed: Int = `in`.readUnsignedByte()
                        if (
                            ++frames > 5000 ||
                                ((w.toLong() * h).let {
                                    pixels += it
                                    pixels
                                }) > 32000000
                        )
                            throw IOException("image_animation_limit")
                        if ((packed and 128) != 0)
                            `in`.seek(`in`.getFilePointer() + 3L * (1 shl ((packed and 7) + 1)))
                        `in`.readUnsignedByte()
                        skipBlocks(`in`)
                    } else throw IOException("image_invalid")
                }
            }
        }

        @JvmStatic
        @Throws(IOException::class)
        fun skipBlocks(`in`: RandomAccessFile) {
            var n: Int
            while ((`in`.readUnsignedByte().also { n = it }) != 0) {
                val end: Long = `in`.getFilePointer() + n
                if (end > `in`.length()) throw EOFException()
                `in`.seek(end)
            }
        }
    }
}
