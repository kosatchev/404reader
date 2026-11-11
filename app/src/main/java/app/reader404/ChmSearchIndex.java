package app.reader404;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.os.CancellationSignal;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Disposable, resumable text cache, independent of the source book and permanent bookmarks. */
final class ChmSearchIndex extends SQLiteOpenHelper {
  static final long BOOK_LIMIT = 64L * 1024 * 1024, TOTAL_LIMIT = 128L * 1024 * 1024;

  record State(int indexed, int total, int failed, boolean complete, boolean limited) {}

  record Result(String path, String title, String snippet) {}

  interface Progress {
    void update(State state);
  }

  final String fingerprint;
  private boolean closed;

  ChmSearchIndex(Context context, String fingerprint) {
    super(
        context.getApplicationContext(),
        new File(context.getCacheDir(), "chm-search.db").getAbsolutePath(),
        null,
        1);
    this.fingerprint = "text-v2-" + fingerprint;
    setWriteAheadLoggingEnabled(true);
  }

  @Override
  public void onCreate(SQLiteDatabase db) {
    db.execSQL(
        "CREATE TABLE books (doc TEXT PRIMARY KEY, total INTEGER NOT NULL, failed INTEGER NOT NULL,"
            + " complete INTEGER NOT NULL, limited INTEGER NOT NULL, used INTEGER NOT NULL)");
    db.execSQL(
        "CREATE TABLE pages (doc TEXT NOT NULL, path TEXT NOT NULL, title TEXT NOT NULL, text TEXT"
            + " NOT NULL, folded TEXT NOT NULL, bytes INTEGER NOT NULL, PRIMARY KEY(doc,path))");
  }

  @Override
  public void onUpgrade(SQLiteDatabase db, int old, int next) {}

  synchronized State state() {
    int count = 0;
    try (Cursor c =
        getReadableDatabase()
            .rawQuery("SELECT COUNT(*) FROM pages WHERE doc=?", new String[] {fingerprint})) {
      if (c.moveToFirst()) count = c.getInt(0);
    }
    try (Cursor c =
        getReadableDatabase()
            .rawQuery(
                "SELECT total,failed,complete,limited FROM books WHERE doc=?",
                new String[] {fingerprint})) {
      return c.moveToFirst()
          ? new State(count, c.getInt(0), c.getInt(1), c.getInt(2) != 0, c.getInt(3) != 0)
          : new State(count, 0, 0, false, false);
    }
  }

  synchronized void metadata(int total, int failed, boolean complete, boolean limited) {
    ContentValues v = new ContentValues();
    v.put("doc", fingerprint);
    v.put("total", total);
    v.put("failed", failed);
    v.put("complete", complete ? 1 : 0);
    v.put("limited", limited ? 1 : 0);
    v.put("used", System.currentTimeMillis());
    getWritableDatabase().insertWithOnConflict("books", null, v, SQLiteDatabase.CONFLICT_REPLACE);
  }

  synchronized boolean has(String path) {
    try (Cursor c =
        getReadableDatabase()
            .rawQuery(
                "SELECT 1 FROM pages WHERE doc=? AND path=?", new String[] {fingerprint, path})) {
      return c.moveToFirst();
    }
  }

  synchronized long bytes(String doc) {
    try (Cursor c =
        getReadableDatabase()
            .rawQuery(
                "SELECT COALESCE(SUM(bytes),0) FROM pages" + (doc == null ? "" : " WHERE doc=?"),
                doc == null ? null : new String[] {doc})) {
      c.moveToFirst();
      return c.getLong(0);
    }
  }

  synchronized void put(String path, String title, String text) throws IOException {
    if (text.length() > 300000) throw new IOException("chm_index_page_limit");
    String folded = text.toLowerCase(Locale.ROOT);
    int size =
        text.getBytes(StandardCharsets.UTF_8).length
            + folded.getBytes(StandardCharsets.UTF_8).length;
    if (bytes(fingerprint) + size > BOOK_LIMIT) throw new IOException("chm_index_limit");
    SQLiteDatabase db = getWritableDatabase();
    while (bytes(null) + size > TOTAL_LIMIT) {
      String old = null;
      try (Cursor c =
          db.rawQuery(
              "SELECT doc FROM books WHERE doc<>? ORDER BY used ASC LIMIT 1",
              new String[] {fingerprint})) {
        if (c.moveToFirst()) old = c.getString(0);
      }
      if (old == null) throw new IOException("chm_index_limit");
      db.delete("pages", "doc=?", new String[] {old});
      db.delete("books", "doc=?", new String[] {old});
    }
    ContentValues v = new ContentValues();
    v.put("doc", fingerprint);
    v.put("path", path);
    v.put("title", title);
    v.put("text", text);
    v.put("folded", folded);
    v.put("bytes", size);
    db.insertOrThrow("pages", null, v);
  }

  State build(BookContent book, BooleanSupplier cancelled, Progress progress) {
    int failed = 0, done = 0;
    boolean limited = false, complete = false;
    metadata(book.searchChapters().size(), 0, false, false);
    try {
      progress.update(state());
      for (String path : book.searchChapters()) {
        check(cancelled);
        if (!has(path)) {
          try {
            String text = book.plainText(path);
            check(cancelled);
            put(path, book.label(path), text);
          } catch (IOException failure) {
            if ("chm_index_limit".equals(failure.getMessage())) {
              limited = true;
              break;
            }
            failed++;
          } catch (IllegalArgumentException failure) {
            failed++;
          }
        }
        done++;
        if (done % 5 == 0 || done == book.searchChapters().size()) {
          metadata(book.searchChapters().size(), failed, false, false);
          progress.update(state());
        }
      }
      check(cancelled);
      complete = done == book.searchChapters().size();
    } catch (java.util.concurrent.CancellationException ignored) {
    } finally {
      metadata(book.searchChapters().size(), failed, complete, limited);
    }
    State result = state();
    progress.update(result);
    return result;
  }

  static void check(BooleanSupplier cancelled) {
    if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
      throw new java.util.concurrent.CancellationException();
  }

  synchronized void clearBook() {
    getWritableDatabase().delete("pages", "doc=?", new String[] {fingerprint});
    getWritableDatabase().delete("books", "doc=?", new String[] {fingerprint});
  }

  synchronized List<Result> search(String query, CancellationSignal cancellation) {
    List<Result> results = new ArrayList<>();
    if (closed) return results;
    String q = query.trim().replaceAll("\\s+", " ");
    if (q.isEmpty()) return results;
    // Persist a Unicode fold: SQLite's built-in lower() only handles ASCII on Android.
    try (Cursor c =
        getReadableDatabase()
            .rawQuery(
                "SELECT path,title,text FROM pages WHERE doc=? AND instr(folded,?)>0 ORDER BY path",
                new String[] {fingerprint, q.toLowerCase(Locale.ROOT)},
                cancellation)) {
      while (c.moveToNext()) {
        cancellation.throwIfCanceled();
        String text = c.getString(2);
        int offset = indexOf(text, q);
        if (offset < 0) offset = 0;
        int begin = Math.max(0, offset - 65),
            end = Math.min(text.length(), offset + q.length() + 100);
        results.add(
            new Result(
                c.getString(0),
                c.getString(1),
                (begin > 0 ? "…" : "")
                    + text.substring(begin, end)
                    + (end < text.length() ? "…" : "")));
      }
    }
    return results;
  }

  static int indexOf(String text, String query) {
    for (int i = 0; i <= text.length() - query.length(); i++)
      if (text.regionMatches(true, i, query, 0, query.length())) return i;
    return -1;
  }

  @Override
  public synchronized void close() {
    closed = true;
    super.close();
  }
}
