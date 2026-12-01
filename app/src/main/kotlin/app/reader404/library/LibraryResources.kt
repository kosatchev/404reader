package app.reader404.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class ListPosition(val index: Int = 0, val offset: Int = 0)

internal class ListScrollMemory(private val saved: SavedStateHandle, private val name: String) {
    fun position(query: String): ListPosition {
        val key = if (query.isEmpty()) "$name:all" else "$name:filter"
        if (query.isNotEmpty() && saved.get<String>("$name:query") != query) return ListPosition()
        val value = saved.get<IntArray>(key) ?: return ListPosition()
        return ListPosition(value[0].coerceAtLeast(0), value[1].coerceAtLeast(0))
    }

    fun save(query: String, position: ListPosition) {
        val key = if (query.isEmpty()) "$name:all" else "$name:filter"
        if (query.isNotEmpty()) saved["$name:query"] = query
        saved[key] = intArrayOf(position.index, position.offset)
    }
}

/** Covers are already downsampled on import; decode and the 2 MiB cache live off the UI. */
internal class CoverRepository(context: Context) {
    private val context = context.applicationContext
    private val decoder = Mutex()
    private val cache =
        object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
        }

    suspend fun load(key: String): Bitmap? =
        withContext(Dispatchers.IO) {
            if (key.isEmpty()) return@withContext null
            decoder.withLock {
                cache.get(key)?.let {
                    return@withLock it
                }
                val file =
                    BookCover.file(context, key)?.takeIf { it.isFile } ?: return@withLock null
                val bitmap =
                    try {
                        BitmapFactory.decodeFile(file.path)
                    } catch (_: OutOfMemoryError) {
                        null
                    }
                bitmap?.also { cache.put(key, it) }
            }
        }

    fun clear() {
        cache.evictAll()
    }
}

