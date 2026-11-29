package app.reader404;

import android.content.Context;
import android.database.*;
import android.database.sqlite.*;
import android.net.Uri;
import android.os.CancellationSignal;
import java.io.*;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Disk-backed directory snapshot. No image files are opened during enumeration or sorting. */
final class DirectoryIndex implements AutoCloseable {
  record Row(
      int position,
      int imagePosition,
      String name,
      String mime,
      String uri,
      boolean directory,
      int flags) {
    StorageAccess.Entry entry() {
      return new StorageAccess.Entry(name, mime, Uri.parse(uri), directory);
    }
  }

  interface Progress {
    void scanned(int files);
  }

  static final Map<String, WeakReference<DirectoryIndex>> LIVE = new HashMap<>();
  final String tree, path, key;
  final File file;
  final SQLiteDatabase db;
  final AtomicInteger owners = new AtomicInteger(1);
  volatile boolean stale;
  int count, images;

  DirectoryIndex(Context context, String tree, String path) throws IOException {
    this.tree = tree;
    this.path = path;
    key = tree + "\n" + path;
    file = File.createTempFile("directory-index-", ".db", context.getCacheDir());
    db = SQLiteDatabase.openOrCreateDatabase(file, null);
    db.execSQL("PRAGMA temp_store=FILE");
    db.execSQL("PRAGMA cache_size=-2048");
    db.execSQL(
        "CREATE TABLE entries(id INTEGER PRIMARY KEY,uri TEXT NOT NULL UNIQUE,identity TEXT NOT"
            + " NULL,name TEXT NOT NULL,folded TEXT NOT NULL,mime TEXT NOT NULL,dir INTEGER NOT"
            + " NULL,flags INTEGER NOT NULL,sort_key BLOB NOT NULL,position INTEGER,image_position"
            + " INTEGER)");
    db.execSQL("CREATE TABLE selected(id INTEGER PRIMARY KEY)");
  }

  static synchronized DirectoryIndex cached(String tree, String path) {
    var weak = LIVE.get(tree + "\n" + path);
    DirectoryIndex index = weak == null ? null : weak.get();
    if (index == null || index.stale) return null;
    for (; ; ) {
      int n = index.owners.get();
      if (n == 0) return null;
      if (index.owners.compareAndSet(n, n + 1)) return index;
    }
  }

  static synchronized void invalidate() {
    for (var ref : LIVE.values()) {
      DirectoryIndex i = ref.get();
      if (i != null) i.stale = true;
    }
    LIVE.clear();
  }

  static DirectoryIndex build(
      Context context,
      StorageAccess storage,
      String tree,
      String path,
      CancellationSignal cancel,
      Progress progress)
      throws IOException {
    return build(
        context,
        tree,
        path,
        cancel,
        progress,
        (signal, visitor) -> storage.stream(tree, path, signal, visitor));
  }

  interface Source {
    void stream(CancellationSignal signal, StorageAccess.Visitor visitor) throws IOException;
  }

  static DirectoryIndex build(
      Context context,
      String tree,
      String path,
      CancellationSignal cancel,
      Progress progress,
      Source source)
      throws IOException {
    DirectoryIndex cached = cached(tree, path);
    if (cached != null) return cached;
    DirectoryIndex index = new DirectoryIndex(context, tree, path);
    try {
      SQLiteStatement insert =
          index.db.compileStatement(
              "INSERT OR IGNORE INTO entries(uri,identity,name,folded,mime,dir,flags,sort_key)"
                  + " VALUES(?,?,?,?,?,?,?,?)");
      index.db.beginTransaction();
      int[] scanned = {0};
      try {
        source.stream(
            cancel,
            entry -> {
              if (Thread.currentThread().isInterrupted()) cancel.cancel();
              cancel.throwIfCanceled();
              insert.clearBindings();
              insert.bindString(1, entry.uri().toString());
              insert.bindString(2, new DocRef(entry.uri().toString()).id());
              insert.bindString(3, entry.name());
              insert.bindString(4, entry.name().toLowerCase(Locale.ROOT));
              insert.bindString(5, entry.mime());
              insert.bindLong(6, entry.directory() ? 1 : 0);
              insert.bindLong(7, -1);
              insert.bindBlob(8, NaturalOrder.key(entry.name()));
              insert.executeInsert();
              if (++scanned[0] % 512 == 0) progress.scanned(scanned[0]);
            });
        index.db.setTransactionSuccessful();
      } finally {
        index.db.endTransaction();
        insert.close();
      }
      cancel.throwIfCanceled();
      index.db.execSQL("CREATE INDEX ordering ON entries(dir DESC,sort_key,name,uri)");
      SQLiteStatement update =
          index.db.compileStatement("UPDATE entries SET position=?,image_position=? WHERE id=?");
      index.db.beginTransaction();
      try (Cursor rows =
          index.db.rawQuery(
              "SELECT id,name,mime,dir FROM entries ORDER BY dir DESC,sort_key,name,uri", null)) {
        int position = 0, image = 0;
        while (rows.moveToNext()) {
          cancel.throwIfCanceled();
          update.clearBindings();
          update.bindLong(1, position++);
          if (rows.getInt(3) == 0 && ImageKinds.supported(rows.getString(1), rows.getString(2)))
            update.bindLong(2, image++);
          else update.bindNull(2);
          update.bindLong(3, rows.getLong(0));
          update.executeUpdateDelete();
        }
        index.count = position;
        index.images = image;
        index.db.setTransactionSuccessful();
      } finally {
        index.db.endTransaction();
        update.close();
      }
      index.db.execSQL("CREATE INDEX identities ON entries(identity)");
      index.db.execSQL("CREATE UNIQUE INDEX positions ON entries(position)");
      index.db.execSQL("CREATE UNIQUE INDEX image_positions ON entries(image_position)");
      synchronized (DirectoryIndex.class) {
        LIVE.put(index.key, new WeakReference<>(index));
      }
      progress.scanned(index.count);
      return index;
    } catch (Throwable failure) {
      index.close();
      if (failure instanceof IOException io) throw io;
      if (failure instanceof RuntimeException runtime) throw runtime;
      if (failure instanceof Error error) throw error;
      throw new IOException(failure);
    }
  }

  List<Row> window(
      int start, int limit, boolean onlyImages, String filter, CancellationSignal cancel) {
    limit = Math.min(256, Math.max(1, limit));
    start = Math.max(0, start);
    String pos = onlyImages ? "image_position" : "position";
    String where = onlyImages ? "image_position IS NOT NULL" : "1";
    List<String> args = new ArrayList<>();
    String q = filter == null ? "" : filter.toLowerCase(Locale.ROOT);
    if (q.isEmpty()) {
      where += " AND " + pos + ">=? AND " + pos + "<?";
      args.add(Integer.toString(start));
      args.add(Long.toString((long) start + limit));
    } else {
      where += " AND instr(folded,?)>0";
      args.add(q);
    }
    String query =
        "SELECT position,COALESCE(image_position,-1),name,mime,uri,dir,flags FROM entries WHERE "
            + where
            + " ORDER BY "
            + pos;
    if (!q.isEmpty()) query += " LIMIT " + limit + " OFFSET " + start;
    List<Row> out = new ArrayList<>(limit);
    try (Cursor c = db.rawQuery(query, args.toArray(new String[0]), cancel)) {
      while (c.moveToNext()) out.add(row(c));
    }
    return out;
  }

  static Row row(Cursor c) {
    return new Row(
        c.getInt(0),
        c.getInt(1),
        c.getString(2),
        c.getString(3),
        c.getString(4),
        c.getInt(5) != 0,
        c.getInt(6));
  }

  Row image(int position) {
    List<Row> rows = window(position, 1, true, "", null);
    return rows.isEmpty() ? null : rows.get(0);
  }

  int imagePosition(String uri) {
    String id = new DocRef(uri).id();
    try (Cursor c =
        db.rawQuery(
            "SELECT uri,image_position FROM entries WHERE image_position IS NOT NULL AND uri=?",
            new String[] {uri})) {
      if (c.moveToFirst()) return c.getInt(1);
    }
    try (Cursor c =
        db.rawQuery(
            "SELECT image_position FROM entries WHERE image_position IS NOT NULL AND identity=?"
                + " LIMIT 1",
            new String[] {id})) {
      if (c.moveToFirst()) return c.getInt(0);
    }
    return -1;
  }

  int filteredCount(String filter) {
    if (filter == null || filter.isEmpty()) return count;
    try (Cursor c =
        db.rawQuery(
            "SELECT COUNT(*) FROM entries WHERE instr(folded,?)>0",
            new String[] {filter.toLowerCase(Locale.ROOT)})) {
      c.moveToFirst();
      return c.getInt(0);
    }
  }

  synchronized int select(Row row, boolean selected) {
    if (selected)
      db.execSQL(
          "INSERT OR IGNORE INTO selected SELECT id FROM entries WHERE uri=? AND dir=0",
          new Object[] {row.uri()});
    else
      db.execSQL(
          "DELETE FROM selected WHERE id=(SELECT id FROM entries WHERE uri=?)",
          new Object[] {row.uri()});
    return selectedCount();
  }

  boolean selected(Row row) {
    try (Cursor c =
        db.rawQuery(
            "SELECT 1 FROM selected JOIN entries USING(id) WHERE uri=?",
            new String[] {row.uri()})) {
      return c.moveToFirst();
    }
  }

  int selectedCount() {
    try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM selected", null)) {
      c.moveToFirst();
      return c.getInt(0);
    }
  }

  int selectAll() {
    return selectAll("");
  }

  int selectAll(String filter) {
    db.beginTransaction();
    try {
      db.execSQL("DELETE FROM selected");
      if (filter == null || filter.isEmpty())
        db.execSQL("INSERT INTO selected SELECT id FROM entries WHERE dir=0");
      else
        db.execSQL(
            "INSERT INTO selected SELECT id FROM entries WHERE dir=0 AND instr(folded,?)>0",
            new Object[] {filter.toLowerCase(Locale.ROOT)});
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
    return selectedCount();
  }

  void clearSelection() {
    db.execSQL("DELETE FROM selected");
  }

  Cursor selectedRows() {
    return db.rawQuery(
        "SELECT position,COALESCE(image_position,-1),name,mime,uri,dir,flags FROM entries JOIN"
            + " selected USING(id) ORDER BY position",
        null);
  }

  @Override
  public void close() {
    if (owners.decrementAndGet() == 0) {
      synchronized (DirectoryIndex.class) {
        var ref = LIVE.get(key);
        if (ref != null && ref.get() == this) LIVE.remove(key);
      }
      db.close();
      SQLiteDatabase.deleteDatabase(file);
    }
  }
}
