package app.reader404;

import app.reader404.media.ImageKinds;
import app.reader404.storage.DocRef;

import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import java.util.*;
import org.json.*;

public final class LibraryStore extends SQLiteOpenHelper {
  public record Folder(String uri, String name) {}

  public final BookmarkStore places = new BookmarkStore(this);

  public LibraryStore(Context c) {
    super(c, "library.db", null, 6);
  }

  @Override
  public void onCreate(SQLiteDatabase db) {
    db.execSQL("CREATE TABLE docs (uri TEXT PRIMARY KEY, data TEXT NOT NULL)");
    db.execSQL("CREATE TABLE history (uri TEXT PRIMARY KEY, time INTEGER NOT NULL)");
    db.execSQL("CREATE TABLE folders (uri TEXT PRIMARY KEY, name TEXT NOT NULL)");
    createChapterProgress(db);
    BookmarkStore.create(db);
  }

  @Override
  public void onUpgrade(SQLiteDatabase db, int previous, int next) {
    if (previous < 5) createChapterProgress(db);
    if (previous < 6) {
      db.execSQL("DROP TABLE IF EXISTS bookmarks");
      db.execSQL("DROP TABLE IF EXISTS pdf_bookmarks");
      db.execSQL("DROP TABLE IF EXISTS chm_bookmarks");
      BookmarkStore.create(db);
    }
  }

  public synchronized void save(DocRef r) {
    ContentValues v = new ContentValues();
    v.put("uri", r.id());
    v.put("data", r.json().toString());
    getWritableDatabase().insertWithOnConflict("docs", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    if (!r.chmPath.isEmpty()) {
      ContentValues chapter = new ContentValues();
      chapter.put("uri", r.id());
      chapter.put("path", r.chmPath);
      chapter.put("data", r.json().toString());
      getWritableDatabase()
          .insertWithOnConflict("chapter_progress", null, chapter, SQLiteDatabase.CONFLICT_REPLACE);
    }
  }

  private void createChapterProgress(SQLiteDatabase db) {
    db.execSQL(
        "CREATE TABLE IF NOT EXISTS chapter_progress (uri TEXT NOT NULL,path TEXT NOT NULL,data"
            + " TEXT NOT NULL,PRIMARY KEY(uri,path))");
    try (Cursor cursor = db.rawQuery("SELECT data FROM docs", null)) {
      while (cursor.moveToNext())
        try {
          DocRef ref = DocRef.fromJson(new JSONObject(cursor.getString(0)));
          if (!ref.chmPath.isEmpty()) {
            ContentValues value = new ContentValues();
            value.put("uri", ref.id());
            value.put("path", ref.chmPath);
            value.put("data", ref.json().toString());
            db.insertWithOnConflict(
                "chapter_progress", null, value, SQLiteDatabase.CONFLICT_IGNORE);
          }
        } catch (JSONException ignored) {
        }
    }
  }

  public synchronized DocRef chapter(DocRef document, String path) {
    try (Cursor cursor =
        getReadableDatabase()
            .rawQuery(
                "SELECT data FROM chapter_progress WHERE uri=? AND path=?",
                new String[] {document.id(), path})) {
      if (cursor.moveToFirst()) {
        DocRef saved = DocRef.fromJson(new JSONObject(cursor.getString(0)));
        saved.uri = document.uri;
        saved.tree = document.tree;
        saved.path = document.path;
        saved.name = document.name;
        return saved;
      }
    } catch (JSONException ignored) {
    }
    return null;
  }

  public synchronized void clearProgress(String id) {
    SQLiteDatabase db = getWritableDatabase();
    db.beginTransaction();
    try {
      List<DocRef> reset = new ArrayList<>();
      try (Cursor cursor =
          db.rawQuery(
              id == null ? "SELECT data FROM docs" : "SELECT data FROM docs WHERE uri=?",
              id == null ? null : new String[] {new DocRef(id).id()})) {
        while (cursor.moveToNext())
          try {
            DocRef ref = DocRef.fromJson(new JSONObject(cursor.getString(0)));
            if (id != null || ref.readingDocument()) reset.add(ref);
          } catch (JSONException ignored) {
          }
      }
      for (DocRef ref : reset) {
        ref.clearProgress();
        ContentValues value = new ContentValues();
        value.put("data", ref.json().toString());
        db.update("docs", value, "uri=?", new String[] {ref.id()});
        db.delete("chapter_progress", "uri=?", new String[] {ref.id()});
      }
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
  }

  public synchronized DocRef get(String uri) {
    try (Cursor c =
        getReadableDatabase()
            .rawQuery("SELECT data FROM docs WHERE uri=?", new String[] {new DocRef(uri).id()})) {
      if (c.moveToFirst()) return DocRef.fromJson(new JSONObject(c.getString(0)));
    } catch (Exception ignored) {
    }
    return null;
  }

  public synchronized void visited(DocRef r) {
    save(r);
    ContentValues v = new ContentValues();
    v.put("uri", r.id());
    v.put("time", System.currentTimeMillis());
    getWritableDatabase().insertWithOnConflict("history", null, v, SQLiteDatabase.CONFLICT_REPLACE);
  }

  public void remove(String table, String uri) {
    if (!Arrays.asList("history", "folders").contains(table)) throw new IllegalArgumentException();
    getWritableDatabase().delete(table, "uri=?", new String[] {uri});
  }

  public void clearHistory() {
    getWritableDatabase().delete("history", null, null);
  }

  public List<DocRef> documents(boolean history) {
    List<DocRef> list = new ArrayList<>();
    String table = history ? "history" : "(SELECT DISTINCT uri FROM reading_bookmarks)";
    try (Cursor c =
        getReadableDatabase()
            .rawQuery(
                "SELECT d.data FROM docs d JOIN "
                    + table
                    + " s ON s.uri=d.uri"
                    + (history ? " ORDER BY s.time DESC, s.uri" : ""),
                null)) {
      while (c.moveToNext())
        try {
          list.add(DocRef.fromJson(new JSONObject(c.getString(0))));
        } catch (JSONException ignored) {
        }
    }
    if (!history)
      list.sort(
          Comparator.comparing(DocRef::label, String.CASE_INSENSITIVE_ORDER)
              .thenComparing(DocRef::id));
    return list;
  }

  /** Relocate identities and all saved places in one database transaction. */
  public synchronized void relocate(String oldUri, DocRef destination) {
    String old = new DocRef(oldUri).id(), next = destination.id();
    if (old.equals(next)) {
      save(destination);
      places.revision++;
      return;
    }
    if (get(oldUri) == null) return; // Unopened files have no library state to relocate.
    SQLiteDatabase db = getWritableDatabase();
    db.beginTransaction();
    try {
      DocRef previous = get(oldUri);
      DocRef updated = previous == null ? destination.copy() : previous;
      updated.uri = destination.uri;
      updated.name = destination.name;
      updated.tree = destination.tree;
      updated.path = destination.path;
      if (ImageKinds.supported(updated.name, updated.mime)) updated.title = "";
      save(updated);
      for (String table : Arrays.asList("history", "chapter_progress", "reading_bookmarks")) {
        ContentValues values = new ContentValues();
        values.put("uri", next);
        db.updateWithOnConflict(
            table, values, "uri=?", new String[] {old}, SQLiteDatabase.CONFLICT_REPLACE);
      }
      db.delete("docs", "uri=?", new String[] {old});
      places.revision++;
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
  }

  public void folder(String uri, String name) {
    ContentValues v = new ContentValues();
    v.put("uri", uri);
    v.put("name", name);
    getWritableDatabase().insertWithOnConflict("folders", null, v, SQLiteDatabase.CONFLICT_REPLACE);
  }

  public List<Folder> folders() {
    List<Folder> out = new ArrayList<>();
    try (Cursor c = getReadableDatabase().rawQuery("SELECT uri,name FROM folders", null)) {
      while (c.moveToNext()) out.add(new Folder(c.getString(0), c.getString(1)));
    }
    out.sort(
        Comparator.comparing(Folder::name, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Folder::uri));
    return out;
  }
}
