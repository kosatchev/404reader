package app.reader404.reader

import app.reader404.formats.BookContent
import java.util.concurrent.CompletableFuture

/** Lifecycle/SQLite tests supply text explicitly; DOM extraction has browser/device tests. */
internal object BookSearchFixture {
    @JvmStatic @JvmOverloads fun source(book: BookContent, key: String = "lifecycle-test"): BookTextSource =
        object : BookTextSource {
            override val profile = key
            override val released = CompletableFuture<Void>()
            override fun read(path: String) = book.plainText(path)
            override fun cancel() {}
            override fun close() { released.complete(null) }
        }
}
