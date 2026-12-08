package app.reader404.formats

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.function.BooleanSupplier
import app.reader404.reader.TextSearch

/** Disposable resumable text cache, separate from source books and permanent bookmarks. */
internal class ChmSearchIndex(context: Context, fingerprint: String) :
    SQLiteOpenHelper(
        context.applicationContext,
        File(context.cacheDir, "chm-search.db").absolutePath,
        null,
        1,
    ) {
    @JvmRecord
    data class State(
        val indexed: Int,
        val total: Int,
        val failed: Int,
        val complete: Boolean,
        val limited: Boolean,
    )

    @JvmRecord data class Result(val path: String, val title: String, val snippet: String)

    fun interface Progress {
        fun update(state: State)
    }

    @JvmField val fingerprint = "rendered-text-v2-" + fingerprint
    private var closed = false

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE books (doc TEXT PRIMARY KEY, total INTEGER NOT NULL, failed INTEGER NOT NULL," +
                " complete INTEGER NOT NULL, limited INTEGER NOT NULL, used INTEGER NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE pages (doc TEXT NOT NULL, path TEXT NOT NULL, title TEXT NOT NULL, text TEXT" +
                " NOT NULL, folded TEXT NOT NULL, bytes INTEGER NOT NULL, PRIMARY KEY(doc,path))"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    @Synchronized
    fun state(): State {
        val count =
            readableDatabase
                .rawQuery("SELECT COUNT(*) FROM pages WHERE doc=?", arrayOf(fingerprint))
                .use {
                    if (it.moveToFirst()) it.getInt(0) else 0
                }
        return readableDatabase
            .rawQuery(
                "SELECT total,failed,complete,limited FROM books WHERE doc=?",
                arrayOf(fingerprint),
            )
            .use {
                if (it.moveToFirst())
                    State(count, it.getInt(0), it.getInt(1), it.getInt(2) != 0, it.getInt(3) != 0)
                else State(count, 0, 0, false, false)
            }
    }

    @Synchronized
    private fun metadata(total: Int, failed: Int, complete: Boolean, limited: Boolean) {
        val values =
            ContentValues().apply {
                put("doc", fingerprint)
                put("total", total)
                put("failed", failed)
                put("complete", if (complete) 1 else 0)
                put("limited", if (limited) 1 else 0)
                put("used", System.currentTimeMillis())
            }
        writableDatabase.insertWithOnConflict(
            "books",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    @Synchronized
    fun has(path: String): Boolean =
        readableDatabase
            .rawQuery("SELECT 1 FROM pages WHERE doc=? AND path=?", arrayOf(fingerprint, path))
            .use { it.moveToFirst() }

    @Synchronized
    private fun bytes(doc: String?): Long =
        readableDatabase
            .rawQuery(
                "SELECT COALESCE(SUM(bytes),0) FROM pages" +
                    if (doc == null) "" else " WHERE doc=?",
                if (doc == null) null else arrayOf(doc),
            )
            .use {
                it.moveToFirst()
                it.getLong(0)
            }

    @Synchronized
    @Throws(IOException::class)
    fun put(path: String, title: String, text: String) {
        if (text.length > 300000) throw IOException("chm_index_page_limit")
        val folded = text.lowercase(Locale.ROOT)
        val size = text.toByteArray(Charsets.UTF_8).size + folded.toByteArray(Charsets.UTF_8).size
        if (bytes(fingerprint) + size > BOOK_LIMIT) throw IOException("chm_index_limit")
        val db = writableDatabase
        while (bytes(null) + size > TOTAL_LIMIT) {
            val old =
                db.rawQuery(
                        "SELECT doc FROM books WHERE doc<>? ORDER BY used ASC LIMIT 1",
                        arrayOf(fingerprint),
                    )
                    .use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: throw IOException("chm_index_limit")
            db.delete("pages", "doc=?", arrayOf(old))
            db.delete("books", "doc=?", arrayOf(old))
        }
        val values =
            ContentValues().apply {
                put("doc", fingerprint)
                put("path", path)
                put("title", title)
                put("text", text)
                put("folded", folded)
                put("bytes", size)
            }
        db.insertOrThrow("pages", null, values)
    }

    fun interface TextReader {
        @Throws(IOException::class) fun read(path: String): String
    }

    @JvmOverloads
    fun build(book: BookContent, text: TextReader, cancelled: BooleanSupplier, progress: Progress,
        paths: List<String> = book.searchChapters()): State {
        val full = paths == book.searchChapters()
        var failed = 0
        var done = 0
        var limited = false
        var complete = false
        if (full) metadata(paths.size, 0, false, false)
        else if (state().total == 0) metadata(book.searchChapters().size, 0, false, false)
        else writableDatabase.execSQL("UPDATE books SET used=? WHERE doc=?", arrayOf<Any>(System.currentTimeMillis(), fingerprint))
        fun progressState() = if (full) state() else
            State(paths.count(::has), paths.size, failed, complete, limited)
        try {
            progress.update(progressState())
            for (path in paths) {
                check(cancelled)
                if (!has(path)) {
                    try {
                        val rendered = text.read(path)
                        check(cancelled)
                        put(path, book.label(path), rendered)
                    } catch (failure: IOException) {
                        if (failure.message == "chm_index_limit") {
                            limited = true
                            break
                        }
                        failed++
                    } catch (_: IllegalArgumentException) {
                        failed++
                    }
                }
                done++
                if (done % 5 == 0 || done == paths.size) {
                    if (full) metadata(paths.size, failed, false, false)
                    progress.update(progressState())
                }
            }
            check(cancelled)
            complete = done == paths.size
        } catch (_: CancellationException) {} finally {
            if (full) metadata(paths.size, failed, complete, limited)
        }
        return progressState().also { progress.update(it) }
    }

    @Synchronized
    fun clearBook() {
        writableDatabase.delete("pages", "doc=?", arrayOf(fingerprint))
        writableDatabase.delete("books", "doc=?", arrayOf(fingerprint))
    }

    @Synchronized
    fun search(query: String, cancellation: CancellationSignal): List<Result> {
        val results = ArrayList<Result>()
        if (closed) return results
        val normalized = TextSearch.normalized(query)
        if (normalized.isEmpty()) return results
        // Android SQLite's lower() handles ASCII only; persist a Unicode fold.
        readableDatabase
            .rawQuery(
                "SELECT path,title,text FROM pages WHERE doc=? AND instr(folded,?)>0 ORDER BY path",
                arrayOf(fingerprint, normalized.lowercase(Locale.ROOT)),
                cancellation,
            )
            .use { cursor ->
                while (cursor.moveToNext()) {
                    cancellation.throwIfCanceled()
                    val text = cursor.getString(2)
                    val offset = indexOf(text, normalized).coerceAtLeast(0)
                    val begin = (offset - 65).coerceAtLeast(0)
                    val end = minOf(text.length, offset + normalized.length + 100)
                    results.add(
                        Result(
                            cursor.getString(0),
                            cursor.getString(1),
                            (if (begin > 0) "…" else "") +
                                text.substring(begin, end) +
                                if (end < text.length) "…" else "",
                        )
                    )
                }
            }
        return results
    }

    data class Occurrence(val path: String, val ordinal: Int)

    @Synchronized
    fun occurrences(query: String, cancellation: CancellationSignal, path: String?): List<Occurrence> {
        val normalized = TextSearch.normalized(query)
        if (closed || normalized.isEmpty()) return emptyList()
        val result = ArrayList<Occurrence>()
        val where = if (path == null) "" else " AND path=?"
        val args = mutableListOf(fingerprint, normalized.lowercase(Locale.ROOT))
        if (path != null) args.add(path)
        readableDatabase.rawQuery(
            "SELECT path,folded FROM pages WHERE doc=? AND instr(folded,?)>0" + where,
            args.toTypedArray(), cancellation,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                cancellation.throwIfCanceled()
                val chapter = cursor.getString(0)
                val text = cursor.getString(1)
                val needle = normalized.lowercase(Locale.ROOT)
                var start = 0
                var ordinal = 0
                while (start <= text.length - needle.length) {
                    cancellation.throwIfCanceled()
                    val at = text.indexOf(needle, start)
                    if (at < 0) break
                    result.add(Occurrence(chapter, ordinal++))
                    if (result.size >= 100000) return result
                    start = at + needle.length
                }
            }
        }
        return result
    }

    @Synchronized
    override fun close() {
        closed = true
        super.close()
    }

    companion object {
        const val BOOK_LIMIT = 64L * 1024 * 1024
        const val TOTAL_LIMIT = 128L * 1024 * 1024

        @JvmStatic
        fun check(cancelled: BooleanSupplier) {
            if (cancelled.asBoolean || Thread.currentThread().isInterrupted)
                throw CancellationException()
        }

        @JvmStatic
        fun indexOf(text: String, query: String): Int {
            for (i in 0..text.length - query.length) if (
                text.regionMatches(i, query, 0, query.length, ignoreCase = true)
            )
                return i
            return -1
        }
    }
}
