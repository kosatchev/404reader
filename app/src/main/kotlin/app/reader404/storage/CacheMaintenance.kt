package app.reader404.storage

import app.reader404.formats.EbookBook

import android.content.Context
import java.io.File
import kotlinx.coroutines.*

/** Cleanup runs once per application process, never on a replacement Activity. */
internal object CacheMaintenance {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var task: Deferred<Unit>? = null

    @Synchronized
    fun start(context: Context): Deferred<Unit> {
        task?.let {
            return it
        }
        val cache = context.applicationContext.cacheDir
        return scope.async { clean(cache) }.also { task = it }
    }

    private fun clean(cache: File) {
        cache.listFiles()?.forEach { file ->
            val name = file.name
            val temporary =
                when {
                    name.startsWith("archive-") -> name.endsWith(".mht")
                    name.startsWith("pdf-") -> name.endsWith(".pdf")
                    name.startsWith("djvu-") -> name.endsWith(".djvu") || name.endsWith(".data")
                    name.startsWith("chm-") -> name.endsWith(".chm")
                    name.startsWith("book-data-") -> true
                    name.startsWith("book-") -> name.endsWith(".book")
                    name.startsWith("kindle-") -> name.endsWith(".epub")
                    else ->
                        listOf(
                                "directory-index-",
                                "file-names-",
                                "file-selection-",
                                "comic-source-",
                                "list-preview-",
                                "image-animation-",
                                "image-seekable-",
                                "book-data-",
                                "comic-pages-",
                            )
                            .any(name::startsWith)
                }
            if (temporary) EbookBook.delete(file)
        }
    }
}
