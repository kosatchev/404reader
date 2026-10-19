package app.reader404;

import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import android.util.LruCache;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CancellationException;

/** Private, disposable OCR data. The PDF content hash and model revision prevent stale results. */
final class OcrCache extends SQLiteOpenHelper {
  static final long MAX_BYTES = 64L * 1024 * 1024;
  static final int MAX_PAGE_BYTES = 1500000;
  private static final Object LOCK = new Object();
  private static long epoch;
  private long seenEpoch = -1;
  private final Set<String> missing = new HashSet<>();
  private final LruCache<String, OcrPage> memory =
      new LruCache<>(8 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, OcrPage value) {
          return value.text.length() * 2 + value.words.size() * 80 + 128;
        }
      };

  OcrCache(Context context) {
    super(
        context.getApplicationContext(),
        new File(context.getCacheDir(), "ocr-results.db").getAbsolutePath(),
        null,
        1);
  }

  private static void pragma(SQLiteDatabase db, String statement) {
    try (Cursor cursor = db.rawQuery(statement, null)) {
      while (cursor.moveToNext()) {}
    }
  }

  @Override
  public void onConfigure(SQLiteDatabase db) {
    pragma(db, "PRAGMA busy_timeout=5000");
  }

  @Override
  public void onCreate(SQLiteDatabase db) {
    pragma(db, "PRAGMA auto_vacuum=INCREMENTAL");
    db.execSQL(
        "CREATE TABLE pages (doc TEXT NOT NULL, profile TEXT NOT NULL, revision TEXT NOT NULL, page"
            + " INTEGER NOT NULL, data TEXT NOT NULL, bytes INTEGER NOT NULL, used INTEGER NOT"
            + " NULL, PRIMARY KEY(doc,profile,revision,page))");
  }

  @Override
  public void onUpgrade(SQLiteDatabase db, int old, int version) {}

  static long epoch() {
    synchronized (LOCK) {
      return epoch;
    }
  }

  private void validateMemory() {
    if (seenEpoch != epoch) {
      memory.evictAll();
      missing.clear();
      seenEpoch = epoch;
    }
  }

  static String key(String doc, OcrProfile profile, String revision, int page) {
    return doc + ":" + profile.id + ":" + revision + ":" + page;
  }

  OcrPage get(String doc, OcrProfile profile, String revision, int page) {
    synchronized (LOCK) {
      validateMemory();
      String key = key(doc, profile, revision, page);
      OcrPage hot = memory.get(key);
      if (hot != null) return hot;
      if (missing.contains(key)) return null;
      String[] args = {doc, profile.id, revision, Integer.toString(page)};
      try (Cursor c =
          getReadableDatabase()
              .rawQuery(
                  "SELECT data FROM pages WHERE doc=? AND profile=? AND revision=? AND page=?",
                  args)) {
        if (c.moveToFirst())
          try {
            OcrPage value = OcrPage.parse(c.getString(0));
            memory.put(key, value);
            return value;
          } catch (org.json.JSONException | IllegalArgumentException invalid) {
            getWritableDatabase()
                .delete("pages", "doc=? AND profile=? AND revision=? AND page=?", args);
          }
      }
      if (missing.size() > 20000) missing.clear();
      missing.add(key);
      return null;
    }
  }

  void put(
      String doc,
      OcrProfile profile,
      String revision,
      int page,
      OcrPage value,
      long expectedEpoch) {
    String data = value.json();
    int bytes = data.getBytes(StandardCharsets.UTF_8).length;
    if (bytes > MAX_PAGE_BYTES) throw new IllegalArgumentException("ocr_limit");
    synchronized (LOCK) {
      if (epoch != expectedEpoch) throw new CancellationException();
      validateMemory();
      SQLiteDatabase db = getWritableDatabase();
      ContentValues v = new ContentValues();
      v.put("doc", doc);
      v.put("profile", profile.id);
      v.put("revision", revision);
      v.put("page", page);
      v.put("data", data);
      v.put("bytes", bytes);
      v.put("used", System.currentTimeMillis());
      db.insertWithOnConflict("pages", null, v, SQLiteDatabase.CONFLICT_REPLACE);
      memory.put(key(doc, profile, revision, page), value);
      missing.remove(key(doc, profile, revision, page));
      long total;
      try (Cursor c = db.rawQuery("SELECT COALESCE(SUM(bytes),0) FROM pages", null)) {
        c.moveToFirst();
        total = c.getLong(0);
      }
      if (total > MAX_BYTES) {
        try (Cursor c =
            db.rawQuery(
                "SELECT doc,profile,revision,page,bytes FROM pages ORDER BY used ASC", null)) {
          while (total > MAX_BYTES && c.moveToNext()) {
            db.delete(
                "pages",
                "doc=? AND profile=? AND revision=? AND page=?",
                new String[] {
                  c.getString(0), c.getString(1), c.getString(2), Integer.toString(c.getInt(3))
                });
            total -= c.getLong(4);
          }
        }
        memory.evictAll();
        missing.clear();
        pragma(db, "PRAGMA incremental_vacuum(128)");
      }
    }
  }

  static void clear(Context context) {
    synchronized (LOCK) {
      epoch++;
      try (OcrCache cache = new OcrCache(context)) {
        SQLiteDatabase db = cache.getWritableDatabase();
        db.delete("pages", null, null);
        pragma(db, "PRAGMA incremental_vacuum");
      }
    }
  }

  @Override
  public void close() {
    synchronized (LOCK) {
      memory.evictAll();
      missing.clear();
      super.close();
    }
  }
}
