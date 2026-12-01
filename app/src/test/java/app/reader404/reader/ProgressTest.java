package app.reader404.reader;

import app.reader404.library.BookmarkStore;
import app.reader404.library.LibraryStore;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class ProgressTest {
  public Context context;
  public LibraryStore store;

  @Before
  public void start() {
    context = RuntimeEnvironment.getApplication();
    context.deleteDatabase("library.db");
    store = new LibraryStore(context);
  }

  @After
  public void stop() {
    store.close();
  }

  public DocRef book(String name) {
    DocRef r = new DocRef("file:///" + name);
    r.name = name;
    r.title = "Title";
    r.chmPath = "/one.html";
    r.bookAnchor = "7";
    r.bookOffset = .3f;
    r.bookProgress = .6f;
    r.x = 8;
    r.y = 320;
    r.pdfPage = 5;
    r.pdfZoom = 2;
    r.pageZoomMode = "width2";
    return r;
  }

  @Test
  public void eachChapterSurvivesProcessStyleReopening() {
    DocRef ref = book("book.epub");
    store.save(ref);
    ref.chmPath = "/two.html";
    ref.bookAnchor = "12";
    ref.y = 900;
    store.save(ref);
    store.close();
    store = new LibraryStore(context);
    assertEquals("7", store.chapter(ref, "/one.html").bookAnchor);
    assertEquals(320, store.chapter(ref, "/one.html").y, 0);
    assertEquals("12", store.chapter(ref, "/two.html").bookAnchor);
  }

  @Test
  public void resetOneKeepsOtherProgressHistoryBookmarksAndZoom() {
    DocRef one = book("one.epub"), two = book("two.pdf");
    store.visited(one);
    store.places.add(one, "Place", "", BookmarkStore.kind(one), false, 0, -1);
    store.places.add(one, "Chapter", "", "text", false, 0, -1);
    store.places.addPage(one, 5);
    store.visited(two);
    store.clearProgress(one.id());
    DocRef reset = store.get(one.id());
    assertEquals("", reset.chmPath);
    assertEquals(0, reset.y, 0);
    assertEquals(0, reset.pdfPage);
    assertEquals(2, reset.pdfZoom, 0);
    assertEquals("width2", reset.pageZoomMode);
    assertNull(store.chapter(one, "/one.html"));
    assertTrue(store.places.contains(one));
    assertEquals(2, store.places.list(one).size());
    assertEquals(java.util.List.of(5), store.places.pages(one));
    assertEquals(2, store.documents(true).size());
    assertEquals(320, store.get(two.id()).y, 0);
  }

  @Test
  public void resetAllBooksKeepsPhotoAndVideoPositions() {
    DocRef book = book("reader.chm"), photo = book("photo.jpg"), video = book("clip.mp4");
    video.videoPosition = 7000;
    store.save(book);
    store.save(photo);
    store.save(video);
    store.clearProgress(null);
    assertEquals(0, store.get(book.id()).bookProgress, 0);
    assertEquals(320, store.get(photo.id()).y, 0);
    assertEquals(7000, store.get(video.id()).videoPosition);
  }

  @Test
  public void upgradeFromFourSeedsLastKnownChapter() {
    DocRef ref = book("legacy.epub");
    store.visited(ref);
    store.places.add(ref, "Saved", "", "text", false, 0, -1);
    store.close();
    SQLiteDatabase db =
        SQLiteDatabase.openDatabase(
            context.getDatabasePath("library.db").toString(), null, SQLiteDatabase.OPEN_READWRITE);
    db.execSQL("DROP TABLE chapter_progress");
    db.execSQL("DROP TABLE reading_bookmarks");
    db.setVersion(4);
    db.close();
    store = new LibraryStore(context);
    assertEquals(6, store.getReadableDatabase().getVersion());
    assertEquals("7", store.chapter(ref, "/one.html").bookAnchor);
    assertTrue(store.places.list(ref).isEmpty());
    assertEquals(1, store.documents(true).size());
  }

  @Test
  public void fileRelocationKeepsEveryChapter() {
    DocRef original = book("old.epub");
    store.save(original);
    original.chmPath = "/two.html";
    original.y = 800;
    store.save(original);
    DocRef next = original.copy();
    next.uri = "file:///renamed.epub";
    next.name = "renamed.epub";
    store.relocate(original.uri, next);
    assertNull(store.chapter(original, "/one.html"));
    assertEquals(320, store.chapter(next, "/one.html").y, 0);
    assertEquals(800, store.chapter(next, "/two.html").y, 0);
  }
}
