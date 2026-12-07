package app.reader404.library

import app.reader404.media.ImageKinds
import app.reader404.storage.DocRef
import app.reader404.storage.NaturalOrder

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.CancellationSignal
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/** Current library storage. LibraryRepository provides serialized asynchronous access. */
internal class LibraryStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE, null, SCHEMA) {
    internal val appContext = context.applicationContext

    fun bookmarkDocument(id: String): DocRef? = readableDatabase.rawQuery(
        "SELECT uri FROM reading_bookmarks WHERE id=?",arrayOf(id)).use { if(it.moveToFirst()) get(it.getString(0)) else null }

    internal fun saveChapter(ref: DocRef) {
        writableDatabase.insertWithOnConflict("chapter_progress",null,ContentValues().apply {
            put("uri",ref.id());put("path",ref.chmPath);put("data",ref.json().toString())
        },SQLiteDatabase.CONFLICT_REPLACE)
    }

    internal fun historyTime(id: String): Long = readableDatabase.rawQuery(
        "SELECT time FROM history WHERE uri=?",arrayOf(id)).use {if(it.moveToFirst()) it.getLong(0) else 0}
    companion object {
        const val DATABASE = "reader-library.db"
        const val SCHEMA = 1
    }

    data class StoredDocument(val ref: DocRef, val bookmarkCount: Int)

    @JvmRecord data class Folder(val uri: String, val name: String)

    @JvmField val places = BookmarkStore(this)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE docs (uri TEXT PRIMARY KEY,data TEXT NOT NULL,tree TEXT NOT NULL,folded TEXT NOT NULL,label_folded TEXT NOT NULL)"
        )
        db.execSQL("CREATE TABLE history (uri TEXT PRIMARY KEY, time INTEGER NOT NULL)")
        db.execSQL(
            "CREATE TABLE folders (uri TEXT PRIMARY KEY,name TEXT NOT NULL,folded TEXT NOT NULL,sort_key BLOB NOT NULL)"
        )
        db.execSQL("CREATE INDEX history_recent ON history(time DESC,uri)")
        db.execSQL("CREATE INDEX docs_label ON docs(label_folded,uri)")
        db.execSQL("CREATE INDEX docs_tree ON docs(tree,uri)")
        db.execSQL("CREATE INDEX folders_order ON folders(sort_key,uri)")
        createChapterProgress(db)
        BookmarkStore.create(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, previous: Int, next: Int) {
        throw SQLiteException("Unsupported reader library schema: $previous -> $next")
    }

    @Synchronized
    fun save(ref: DocRef) {
        val value =
            ContentValues().apply {
                put("uri", ref.id())
                put("data", ref.json().toString())
                put("tree", ref.tree)
                put(
                    "folded",
                    listOf(ref.label(), ref.author, ref.name, ref.path, ref.uri)
                        .joinToString("\n")
                        .lowercase(Locale.ROOT),
                )
                put("label_folded", ref.label().lowercase(Locale.ROOT))
            }
        writableDatabase.insertWithOnConflict("docs", null, value, SQLiteDatabase.CONFLICT_REPLACE)
        if (ref.chmPath.isNotEmpty()) {
            val chapter =
                ContentValues().apply {
                    put("uri", ref.id())
                    put("path", ref.chmPath)
                    put("data", ref.json().toString())
                }
            writableDatabase.insertWithOnConflict(
                "chapter_progress",
                null,
                chapter,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    private fun createChapterProgress(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE chapter_progress (uri TEXT NOT NULL,path TEXT NOT NULL,data TEXT NOT NULL,PRIMARY KEY(uri,path))"
        )
    }

    fun documentCount(history: Boolean, query: String, cancel: CancellationSignal? = null): Int {
        val membership = if (history) "history" else "(SELECT DISTINCT uri FROM reading_bookmarks)"
        val needle = query.trim().lowercase(Locale.ROOT)
        readableDatabase
            .rawQuery(
                "SELECT COUNT(*) FROM docs d JOIN $membership s ON s.uri=d.uri WHERE instr(d.folded,?)>0",
                arrayOf(needle),
                cancel,
            )
            .use {
                return if (it.moveToFirst()) it.getInt(0) else 0
            }
    }

    fun documentWindow(
        history: Boolean,
        query: String,
        start: Int,
        limit: Int,
        cancel: CancellationSignal? = null,
    ): List<StoredDocument> {
        val membership = if (history) "history" else "(SELECT DISTINCT uri FROM reading_bookmarks)"
        val order = if (history) "s.time DESC,s.uri" else "d.label_folded,d.uri"
        val needle = query.trim().lowercase(Locale.ROOT)
        val rows = ArrayList<StoredDocument>()
        readableDatabase
            .rawQuery(
                "SELECT d.data,(SELECT COUNT(*) FROM reading_bookmarks b WHERE b.uri=d.uri) FROM docs d JOIN $membership s ON s.uri=d.uri WHERE instr(d.folded,?)>0 ORDER BY $order LIMIT ? OFFSET ?",
                arrayOf(
                    needle,
                    limit.coerceIn(1, 128).toString(),
                    start.coerceAtLeast(0).toString(),
                ),
                cancel,
            )
            .use { cursor ->
                while (cursor.moveToNext()) rows.add(
                    StoredDocument(
                        DocRef.fromJson(JSONObject(cursor.getString(0))),
                        cursor.getInt(1),
                    )
                )
            }
        return rows
    }

    @Synchronized
    fun chapter(document: DocRef, path: String): DocRef? {
        try {
            readableDatabase
                .rawQuery(
                    "SELECT data FROM chapter_progress WHERE uri=? AND path=?",
                    arrayOf(document.id(), path),
                )
                .use { cursor ->
                    if (cursor.moveToFirst())
                        return DocRef.fromJson(JSONObject(cursor.getString(0))).apply {
                            uri = document.uri
                            tree = document.tree
                            this.path = document.path
                            name = document.name
                        }
                }
        } catch (_: JSONException) {}
        return null
    }

    @Synchronized
    fun clearProgress(id: String?) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val reset = ArrayList<DocRef>()
            db.rawQuery(
                    if (id == null) "SELECT data FROM docs"
                    else "SELECT data FROM docs WHERE uri=?",
                    if (id == null) null else arrayOf(DocRef(id).id()),
                )
                .use { cursor ->
                    while (cursor.moveToNext()) try {
                        val ref = DocRef.fromJson(JSONObject(cursor.getString(0)))
                        if (id != null || ref.readingDocument()) reset.add(ref)
                    } catch (_: JSONException) {}
                }
            for (ref in reset) {
                ref.clearProgress()
                ref.progressUpdatedAt=System.currentTimeMillis()
                val value = ContentValues().apply { put("data", ref.json().toString()) }
                db.update("docs", value, "uri=?", arrayOf(ref.id()))
                db.delete("chapter_progress", "uri=?", arrayOf(ref.id()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun get(uri: String): DocRef? {
        try {
            readableDatabase
                .rawQuery("SELECT data FROM docs WHERE uri=?", arrayOf(DocRef(uri).id()))
                .use { cursor ->
                    if (cursor.moveToFirst())
                        return DocRef.fromJson(JSONObject(cursor.getString(0)))
                }
        } catch (_: Exception) {}
        return null
    }

    @Synchronized
    fun visited(ref: DocRef) {
        save(ref)
        val value =
            ContentValues().apply {
                put("uri", ref.id())
                put("time", System.currentTimeMillis())
            }
        writableDatabase.insertWithOnConflict(
            "history",
            null,
            value,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun remove(table: String, uri: String) {
        require(table == "history" || table == "folders")
        writableDatabase.delete(table, "uri=?", arrayOf(uri))
    }

    fun clearHistory() {
        writableDatabase.delete("history", null, null)
    }

    fun documents(history: Boolean): List<DocRef> {
        val list = ArrayList<DocRef>()
        val table = if (history) "history" else "(SELECT DISTINCT uri FROM reading_bookmarks)"
        readableDatabase
            .rawQuery(
                "SELECT d.data FROM docs d JOIN " +
                    table +
                    " s ON s.uri=d.uri" +
                    (if (history) " ORDER BY s.time DESC, s.uri" else ""),
                null,
            )
            .use { cursor ->
                while (cursor.moveToNext()) try {
                    list.add(DocRef.fromJson(JSONObject(cursor.getString(0))))
                } catch (_: JSONException) {}
            }
        if (!history)
            list.sortWith(
                Comparator { a, b ->
                    val label = String.CASE_INSENSITIVE_ORDER.compare(a.label(), b.label())
                    if (label != 0) label else a.id().compareTo(b.id())
                }
            )
        return list
    }

    /** Relocate identities and all saved locations in one transaction. */
    @Synchronized
    fun relocate(oldUri: String, destination: DocRef) {
        val old = DocRef(oldUri).id()
        val next = destination.id()
        val previous = get(oldUri)
        if (previous == null && old != next) return
        // A folder row supplies location only, including when a provider keeps the same ID.
        val updated = (previous ?: destination.copy()).apply {
            uri = destination.uri
            name = destination.name
            tree = destination.tree
            path = destination.path
        }
        if (ImageKinds.supported(updated.name, updated.mime)) updated.title = ""
        val db = writableDatabase
        db.beginTransaction()
        try {
            save(updated)
            if (old != next) {
                for (table in listOf("history", "chapter_progress", "reading_bookmarks")) {
                    val values = ContentValues().apply { put("uri", next) }
                    db.updateWithOnConflict(
                        table,
                        values,
                        "uri=?",
                        arrayOf(old),
                        SQLiteDatabase.CONFLICT_REPLACE,
                    )
                }
                db.delete("docs", "uri=?", arrayOf(old))
            }
            places.revision++
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun folder(uri: String, name: String) {
        val value =
            ContentValues().apply {
                put("uri", uri)
                put("name", name)
                put(
                    "folded",
                    listOf(name, uri, Uri.decode(uri)).joinToString("\n").lowercase(Locale.ROOT),
                )
                put("sort_key", NaturalOrder.key(name))
            }
        writableDatabase.insertWithOnConflict(
            "folders",
            null,
            value,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun folderReferenced(uri: String): Boolean =
        readableDatabase
            .rawQuery(
                "SELECT 1 FROM docs d WHERE d.tree=? AND (EXISTS(SELECT 1 FROM history h WHERE h.uri=d.uri) OR EXISTS(SELECT 1 FROM reading_bookmarks b WHERE b.uri=d.uri)) LIMIT 1",
                arrayOf(uri),
            )
            .use { it.moveToFirst() }

    fun folderBefore(uri: String, query: String, cancel: CancellationSignal?): Int? =
        readableDatabase.rawQuery(
            "SELECT (SELECT COUNT(*) FROM folders f WHERE instr(f.folded,?)>0 AND " +
                "(f.sort_key<t.sort_key OR (f.sort_key=t.sort_key AND f.uri<t.uri))) FROM folders t WHERE t.uri=?",
            arrayOf(query.trim().lowercase(Locale.ROOT), uri), cancel,
        ).use { if (it.moveToFirst()) it.getInt(0) else null }

    fun bookmarkDocumentBefore(uri: String, query: String, cancel: CancellationSignal?): Int? =
        readableDatabase.rawQuery(
            "SELECT (SELECT COUNT(*) FROM docs d WHERE EXISTS(SELECT 1 FROM reading_bookmarks b WHERE b.uri=d.uri) " +
                "AND instr(d.folded,?)>0 AND (d.label_folded<t.label_folded OR " +
                "(d.label_folded=t.label_folded AND d.uri<t.uri))) FROM docs t WHERE t.uri=? " +
                "AND EXISTS(SELECT 1 FROM reading_bookmarks b WHERE b.uri=t.uri)",
            arrayOf(query.trim().lowercase(Locale.ROOT), uri), cancel,
        ).use { if (it.moveToFirst()) it.getInt(0) else null }

    fun folderCount(query: String, cancel: CancellationSignal? = null): Int =
        readableDatabase
            .rawQuery(
                "SELECT COUNT(*) FROM folders WHERE instr(folded,?)>0",
                arrayOf(query.trim().lowercase(Locale.ROOT)),
                cancel,
            )
            .use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun folderWindow(
        query: String,
        start: Int,
        limit: Int,
        cancel: CancellationSignal? = null,
    ): List<Folder> = readFolders(query, start.coerceAtLeast(0), limit.coerceIn(1, 128), cancel)

    fun folders(): List<Folder> = readFolders("", 0, null, null)

    fun folderName(uri: String): String? =
        readableDatabase.rawQuery("SELECT name FROM folders WHERE uri=?", arrayOf(uri)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    private fun readFolders(
        query: String,
        start: Int,
        limit: Int?,
        cancel: CancellationSignal?,
    ): List<Folder> {
        val result = ArrayList<Folder>()
        val sql =
            "SELECT uri,name FROM folders WHERE instr(folded,?)>0 ORDER BY sort_key,uri" +
                if (limit == null) "" else " LIMIT $limit OFFSET $start"
        readableDatabase.rawQuery(sql, arrayOf(query.trim().lowercase(Locale.ROOT)), cancel).use {
            cursor ->
            while (cursor.moveToNext()) {
                cancel?.throwIfCanceled()
                result.add(Folder(cursor.getString(0), cursor.getString(1)))
            }
        }
        return result
    }
}
