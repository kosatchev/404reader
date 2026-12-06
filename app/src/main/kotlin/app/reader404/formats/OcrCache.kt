package app.reader404.formats

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.LruCache
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.CancellationException
import org.json.JSONException

/** Disposable bounded OCR data, keyed by PDF content hash and model revision. */
internal class OcrCache(context: Context) :
    SQLiteOpenHelper(
        context.applicationContext,
        File(context.cacheDir, "ocr-results.db").absolutePath,
        null,
        1,
    ) {
    private var seenEpoch = -1L
    private val missing = HashSet<String>()
    private val memory =
        object : LruCache<String, OcrPage>(8 * 1024 * 1024) {
            override fun sizeOf(key: String, value: OcrPage): Int =
                value.text.length * 2 + value.words.size * 80 + 128
        }

    override fun onConfigure(db: SQLiteDatabase) {
        pragma(db, "PRAGMA busy_timeout=5000")
    }

    override fun onCreate(db: SQLiteDatabase) {
        pragma(db, "PRAGMA auto_vacuum=INCREMENTAL")
        db.execSQL(
            "CREATE TABLE pages (doc TEXT NOT NULL, profile TEXT NOT NULL, revision TEXT NOT NULL, page INTEGER NOT NULL, data TEXT NOT NULL, bytes INTEGER NOT NULL, used INTEGER NOT NULL, PRIMARY KEY(doc,profile,revision,page))"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, version: Int) {}

    private fun validateMemory() {
        if (seenEpoch != epoch) {
            memory.evictAll()
            missing.clear()
            seenEpoch = epoch
        }
    }

    fun get(doc: String, profile: OcrProfile, revision: String, page: Int): OcrPage? {
        synchronized(LOCK) {
            validateMemory()
            val key = key(doc, profile, revision, page)
            memory.get(key)?.let {
                return it
            }
            if (key in missing) return null
            val args = arrayOf(doc, profile.id, revision, page.toString())
            readableDatabase
                .rawQuery(
                    "SELECT data FROM pages WHERE doc=? AND profile=? AND revision=? AND page=?",
                    args,
                )
                .use { cursor ->
                    if (cursor.moveToFirst()) {
                        val value =
                            try {
                                OcrPage.parse(cursor.getString(0))
                            } catch (failure: Exception) {
                                if (
                                    failure !is JSONException &&
                                        failure !is IllegalArgumentException
                                )
                                    throw failure
                                writableDatabase.delete(
                                    "pages",
                                    "doc=? AND profile=? AND revision=? AND page=?",
                                    args,
                                )
                                null
                            }
                        if (value != null) {
                            memory.put(key, value)
                            return value
                        }
                    }
                }
            if (missing.size > 20000) missing.clear()
            missing.add(key)
            return null
        }
    }

    fun put(
        doc: String,
        profile: OcrProfile,
        revision: String,
        page: Int,
        value: OcrPage,
        expectedEpoch: Long,
    ) {
        val data = value.json()
        val bytes = data.toByteArray(StandardCharsets.UTF_8).size
        require(bytes <= MAX_PAGE_BYTES) { "ocr_limit" }
        synchronized(LOCK) {
            if (epoch != expectedEpoch) throw CancellationException()
            validateMemory()
            val db = writableDatabase
            val values =
                ContentValues().apply {
                    put("doc", doc)
                    put("profile", profile.id)
                    put("revision", revision)
                    put("page", page)
                    put("data", data)
                    put("bytes", bytes)
                    put("used", System.currentTimeMillis())
                }
            db.insertWithOnConflict("pages", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            memory.put(key(doc, profile, revision, page), value)
            missing.remove(key(doc, profile, revision, page))
            var total =
                db.rawQuery("SELECT COALESCE(SUM(bytes),0) FROM pages", null).use {
                    it.moveToFirst()
                    it.getLong(0)
                }
            if (total > MAX_BYTES) {
                db.rawQuery(
                        "SELECT doc,profile,revision,page,bytes FROM pages ORDER BY used ASC",
                        null,
                    )
                    .use { cursor ->
                        while (total > MAX_BYTES && cursor.moveToNext()) {
                            db.delete(
                                "pages",
                                "doc=? AND profile=? AND revision=? AND page=?",
                                arrayOf(
                                    cursor.getString(0),
                                    cursor.getString(1),
                                    cursor.getString(2),
                                    cursor.getInt(3).toString(),
                                ),
                            )
                            total -= cursor.getLong(4)
                        }
                    }
                memory.evictAll()
                missing.clear()
                pragma(db, "PRAGMA incremental_vacuum(128)")
            }
        }
    }

    override fun close() {
        synchronized(LOCK) {
            memory.evictAll()
            missing.clear()
            super.close()
        }
    }

    fun each(doc: String,action: (OcrProfile,String,Int,String)->Unit) = synchronized(LOCK) {
        readableDatabase.rawQuery("SELECT profile,revision,page,data FROM pages WHERE doc=? ORDER BY profile,page",arrayOf(doc)).use {cursor ->
            while(cursor.moveToNext()) action(OcrProfile.from(cursor.getString(0)),cursor.getString(1),cursor.getInt(2),cursor.getString(3))
        }
    }

    companion object {
        const val MAX_BYTES = 64L * 1024 * 1024
        const val MAX_PAGE_BYTES = 1500000
        private val LOCK = Any()
        private var epoch = 0L

        private fun pragma(db: SQLiteDatabase, statement: String) {
            db.rawQuery(statement, null).use { while (it.moveToNext()) {} }
        }

        @JvmStatic fun epoch(): Long = synchronized(LOCK) { epoch }

        @JvmStatic
        fun key(doc: String, profile: OcrProfile, revision: String, page: Int): String =
            doc + ":" + profile.id + ":" + revision + ":" + page

        @JvmStatic
        fun clear(context: Context) {
            synchronized(LOCK) {
                epoch++
                OcrCache(context).use { cache ->
                    val db = cache.writableDatabase
                    db.delete("pages", null, null)
                    pragma(db, "PRAGMA incremental_vacuum")
                }
            }
        }
    }
}
