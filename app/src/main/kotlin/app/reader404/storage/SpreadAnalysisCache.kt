package app.reader404.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.reader404.reader.SpreadDetector
import java.io.File

/** Worker-owned disposable cache, separate from the user's library. At most 20,000 analyses. */
internal class SpreadAnalysisCache(context: Context) : AutoCloseable {
    private val helper = object : SQLiteOpenHelper(context, File(context.cacheDir, "spread-analysis.db").path, null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE analysis (key TEXT PRIMARY KEY, cut REAL, confidence REAL NOT NULL, used INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX analysis_used ON analysis(used)")
        }
        override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit
    }
    fun get(key: String): SpreadDetector.Result? = helper.readableDatabase.rawQuery(
        "SELECT cut,confidence FROM analysis WHERE key=?", arrayOf(key)).use { cursor ->
        if (!cursor.moveToFirst()) null else SpreadDetector.Result(if (cursor.isNull(0)) null else cursor.getFloat(0), cursor.getFloat(1))
    }
    fun put(key: String, result: SpreadDetector.Result) {
        val db = helper.writableDatabase
        val values = ContentValues().apply {
            put("key", key); put("cut", result.cut); put("confidence", result.confidence); put("used", System.currentTimeMillis())
        }
        db.insertWithOnConflict("analysis", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        db.execSQL("DELETE FROM analysis WHERE key IN (SELECT key FROM analysis ORDER BY used DESC LIMIT -1 OFFSET 20000)")
    }
    override fun close() = helper.close()
}
