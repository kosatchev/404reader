package app.reader404;

import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import java.util.*;
import org.json.*;

final class LibraryStore extends SQLiteOpenHelper {
  record Folder(String uri, String name) {}

  LibraryStore(Context c) {
    super(c, "library.db", null, 2);
  }

  @Override
  public void onCreate(SQLiteDatabase db) {
    db.execSQL("CREATE TABLE docs (uri TEXT PRIMARY KEY, data TEXT NOT NULL)");
    db.execSQL("CREATE TABLE bookmarks (uri TEXT PRIMARY KEY)");
    db.execSQL("CREATE TABLE history (uri TEXT PRIMARY KEY, time INTEGER NOT NULL)");
    db.execSQL("CREATE TABLE folders (uri TEXT PRIMARY KEY, name TEXT NOT NULL)");
    createPdfBookmarks(db);
  }

  @Override
  public void onUpgrade(SQLiteDatabase d, int a, int b) {
    if (a < 2) createPdfBookmarks(d);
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
