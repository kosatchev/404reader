package app.reader404;

import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import java.util.*;
import org.json.*;

final class LibraryStore extends SQLiteOpenHelper {
  record Folder(String uri, String name) {}

  LibraryStore(Context c) {
    super(c, "library.db", null, 5);
  }

  @Override
  public void onCreate(SQLiteDatabase db) {
    db.execSQL("CREATE TABLE docs (uri TEXT PRIMARY KEY, data TEXT NOT NULL)");
    db.execSQL("CREATE TABLE bookmarks (uri TEXT PRIMARY KEY)");
    db.execSQL("CREATE TABLE history (uri TEXT PRIMARY KEY, time INTEGER NOT NULL)");
    db.execSQL("CREATE TABLE folders (uri TEXT PRIMARY KEY, name TEXT NOT NULL)");
    createPdfBookmarks(db);
    createChmBookmarks(db);
    createChapterProgress(db);
  }

  @Override
  public void onUpgrade(SQLiteDatabase d, int a, int b) {
    if (a < 2) createPdfBookmarks(d);
    if (a < 3) createChmBookmarks(d);
    else if (a < 4) {
      d.execSQL("ALTER TABLE chm_bookmarks ADD COLUMN anchor TEXT NOT NULL DEFAULT ''");
      d.execSQL("ALTER TABLE chm_bookmarks ADD COLUMN offset REAL NOT NULL DEFAULT 0");
      d.execSQL("ALTER TABLE chm_bookmarks ADD COLUMN progress REAL NOT NULL DEFAULT 0");
    }
    if (a < 5) createChapterProgress(d);
  }

  record ChmBookmark(
      String path,
      String fragment,
      String title,
      float x,
      float y,
      String anchor,
      float offset,
      float progress) {}

  private void createChmBookmarks(SQLiteDatabase db) {
    db.execSQL(
        "CREATE TABLE IF NOT EXISTS chm_bookmarks (uri TEXT NOT NULL, path TEXT NOT NULL, fragment"
            + " TEXT NOT NULL, title TEXT NOT NULL, x REAL NOT NULL, y REAL NOT NULL, anchor TEXT"
            + " NOT NULL DEFAULT '', offset REAL NOT NULL DEFAULT 0, progress REAL NOT NULL DEFAULT"
            + " 0, PRIMARY KEY(uri,path,fragment))");
  }

  synchronized List<ChmBookmark> chmBookmarks(DocRef ref) {
    List<ChmBookmark> items = new ArrayList<>();
    try (Cursor c =
        getReadableDatabase()
            .rawQuery(
                "SELECT path,fragment,title,x,y,anchor,offset,progress FROM chm_bookmarks WHERE"
                    + " uri=? ORDER BY path,fragment",
                new String[] {ref.id()})) {
      while (c.moveToNext())
        items.add(
            new ChmBookmark(
                c.getString(0),
                c.getString(1),
                c.getString(2),
                c.getFloat(3),
                c.getFloat(4),
                c.getString(5),
                c.getFloat(6),
                c.getFloat(7)));
    }
    return items;
  }

  synchronized void chmBookmark(DocRef ref, String title, boolean on) {
    if (!on) {
      getWritableDatabase()
          .delete(
              "chm_bookmarks",
              "uri=? AND path=? AND fragment=?",
              new String[] {ref.id(), ref.chmPath, ref.fragment});
      return;
    }
    bookmark(ref, true);
    ContentValues value = new ContentValues();
    value.put("uri", ref.id());
    value.put("path", ref.chmPath);
    value.put("fragment", ref.fragment);
    value.put("title", title);
    value.put("x", ref.x);
    value.put("y", ref.y);
    value.put("anchor", ref.bookAnchor);
    value.put("offset", ref.bookOffset);
    value.put("progress", ref.bookProgress);
    getWritableDatabase()
        .insertWithOnConflict("chm_bookmarks", null, value, SQLiteDatabase.CONFLICT_REPLACE);
  }

  private void createPdfBookmarks(SQLiteDatabase db) {
    db.execSQL(
        "CREATE TABLE IF NOT EXISTS pdf_bookmarks (uri TEXT NOT NULL, page INTEGER NOT NULL,"
            + " PRIMARY KEY(uri,page))");
  }

  synchronized List<Integer> pdfBookmarks(DocRef ref) {
    List<Integer> result = new ArrayList<>();
    try (Cursor c =
        getReadableDatabase()
            .rawQuery(
                "SELECT page FROM pdf_bookmarks WHERE uri=? ORDER BY page",
                new String[] {ref.id()})) {
      while (c.moveToNext()) result.add(c.getInt(0));
    }
    return result;
  }

  synchronized void pdfBookmark(DocRef ref, int page, boolean on) {
    if (on) {
      bookmark(ref, true);
      ContentValues v = new ContentValues();
      v.put("uri", ref.id());
      v.put("page", page);
      getWritableDatabase()
          .insertWithOnConflict("pdf_bookmarks", null, v, SQLiteDatabase.CONFLICT_IGNORE);
    } else
      getWritableDatabase()
          .delete(
              "pdf_bookmarks", "uri=? AND page=?", new String[] {ref.id(), Integer.toString(page)});
  }

  synchronized void save(DocRef r) {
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

  synchronized DocRef chapter(DocRef document, String path) {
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

  synchronized void clearProgress(String id) {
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

  synchronized DocRef get(String uri) {
    try (Cursor c =
        getReadableDatabase()
            .rawQuery("SELECT data FROM docs WHERE uri=?", new String[] {new DocRef(uri).id()})) {
      if (c.moveToFirst()) return DocRef.fromJson(new JSONObject(c.getString(0)));
    } catch (Exception ignored) {
    }
    return null;
  }

  synchronized void visited(DocRef r) {
    save(r);
    ContentValues v = new ContentValues();
    v.put("uri", r.id());
    v.put("time", System.currentTimeMillis());
    getWritableDatabase().insertWithOnConflict("history", null, v, SQLiteDatabase.CONFLICT_REPLACE);
  }

  boolean bookmarked(DocRef r) {
    return exists("bookmarks", r.id());
  }

  private boolean exists(String table, String id) {
    try (Cursor c =
        getReadableDatabase()
            .rawQuery("SELECT 1 FROM " + table + " WHERE uri=?", new String[] {id})) {
      return c.moveToFirst();
    }
  }

  void bookmark(DocRef r, boolean on) {
    save(r);
    if (on) {
      ContentValues v = new ContentValues();
      v.put("uri", r.id());
      getWritableDatabase()
          .insertWithOnConflict("bookmarks", null, v, SQLiteDatabase.CONFLICT_IGNORE);
    } else remove("bookmarks", r.id());
  }

  void remove(String table, String uri) {
    if (!Arrays.asList("bookmarks", "history", "folders").contains(table))
      throw new IllegalArgumentException();
    getWritableDatabase().delete(table, "uri=?", new String[] {uri});
  }

  void clearHistory() {
    getWritableDatabase().delete("history", null, null);
  }

  List<DocRef> documents(boolean history) {
    List<DocRef> list = new ArrayList<>();
    String table = history ? "history" : "bookmarks";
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
  synchronized void relocate(String oldUri, DocRef destination) {
    String old = new DocRef(oldUri).id(), next = destination.id();
    if (old.equals(next)) {
      save(destination);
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
      for (String table :
          Arrays.asList(
              "bookmarks", "history", "pdf_bookmarks", "chm_bookmarks", "chapter_progress")) {
        ContentValues values = new ContentValues();
        values.put("uri", next);
        db.updateWithOnConflict(
            table, values, "uri=?", new String[] {old}, SQLiteDatabase.CONFLICT_REPLACE);
      }
      db.delete("docs", "uri=?", new String[] {old});
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
  }

  void folder(String uri, String name) {
    ContentValues v = new ContentValues();
    v.put("uri", uri);
    v.put("name", name);
    getWritableDatabase().insertWithOnConflict("folders", null, v, SQLiteDatabase.CONFLICT_REPLACE);
  }

  List<Folder> folders() {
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
