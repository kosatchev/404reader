package app.reader404.reader

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CompletableFuture

/** read runs on the index worker; cancel unblocks it during UI replacement.
 * released fences resource reads before ReadingDocument closes the book.
 */
internal interface BookTextSource : Closeable {
    val profile: String
    @Throws(IOException::class) fun read(path: String): String
    fun cancel()
    val released: CompletableFuture<Void>
}
