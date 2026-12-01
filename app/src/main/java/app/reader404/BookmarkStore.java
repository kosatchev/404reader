package app.reader404;

import app.reader404.formats.ComicArchive;
import app.reader404.library.ReadingBookmark;
import app.reader404.media.VideoKinds;
import app.reader404.reader.DocumentKind;
import app.reader404.storage.DocRef;
import app.reader404.storage.NaturalOrder;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;
import org.json.*;

/** Independent location bookmarks, grouped by document. */
public final class BookmarkStore {
  public final LibraryStore library;
  public long revision;

  public BookmarkStore(LibraryStore library) {
    this.library = library;
  }

  public static void create(SQLiteDatabase db) {
    db.execSQL(
        "CREATE TABLE IF NOT EXISTS reading_bookmarks (id TEXT PRIMARY KEY,uri TEXT NOT NULL,data"
            + " TEXT NOT NULL,title TEXT NOT NULL,detail TEXT NOT NULL,kind TEXT NOT NULL,source"
            + " INTEGER NOT NULL,line INTEGER NOT NULL,sequence INTEGER NOT NULL,created INTEGER"
            + " NOT NULL)");
    db.execSQL("CREATE INDEX IF NOT EXISTS reading_bookmarks_document ON reading_bookmarks(uri)");
  }

  public static DocRef decode(String data) {
    try {
      return DocRef.fromJson(new JSONObject(data));
    } catch (JSONException ignored) {
      return null;
    }
  }

  public static String kind(DocRef ref) {
    if (DocumentKind.pdf(ref.name, ref.mime)
        || DocumentKind.djvu(ref.name, ref.mime)
        || ComicArchive.supported(ref.name, ref.mime)) return "page";
    if (VideoKinds.gallery(ref.name, ref.mime)) return "media";
    return "text";
  }

  public static void write(SQLiteDatabase db, ReadingBookmark mark) {
    ContentValues value = new ContentValues();
    value.put("id", mark.id());
    value.put("uri", mark.ref().id());
    value.put("data", mark.ref().json().toString());
    value.put("title", mark.title());
    value.put("detail", mark.detail());
    value.put("kind", mark.kind());
    value.put("source", mark.source() ? 1 : 0);
    value.put("line", mark.line());
    value.put("sequence", mark.sequence());
    value.put("created", mark.created());
    db.insertWithOnConflict("reading_bookmarks", null, value, SQLiteDatabase.CONFLICT_REPLACE);
  }

  public List<ReadingBookmark> list(DocRef document) {
    List<ReadingBookmark> result = new ArrayList<>();
    try (Cursor c =
        library
            .getReadableDatabase()
            .rawQuery(
                "SELECT id,data,title,detail,kind,source,line,sequence,created FROM"
                    + " reading_bookmarks WHERE uri=?",
                new String[] {document.id()})) {
      while (c.moveToNext()) {
        DocRef ref = decode(c.getString(1));
        if (ref == null) continue;
        ref.uri = document.uri;
        ref.tree = document.tree;
        ref.path = document.path;
        ref.name = document.name;
        ref.mime = document.mime;
        ref.title = document.title;
        ref.author = document.author;
        ref.cover = document.cover;
        result.add(
            new ReadingBookmark(
                c.getString(0),
                ref,
                c.getString(2),
                c.getString(3),
                c.getString(4),
                c.getInt(5) != 0,
                c.getInt(6),
                c.getInt(7),
                c.getLong(8)));
      }
    }
    result.sort(BookmarkStore::compare);
    return result;
  }

  public static int compare(ReadingBookmark a, ReadingBookmark b) {
    int compared =
        a.sequence() >= 0 && b.sequence() >= 0
            ? Integer.compare(a.sequence(), b.sequence())
            : NaturalOrder.compare(a.ref().chmPath, b.ref().chmPath);
    if (compared == 0) compared = Integer.compare(a.ref().pdfPage, b.ref().pdfPage);
    if (compared == 0) compared = Boolean.compare(a.source(), b.source());
    if (compared == 0 && a.line() > 0 && b.line() > 0)
      compared = Integer.compare(a.line(), b.line());
    if (compared == 0
        && !a.source()
        && a.ref().bookAnchor.matches("[0-9]+")
        && b.ref().bookAnchor.matches("[0-9]+"))
      compared = NaturalOrder.compare(a.ref().bookAnchor, b.ref().bookAnchor);
    if (compared == 0 && !a.source() && a.ref().bookAnchor.equals(b.ref().bookAnchor))
      compared = Float.compare(a.ref().bookOffset, b.ref().bookOffset);
    if (compared == 0) compared = Float.compare(a.ref().bookProgress, b.ref().bookProgress);
    if (compared == 0)
      compared =
          Float.compare(
              a.source() ? a.ref().codeY : a.ref().y, b.source() ? b.ref().codeY : b.ref().y);
    if (compared == 0) compared = Long.compare(a.ref().videoPosition, b.ref().videoPosition);
    return compared != 0 ? compared : a.id().compareTo(b.id());
  }

  public ReadingBookmark find(DocRef ref, String kind, boolean source, int line) {
    for (ReadingBookmark mark : list(ref)) if (mark.matches(ref, kind, source, line)) return mark;
    return null;
  }

  public ReadingBookmark add(
      DocRef ref,
      String title,
      String detail,
      String kind,
      boolean source,
      int line,
      int sequence) {
    ReadingBookmark existing = find(ref, kind, source, line);
    if (existing != null) return existing;
    if (library.get(ref.id()) == null) library.save(ref);
    ReadingBookmark mark =
        new ReadingBookmark(
            UUID.randomUUID().toString(),
            ref.copy(),
            title,
            detail,
            kind,
            source,
            line,
            sequence,
            System.currentTimeMillis());
    write(library.getWritableDatabase(), mark);
    revision++;
    return mark;
  }

  public ReadingBookmark addPage(DocRef document, int page) {
    DocRef ref = document.copy();
    ref.pdfPage = page;
    ref.pdfOffset = ref.pdfX = 0;
    return add(ref, Integer.toString(page + 1), "", "page", false, 0, page);
  }

  public List<Integer> pages(DocRef ref) {
    List<Integer> pages = new ArrayList<>();
    for (var mark : list(ref)) if (mark.kind().equals("page")) pages.add(mark.ref().pdfPage);
    return pages;
  }

  public void remove(String id) {
    library.getWritableDatabase().delete("reading_bookmarks", "id=?", new String[] {id});
    revision++;
  }

  public void rename(String id, String title) {
    ContentValues value = new ContentValues();
    value.put("title", title);
    library.getWritableDatabase().update("reading_bookmarks", value, "id=?", new String[] {id});
    revision++;
  }

  public void clear(DocRef ref) {
    library.getWritableDatabase().delete("reading_bookmarks", "uri=?", new String[] {ref.id()});
    revision++;
  }

  public int count(DocRef ref) {
    try (Cursor c =
        library
            .getReadableDatabase()
            .rawQuery(
                "SELECT COUNT(*) FROM reading_bookmarks WHERE uri=?", new String[] {ref.id()})) {
      return c.moveToFirst() ? c.getInt(0) : 0;
    }
  }

  public boolean contains(DocRef ref) {
    return count(ref) > 0;
  }
}
