package app.reader404.reader

import android.content.Context
import android.graphics.Bitmap
import app.reader404.storage.SpreadAnalysisCache
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.roundToInt

/** Run only on the owning decoder worker, using an already demanded source preview. */
internal class SpreadAnalyzer(context: Context) : AutoCloseable {
    private val cache = SpreadAnalysisCache(context.applicationContext)
    fun analyze(image: Bitmap): SpreadDetector.Result {
        val scale = minOf(1f, SpreadDetector.MAX_EDGE.toFloat() / maxOf(image.width, image.height))
        val small = if (scale < 1f) Bitmap.createScaledBitmap(image, maxOf(1, (image.width * scale).roundToInt()),
            maxOf(1, (image.height * scale).roundToInt()), true) else image
        try {
            val pixels = IntArray(small.width * small.height)
            small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = ByteBuffer.allocate(4 * pixels.size + 12).putInt(SpreadDetector.VERSION).putInt(small.width).putInt(small.height)
            pixels.forEach(bytes::putInt)
            val key = digest.digest(bytes.array()).joinToString("") { "%02x".format(it) }
            return try { cache.get(key) } catch (_: android.database.sqlite.SQLiteException) { null }
                ?: SpreadDetector.detect(pixels, small.width, small.height).also {
                    try { cache.put(key, it) } catch (_: android.database.sqlite.SQLiteException) { /* Cache is disposable. */ }
                }
        } finally { if (small !== image) small.recycle() }
    }
    override fun close() = cache.close()
}
