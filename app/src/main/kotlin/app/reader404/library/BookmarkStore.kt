package app.reader404.library

import app.reader404.formats.ComicArchive
import app.reader404.media.VideoKinds
import app.reader404.reader.DocumentKind
import app.reader404.storage.DocRef

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject

/** Independent location bookmarks, grouped by document. */
internal class BookmarkStore(@JvmField val library: LibraryStore) {
    @JvmField var revision = 0L

    fun list(document: DocRef): List<ReadingBookmark> = read(document, "", 0, null, null)

    fun count(document: DocRef, query: String, cancel: CancellationSignal? = null): Int =
        library.readableDatabase
            .rawQuery(
                "SELECT COUNT(*) FROM reading_bookmarks WHERE uri=? AND instr(folded,?)>0",
                arrayOf(document.id(), query.trim().lowercase(java.util.Locale.ROOT)),
                cancel,
            )
            .use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun window(
        document: DocRef,
        query: String,
        start: Int,
        limit: Int,
        cancel: CancellationSignal? = null,
    ): List<ReadingBookmark> =
        read(document, query, start.coerceAtLeast(0), limit.coerceIn(1, 128), cancel)

    private fun read(
        document: DocRef,
        query: String,
        start: Int,
        limit: Int?,
        cancel: CancellationSignal?,
    ): List<ReadingBookmark> {
        val result = ArrayList<ReadingBookmark>()
        val sql =
            "SELECT id,data,title,detail,kind,source,line,sequence,created FROM reading_bookmarks WHERE uri=? AND instr(folded,?)>0 ORDER BY order_key,id" +
                if (limit != null) " LIMIT $limit OFFSET $start" else ""
        library.readableDatabase
            .rawQuery(
                sql,
                arrayOf(document.id(), query.trim().lowercase(java.util.Locale.ROOT)),
                cancel,
            )
            .use { cursor ->
                while (cursor.moveToNext()) {
                    cancel?.throwIfCanceled()
                    val ref = decode(cursor.getString(1)) ?: continue
                    ref.uri = document.uri
                    ref.tree = document.tree
                    ref.path = document.path
                    ref.name = document.name
                    ref.mime = document.mime
                    ref.title = document.title
                    ref.author = document.author
                    ref.cover = document.cover
                    result.add(
                        ReadingBookmark(
                            cursor.getString(0),
                            ref,
                            cursor.getString(2),
                            cursor.getString(3),
                            cursor.getString(4),
                            cursor.getInt(5) != 0,
                            cursor.getInt(6),
                            cursor.getInt(7),
                            cursor.getLong(8),
                        )
                    )
                }
            }
        return result
    }

    @JvmOverloads
    fun find(
        ref: DocRef,
        kind: String,
        source: Boolean,
        line: Int,
        cancel: CancellationSignal? = null,
    ): ReadingBookmark? {
        val clauses = ArrayList<String>()
        val args = arrayListOf(ref.id(), kind, if (source) "1" else "0")
        clauses.add("uri=? AND kind=? AND source=?")
        if (source && kind != "page" && BookmarkStore.kind(ref) == "page") {
            clauses.add("page=?")
            args.add(ref.pdfPage.toString())
        }
        when (kind) {
            "page" -> {
                clauses.add("page=?")
                args.add(ref.pdfPage.toString())
            }
            "media" -> {
                clauses.add("abs(video-?)<1000")
                args.add(ref.videoPosition.toString())
            }
            else -> {
                clauses.add("chapter=?")
                args.add(ref.chmPath)
                val anchor = ref.bookAnchor
                val position = if (source) ref.codeY else ref.y
                val fallback =
                    if (anchor.isEmpty()) "abs(scroll-?)<12" else "(anchor='' AND abs(scroll-?)<12)"
                val location =
                    if (anchor.isEmpty()) fallback
                    else "((anchor=? AND abs(anchor_offset-?)<0.01) OR $fallback)"
                if (source && line > 0) {
                    clauses.add("((line>0 AND line=?) OR (line<=0 AND $location))")
                    args.add(line.toString())
                } else clauses.add(location)
                if (anchor.isNotEmpty()) {
                    args.add(anchor)
                    args.add(ref.bookOffset.toDouble().toString())
                }
                args.add(position.toDouble().toString())
            }
        }
        val id =
            library.readableDatabase
                .rawQuery(
                    "SELECT id,data FROM reading_bookmarks WHERE " +
                        clauses.joinToString(" AND ") +
                        " ORDER BY order_key,id",
                    args.toTypedArray(),
                    cancel,
                )
                .use {
                    var selected: String? = null
                    while (it.moveToNext()) {
                        if (org.json.JSONObject(it.getString(1)).optInt("pageHalf", 0) == ref.pageHalf) {
                            selected = it.getString(0)
                            break
                        }
                    }
                    selected
                } ?: return null
        return byId(ref, id, cancel)
    }

    private fun byId(
        document: DocRef,
        id: String,
        cancel: CancellationSignal? = null,
    ): ReadingBookmark? {
        library.readableDatabase
            .rawQuery(
                "SELECT id,data,title,detail,kind,source,line,sequence,created FROM reading_bookmarks WHERE id=? AND uri=?",
                arrayOf(id, document.id()),
                cancel,
            )
            .use { cursor ->
                if (!cursor.moveToFirst()) return null
                val ref = decode(cursor.getString(1)) ?: return null
                ref.uri = document.uri
                ref.tree = document.tree
                ref.path = document.path
                ref.name = document.name
                ref.mime = document.mime
                ref.title = document.title
                ref.author = document.author
                ref.cover = document.cover
                return ReadingBookmark(
                    cursor.getString(0),
                    ref,
                    cursor.getString(2),
                    cursor.getString(3),
                    cursor.getString(4),
                    cursor.getInt(5) != 0,
                    cursor.getInt(6),
                    cursor.getInt(7),
                    cursor.getLong(8),
                )
            }
    }

    data class Navigation(
        val previous: ReadingBookmark?,
        val next: ReadingBookmark?,
        val current: ReadingBookmark?,
        val rank: Int,
        val total: Int,
    )

    /** Indexed neighbours; only the current mark and its two neighbours are decoded. */
    fun navigation(position: ReadingBookmark, cancel: CancellationSignal? = null): Navigation {
        val ref = position.ref
        val exact = find(ref, position.kind, position.source, position.line, cancel)
        val key =
            BookmarkOrder.key(exact ?: position).joinToString("") { byte ->
                (byte.toInt() and 255).toString(16).padStart(2, '0')
            }
        val literal = "X'$key'" // Generated bytes only; no document text enters the SQL literal.
        val db = library.readableDatabase
        fun neighbour(direction: Int): ReadingBookmark? {
            val comparison = if (direction < 0) "<" else ">"
            val order = if (direction < 0) "DESC" else "ASC"
            val condition =
                if (exact == null) "order_key$comparison$literal"
                else "(order_key$comparison$literal OR (order_key=$literal AND id$comparison?))"
            val args = if (exact == null) arrayOf(ref.id()) else arrayOf(ref.id(), exact.id)
            val id =
                db.rawQuery(
                        "SELECT id FROM reading_bookmarks WHERE uri=? AND $condition " +
                            "ORDER BY order_key $order,id $order LIMIT 1",
                        args,
                        cancel,
                    )
                    .use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
            return id?.let { byId(ref, it, cancel) }
        }
        val total = count(ref, "", cancel)
        val rank =
            if (exact == null) 0
            else
                db.rawQuery(
                        "SELECT COUNT(*) FROM reading_bookmarks WHERE uri=? AND " +
                            "(order_key<$literal OR (order_key=$literal AND id<=?))",
                        arrayOf(ref.id(), exact.id),
                        cancel,
                    )
                    .use { if (it.moveToFirst()) it.getInt(0) else 0 }
        return Navigation(neighbour(-1), neighbour(1), exact, rank, total)
    }

    fun add(
        ref: DocRef,
        title: String,
        detail: String,
        kind: String,
        source: Boolean,
        line: Int,
        sequence: Int,
    ): ReadingBookmark {
        find(ref, kind, source, line)?.let {
            return it
        }
        if (library.get(ref.id()) == null) library.save(ref)
        val mark =
            ReadingBookmark(
                UUID.randomUUID().toString(),
                ref.copy(),
                title,
                detail,
                kind,
                source,
                line,
                sequence,
                System.currentTimeMillis(),
            )
        write(library.writableDatabase, mark)
        revision++
        return mark
    }

    fun addPage(document: DocRef, page: Int): ReadingBookmark {
        val ref =
            document.copy().apply {
                pdfPage = page
                pdfOffset = 0f
                pdfX = 0f
            }
        return add(ref, (page + 1).toString(), "", "page", false, 0, page)
    }

    fun pages(ref: DocRef): List<Int> =
        list(ref).filter { it.kind == "page" }.map { it.ref.pdfPage }

    fun remove(id: String) {
        library.writableDatabase.delete("reading_bookmarks", "id=?", arrayOf(id))
        revision++
    }

    fun rename(id: String, title: String) {
        val detail =
            library.readableDatabase
                .rawQuery("SELECT detail FROM reading_bookmarks WHERE id=?", arrayOf(id))
                .use { if (it.moveToFirst()) it.getString(0) else return }
        val value =
            ContentValues().apply {
                put("title", title)
                put("folded", (title + "\n" + detail).lowercase(java.util.Locale.ROOT))
            }
        library.writableDatabase.update("reading_bookmarks", value, "id=?", arrayOf(id))
        revision++
    }

    fun clear(ref: DocRef) {
        library.writableDatabase.delete("reading_bookmarks", "uri=?", arrayOf(ref.id()))
        revision++
    }

    fun count(ref: DocRef): Int =
        library.readableDatabase
            .rawQuery("SELECT COUNT(*) FROM reading_bookmarks WHERE uri=?", arrayOf(ref.id()))
            .use {
                if (it.moveToFirst()) it.getInt(0) else 0
            }

    fun contains(ref: DocRef): Boolean = count(ref) > 0

    companion object {
        @JvmStatic
        fun create(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE reading_bookmarks (id TEXT PRIMARY KEY,uri TEXT NOT NULL,data TEXT NOT NULL,title TEXT NOT NULL,detail TEXT NOT NULL,folded TEXT NOT NULL,kind TEXT NOT NULL,source INTEGER NOT NULL,line INTEGER NOT NULL,sequence INTEGER NOT NULL,created INTEGER NOT NULL,order_key BLOB NOT NULL,chapter TEXT NOT NULL,page INTEGER NOT NULL,anchor TEXT NOT NULL,anchor_offset REAL NOT NULL,scroll REAL NOT NULL,video INTEGER NOT NULL)"
            )
            db.execSQL(
                "CREATE INDEX reading_bookmarks_document ON reading_bookmarks(uri,order_key,id)"
            )
            db.execSQL(
                "CREATE INDEX reading_bookmarks_text ON reading_bookmarks(uri,kind,source,chapter,line,anchor)"
            )
            db.execSQL(
                "CREATE INDEX reading_bookmarks_page ON reading_bookmarks(uri,kind,source,page)"
            )
        }

        @JvmStatic
        fun decode(data: String): DocRef? =
            try {
                DocRef.fromJson(JSONObject(data))
            } catch (_: JSONException) {
                null
            }

        @JvmStatic
        fun kind(ref: DocRef): String =
            when {
                DocumentKind.pdf(ref.name, ref.mime) ||
                    DocumentKind.djvu(ref.name, ref.mime) ||
                    ComicArchive.supported(ref.name, ref.mime) -> "page"
                VideoKinds.gallery(ref.name, ref.mime) -> "media"
                else -> "text"
            }

        @JvmStatic
        fun write(db: SQLiteDatabase, mark: ReadingBookmark) {
            val value =
                ContentValues().apply {
                    put("id", mark.id)
                    put("uri", mark.ref.id())
                    put("data", mark.ref.json().toString())
                    put("title", mark.title)
                    put("detail", mark.detail)
                    put("kind", mark.kind)
                    put("source", if (mark.source) 1 else 0)
                    put("line", mark.line)
                    put("sequence", mark.sequence)
                    put("created", mark.created)
                    put(
                        "folded",
                        (mark.title + "\n" + mark.detail).lowercase(java.util.Locale.ROOT),
                    )
                    put("order_key", BookmarkOrder.key(mark))
                    put("chapter", mark.ref.chmPath)
                    put("page", mark.ref.pdfPage)
                    put("anchor", mark.ref.bookAnchor)
                    put("anchor_offset", mark.ref.bookOffset)
                    put("scroll", if (mark.source) mark.ref.codeY else mark.ref.y)
                    put("video", mark.ref.videoPosition)
                }
            db.insertWithOnConflict(
                "reading_bookmarks",
                null,
                value,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }

        @JvmStatic
        fun compare(a: ReadingBookmark, b: ReadingBookmark): Int = BookmarkOrder.compare(a, b)
    }
}
