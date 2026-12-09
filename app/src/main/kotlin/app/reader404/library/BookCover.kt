package app.reader404.library

import app.reader404.formats.BookContent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min

/** Disposable small covers; original book assets stay in their source container. */
internal object BookCover {
    private val KEY = Regex("[a-f0-9]{64}")

    @JvmStatic
    fun file(context: Context, key: String): File? =
        if (key.matches(KEY)) File(File(context.cacheDir, "book-covers"), "$key.jpg") else null

    @JvmStatic
    fun save(context: Context, book: BookContent): String {
        if (book.cover.isEmpty()) return ""
        var small: Bitmap? = null
        try {
            val target = file(context, book.fingerprint)!!
            if (target.isFile) return book.fingerprint
            small = decode(book) ?: return ""
            target.parentFile!!.mkdirs()
            FileOutputStream(target).use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            val old = target.parentFile!!.listFiles()
            if (old != null && old.size > 512) {
                old.sortBy(File::lastModified)
                for (i in 0 until old.size - 512) old[i].delete()
            }
            return book.fingerprint
        } catch (_: Exception) {
            return ""
        } catch (_: OutOfMemoryError) {
            return ""
        } finally {
            small?.recycle()
        }
    }

    /** Caller owns the result. Reading a list cover does not modify the history cover cache. */
    fun decode(book: BookContent): Bitmap? {
        if (book.cover.isEmpty()) return null
        val bytes = book.read(book.cover, 4 * 1024 * 1024)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (options.outWidth / options.inSampleSize > 512 || options.outHeight / options.inSampleSize > 512)
            options.inSampleSize *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        var result: Bitmap? = null
        try {
            val scale = min(160f / bitmap.width, 224f / bitmap.height)
            result = Bitmap.createScaledBitmap(bitmap, Math.round(bitmap.width * scale).coerceAtLeast(1),
                Math.round(bitmap.height * scale).coerceAtLeast(1), true)
            return result
        } finally { if (result !== bitmap) bitmap.recycle() }
    }
}
