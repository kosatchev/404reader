package app.reader404.library

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/** Streaming folder index and durable journal of pending writes and explicit local edits. */
internal class PortableIndex(context: Context) : SQLiteOpenHelper(context, "portable-index.db", null, 1) {
    @Volatile var ocrRevision: Long = 0
        private set
    fun invalidateOcr() { ocrRevision++ }
    override fun onConfigure(db: SQLiteDatabase) {
        db.execSQL("PRAGMA cache_size=-2048")
        // Pending writes are retained, so disk exhaustion is an explicit error rather than eviction.
        db.maximumSize=512L*1024*1024
    }
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        // Re-read clean folder files after a process restart; retain accepted pending writes.
        db.execSQL("UPDATE folders SET loaded=0 WHERE dirty=0")
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE folders(id TEXT PRIMARY KEY,tree TEXT NOT NULL,path TEXT NOT NULL,loaded INTEGER NOT NULL DEFAULT 0,dirty INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE records(folder TEXT NOT NULL,kind TEXT NOT NULL,doc TEXT NOT NULL,entry TEXT NOT NULL,data TEXT NOT NULL,PRIMARY KEY(folder,kind,doc,entry))")
        db.execSQL("CREATE TABLE documents(uri TEXT PRIMARY KEY,folder TEXT NOT NULL,name TEXT NOT NULL,UNIQUE(folder,name))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { error("Unsupported portable index version") }
    fun put(folder: String, kind: String, doc: String, entry: String, value: JSONObject) {
        val json=value.toString()
        if(json.toByteArray(Charsets.UTF_8).size>PortableJson.MAX_RECORD) throw java.io.IOException("portable_limit")
        val row=writableDatabase.insertWithOnConflict("records", null, ContentValues().apply {
            put("folder",folder); put("kind",kind); put("doc",doc); put("entry",entry); put("data",json)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        if(row<0) throw java.io.IOException("portable_index_write")
        if (kind == "O" || kind == "V") invalidateOcr()
    }
    fun get(folder: String, kind: String, doc: String = "", entry: String = ""): JSONObject? =
        readableDatabase.rawQuery("SELECT data FROM records WHERE folder=? AND kind=? AND doc=? AND entry=?",
            arrayOf(folder,kind,doc,entry)).use { if (it.moveToFirst()) JSONObject(it.getString(0)) else null }
    fun each(folder: String, kind: String, doc: String? = null, action: (String,String,JSONObject) -> Unit) {
        val args = if (doc == null) arrayOf(folder,kind) else arrayOf(folder,kind,doc)
        readableDatabase.rawQuery("SELECT doc,entry,data FROM records WHERE folder=? AND kind=?"+
            (if(doc==null) "" else " AND doc=?")+" ORDER BY doc,entry",args).use { c ->
            while(c.moveToNext()) action(c.getString(0),c.getString(1),JSONObject(c.getString(2)))
        }
    }
    fun delete(folder: String, kind: String, doc: String? = null) {
        writableDatabase.delete("records","folder=? AND kind=?"+(if(doc==null) "" else " AND doc=?"),
            if(doc==null) arrayOf(folder,kind) else arrayOf(folder,kind,doc))
        if (kind == "O" || kind == "V") invalidateOcr()
    }
    fun map(uri: String, folder: String, name: String) {
        writableDatabase.insertWithOnConflict("documents",null,ContentValues().apply {
            put("uri",uri);put("folder",folder);put("name",name)
        },SQLiteDatabase.CONFLICT_REPLACE)
    }
}
