package app.reader404.storage

import app.reader404.media.VideoKinds

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** Disk snapshot: enumeration and sorting never open media or retain the whole directory in RAM. */
internal class DirectoryIndex
@Throws(IOException::class)
constructor(
    context: Context,
    @JvmField val tree: String,
    @JvmField val path: String,
) : AutoCloseable {
    @JvmRecord
    data class Row(
        val position: Int,
        val imagePosition: Int,
        val name: String,
        val mime: String,
        val uri: String,
        val directory: Boolean,
        val flags: Int,
    ) {
        fun entry(): StorageAccess.Entry =
            StorageAccess.Entry(name, mime, Uri.parse(uri), directory)
    }

    fun interface Progress {
        fun scanned(files: Int)
    }

    fun interface Source {
        @Throws(IOException::class)
        fun stream(signal: CancellationSignal, visitor: StorageAccess.Visitor)
    }

    @JvmField val key = "$tree\n$path"
    @JvmField val file: File = File.createTempFile("directory-index-", ".db", context.cacheDir)
    @JvmField val db: SQLiteDatabase = SQLiteDatabase.openOrCreateDatabase(file, null)
    @JvmField val owners = AtomicInteger(1)
    @JvmField @Volatile var stale = false
    @JvmField var count = 0
    @JvmField var images = 0
    @JvmField var videos = 0

    fun named(name: String): Row? = db.rawQuery(
        "SELECT position,image_position,name,mime,uri,dir,flags FROM entries WHERE name=? LIMIT 1",arrayOf(name)).use {
        if(it.moveToFirst()) Row(it.getInt(0),it.getInt(1),it.getString(2),it.getString(3),it.getString(4),it.getInt(5)!=0,it.getInt(6)) else null
    }

    init {
        db.execSQL("PRAGMA temp_store=FILE")
        db.execSQL("PRAGMA cache_size=-2048")
        db.execSQL(
            "CREATE TABLE entries(id INTEGER PRIMARY KEY,uri TEXT NOT NULL UNIQUE,identity TEXT NOT NULL,name TEXT NOT NULL,folded TEXT NOT NULL,mime TEXT NOT NULL,dir INTEGER NOT NULL,flags INTEGER NOT NULL,sort_key BLOB NOT NULL,position INTEGER,image_position INTEGER,video INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL("CREATE TABLE selected(id INTEGER PRIMARY KEY)")
    }

    fun window(
        start: Int,
        limit: Int,
        onlyImages: Boolean,
        filter: String?,
        cancel: CancellationSignal?,
    ): List<Row> {
        val boundedLimit = limit.coerceIn(1, 256)
        val offset = start.coerceAtLeast(0)
        val position = if (onlyImages) "image_position" else "position"
        var where = if (onlyImages) "image_position IS NOT NULL" else "1"
        val args = ArrayList<String>()
        val queryText = filter?.lowercase(Locale.ROOT) ?: ""
        if (queryText.isEmpty()) {
            where += " AND $position>=? AND $position<?"
            args.add(offset.toString())
            args.add((offset.toLong() + boundedLimit).toString())
        } else {
            where += " AND instr(folded,?)>0"
            args.add(queryText)
        }
        var query =
            "SELECT position,COALESCE(image_position,-1),name,mime,uri,dir,flags FROM entries WHERE $where ORDER BY $position"
        if (queryText.isNotEmpty()) query += " LIMIT $boundedLimit OFFSET $offset"
        val result = ArrayList<Row>(boundedLimit)
        db.rawQuery(query, args.toTypedArray(), cancel).use { cursor ->
            while (cursor.moveToNext()) result.add(row(cursor))
        }
        return result
    }

    fun image(position: Int): Row? = window(position, 1, true, "", null).firstOrNull()

    /** Only metadata is inspected; media files remain unopened during projection setup. */
    fun spreadSingles(): Cursor = db.rawQuery(
        "SELECT image_position FROM entries WHERE image_position IS NOT NULL AND " +
            "(video=1 OR mime IN ('image/gif','image/apng') OR folded LIKE '%.gif' OR folded LIKE '%.apng')", null)

    fun nextVideo(after: Int, wrap: Boolean): Int? {
        db.rawQuery("SELECT image_position FROM entries WHERE video=1 AND image_position>? ORDER BY image_position LIMIT 1",
            arrayOf(after.toString())).use { if (it.moveToFirst()) return it.getInt(0) }
        if (wrap) db.rawQuery("SELECT image_position FROM entries WHERE video=1 ORDER BY image_position LIMIT 1", null)
            .use { if (it.moveToFirst()) return it.getInt(0) }
        return null
    }

    fun imagePosition(uri: String): Int {
        val id = DocRef(uri).id()
        db.rawQuery(
                "SELECT uri,image_position FROM entries WHERE image_position IS NOT NULL AND uri=?",
                arrayOf(uri),
            )
            .use {
                if (it.moveToFirst()) return it.getInt(1)
            }
        db.rawQuery(
                "SELECT image_position FROM entries WHERE image_position IS NOT NULL AND identity=? LIMIT 1",
                arrayOf(id),
            )
            .use {
                if (it.moveToFirst()) return it.getInt(0)
            }
        return -1
    }

    @JvmOverloads
    fun filteredCount(filter: String?, cancel: CancellationSignal? = null): Int {
        if (filter.isNullOrEmpty()) return count
        return db.rawQuery(
                "SELECT COUNT(*) FROM entries WHERE instr(folded,?)>0",
                arrayOf(filter.lowercase(Locale.ROOT)),
                cancel,
            )
            .use {
                it.moveToFirst()
                it.getInt(0)
            }
    }

    @Synchronized
    fun select(row: Row, selected: Boolean): Int {
        if (selected)
            db.execSQL(
                "INSERT OR IGNORE INTO selected SELECT id FROM entries WHERE uri=?",
                arrayOf(row.uri),
            )
        else
            db.execSQL(
                "DELETE FROM selected WHERE id=(SELECT id FROM entries WHERE uri=?)",
                arrayOf(row.uri),
            )
        return selectedCount()
    }

    fun selected(row: Row): Boolean =
        db.rawQuery("SELECT 1 FROM selected JOIN entries USING(id) WHERE uri=?", arrayOf(row.uri))
            .use { it.moveToFirst() }

    fun selectedCount(): Int =
        db.rawQuery("SELECT COUNT(*) FROM selected", null).use {
            it.moveToFirst()
            it.getInt(0)
        }

    fun selectedFolderCount(): Int = db.rawQuery(
        "SELECT COUNT(*) FROM entries JOIN selected USING(id) WHERE dir=1", null).use {
        it.moveToFirst(); it.getInt(0)
    }

    @JvmOverloads
    fun selectAll(filter: String? = ""): Int {
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM selected")
            if (filter.isNullOrEmpty())
                db.execSQL("INSERT INTO selected SELECT id FROM entries")
            else
                db.execSQL(
                    "INSERT INTO selected SELECT id FROM entries WHERE instr(folded,?)>0",
                    arrayOf(filter.lowercase(Locale.ROOT)),
                )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return selectedCount()
    }

    fun clearSelection() {
        db.execSQL("DELETE FROM selected")
    }

    fun selectedRows(): Cursor =
        db.rawQuery(
            "SELECT position,COALESCE(image_position,-1),name,mime,uri,dir,flags FROM entries JOIN selected USING(id) ORDER BY position",
            null,
        )

    override fun close() {
        if (owners.decrementAndGet() == 0) {
            synchronized(DirectoryIndex::class.java) {
                if (LIVE[key]?.get() === this) LIVE.remove(key)
            }
            db.close()
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    companion object {
        @JvmField val LIVE = HashMap<String, WeakReference<DirectoryIndex>>()

        @JvmStatic
        fun cached(tree: String, path: String): DirectoryIndex? {
            synchronized(DirectoryIndex::class.java) {
                val index = LIVE["$tree\n$path"]?.get() ?: return null
                if (index.stale) return null
                while (true) {
                    val n = index.owners.get()
                    if (n == 0) return null
                    if (index.owners.compareAndSet(n, n + 1)) return index
                }
            }
        }

        @JvmStatic
        fun invalidate() {
            synchronized(DirectoryIndex::class.java) {
                for (ref in LIVE.values) ref.get()?.stale = true
                LIVE.clear()
            }
        }

        @JvmStatic
        @Throws(IOException::class)
        fun build(
            context: Context,
            storage: StorageAccess,
            tree: String,
            path: String,
            cancel: CancellationSignal,
            progress: Progress,
        ): DirectoryIndex =
            build(context, tree, path, cancel, progress) { signal, visitor ->
                storage.stream(tree, path, signal, visitor)
            }

        @JvmStatic
        @Throws(IOException::class)
        fun build(
            context: Context,
            tree: String,
            path: String,
            cancel: CancellationSignal,
            progress: Progress,
            source: Source,
        ): DirectoryIndex = buildSnapshot(context, tree, path, cancel, progress, true, source)

        @JvmStatic
        @Throws(IOException::class)
        fun buildDirectories(
            context: Context,
            storage: StorageAccess,
            tree: String,
            path: String,
            cancel: CancellationSignal,
            progress: Progress,
        ): DirectoryIndex {
            cached(tree, path)?.let {
                return it
            }
            return buildSnapshot(context, tree, path, cancel, progress, false) { signal, visitor ->
                storage.stream(tree, path, signal) { entry ->
                    if (entry.directory) visitor.entry(entry)
                }
            }
        }

        private fun buildSnapshot(
            context: Context,
            tree: String,
            path: String,
            cancel: CancellationSignal,
            progress: Progress,
            cache: Boolean,
            source: Source,
        ): DirectoryIndex {
            if (cache)
                cached(tree, path)?.let {
                    return it
                }
            val index = DirectoryIndex(context, tree, path)
            try {
                val insert =
                    index.db.compileStatement(
                        "INSERT OR IGNORE INTO entries(uri,identity,name,folded,mime,dir,flags,sort_key) VALUES(?,?,?,?,?,?,?,?)"
                    )
                index.db.beginTransaction()
                var scanned = 0
                try {
                    source.stream(cancel) { entry ->
                        if (Thread.currentThread().isInterrupted) cancel.cancel()
                        cancel.throwIfCanceled()
                        if (entry.name.startsWith(".")) return@stream
                        insert.clearBindings()
                        insert.bindString(1, entry.uri.toString())
                        insert.bindString(2, DocRef(entry.uri.toString()).id())
                        insert.bindString(3, entry.name)
                        insert.bindString(4, entry.name.lowercase(Locale.ROOT))
                        insert.bindString(5, entry.mime)
                        insert.bindLong(6, if (entry.directory) 1L else 0L)
                        insert.bindLong(7, -1)
                        insert.bindBlob(8, NaturalOrder.key(entry.name))
                        insert.executeInsert()
                        scanned++
                        if (scanned % 512 == 0) progress.scanned(scanned)
                    }
                    index.db.setTransactionSuccessful()
                } finally {
                    index.db.endTransaction()
                    insert.close()
                }
                cancel.throwIfCanceled()
                index.db.execSQL("CREATE INDEX ordering ON entries(dir DESC,sort_key,name,uri)")
                index.db.execSQL("CREATE INDEX entry_name ON entries(name)")
                val update =
                    index.db.compileStatement(
                        "UPDATE entries SET position=?,image_position=?,video=? WHERE id=?"
                    )
                index.db.beginTransaction()
                try {
                    index.db
                        .rawQuery(
                            "SELECT id,name,mime,dir FROM entries ORDER BY dir DESC,sort_key,name,uri",
                            null,
                        )
                        .use { rows ->
                            var position = 0
                            var image = 0
                            while (rows.moveToNext()) {
                                cancel.throwIfCanceled()
                                update.clearBindings()
                                update.bindLong(1, (position++).toLong())
                                if (
                                    rows.getInt(3) == 0 &&
                                        VideoKinds.gallery(rows.getString(1), rows.getString(2))
                                )
                                    update.bindLong(2, (image++).toLong())
                                else update.bindNull(2)
                                val video = rows.getInt(3) == 0 && VideoKinds.supported(rows.getString(1), rows.getString(2))
                                update.bindLong(3, if (video) 1L else 0L)
                                if (video) index.videos++
                                update.bindLong(4, rows.getLong(0))
                                update.executeUpdateDelete()
                            }
                            index.count = position
                            index.images = image
                            index.db.setTransactionSuccessful()
                        }
                } finally {
                    index.db.endTransaction()
                    update.close()
                }
                index.db.execSQL("CREATE INDEX identities ON entries(identity)")
                index.db.execSQL("CREATE UNIQUE INDEX positions ON entries(position)")
                index.db.execSQL("CREATE UNIQUE INDEX image_positions ON entries(image_position)")
                index.db.execSQL("CREATE INDEX video_positions ON entries(image_position) WHERE video=1")
                if (cache)
                    synchronized(DirectoryIndex::class.java) {
                        LIVE[index.key] = WeakReference(index)
                    }
                progress.scanned(index.count)
                return index
            } catch (failure: Throwable) {
                index.close()
                when (failure) {
                    is IOException -> throw failure
                    is RuntimeException -> throw failure
                    is Error -> throw failure
                    else -> throw IOException(failure)
                }
            }
        }

        @JvmStatic
        fun row(cursor: Cursor): Row =
            Row(
                cursor.getInt(0),
                cursor.getInt(1),
                cursor.getString(2),
                cursor.getString(3),
                cursor.getString(4),
                cursor.getInt(5) != 0,
                cursor.getInt(6),
            )
    }
}
