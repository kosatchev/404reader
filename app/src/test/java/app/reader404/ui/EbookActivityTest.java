package app.reader404.ui;

import app.reader404.BookReaderSession;
import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.formats.EbookTest;
import app.reader404.formats.TextCodec;
import app.reader404.library.BookmarkStore;
import app.reader404.library.LibraryStore;
import app.reader404.reader.DocumentKind;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.app.AlertDialog;
import android.net.Uri;
import android.view.View;
import java.io.*;
import java.nio.file.Files;
import java.time.Duration;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 29,
    shadows = {ActivityTest.Workers.class, ChmActivityTest.ScaledWeb.class})
public class EbookActivityTest {
  public org.robolectric.android.controller.ActivityController<MainActivity> controller;
  public MainActivity a;

  @Before
  public void start() {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
  }

  @After
  public void stop() {
    AlertDialog d = ShadowAlertDialog.getLatestAlertDialog();
    if (d != null && d.isShowing()) d.dismiss();
    controller.pause().stop().destroy();
  }

  public void await(java.util.function.BooleanSupplier done) throws Exception {
    long end = System.currentTimeMillis() + 9000;
    while (System.currentTimeMillis() < end) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (done.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("Book operation timed out");
  }

  public BookReaderSession open(String name) throws Exception {
    File target = new File(a.getFilesDir(), name);
    Files.copy(
        EbookTest.fixture(name).toPath(),
        target.toPath(),
        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    a.openUri(Uri.fromFile(target), DocumentKind.mime(name));
    await(() -> a.readerSession instanceof BookReaderSession && a.current.name.equals(name));
    BookReaderSession r = (BookReaderSession) a.readerSession;
    r.intercept(Uri.parse(a.page.getUrl()));
    finish();
    return r;
  }

  public void finish() {
    a.page.getWebViewClient().onPageFinished(a.page, a.page.getUrl());
  }

  @Test
  public void allBookFormatsOpenInReaderWithOriginalSourceAvailable() throws Exception {
    for (String name :
        Arrays.asList(
            "reader3.epub",
            "reader2.epub",
            "reader.fb2",
            "reader.fb2.zip",
            "reader.md",
            "reader.txt")) {
      BookReaderSession r = open(name);
      assertFalse(name, a.standalone);
      assertTrue(name, a.ready);
      assertFalse(a.sourceOpen);
      assertEquals(View.GONE, a.sourceButton.getVisibility());
      assertTrue(r.book.plainText(a.current.chmPath).contains("Москва"));
      r.source.performClick();
      await(() -> a.sourceText != null && !a.sourceText.isEmpty());
      assertEquals(r.book.source(a.current.chmPath), a.sourceText);
      assertTrue(a.code.getSettings().getJavaScriptEnabled());
      a.closeSource();
    }
  }

  @Test
  public void bookResponseHasReaderCssAndBlocksAuthoredScripts() throws Exception {
    BookReaderSession r = open("reader.md");
    var response = r.intercept(Uri.parse(a.page.getUrl()));
    assertEquals(200, response.getStatusCode());
    assertTrue(
        response
            .getResponseHeaders()
            .get("Content-Security-Policy")
            .contains("script-src 'nonce-" + r.book.readerNonce + "'"));
    String html = TextCodec.decode(response.getData().readAllBytes());
    assertTrue(html.contains("data-reader-style"));
    assertTrue(html.contains("data-reader-anchor"));
    assertTrue(html.contains("font-family:serif"));
  }

  @Test
  public void searchResultsNavigateAndStartPageHighlighting() throws Exception {
    BookReaderSession r = open("reader3.epub");
    r.searchDialog();
    r.bookQuery.setText("ORCHID505");
    await(() -> !r.indexing && r.results.size() == 2);
    r.searchResults.performItemClick(null, 0, 0);
    finish();
    assertTrue(a.finding);
    assertEquals("ORCHID505", a.searchInput.getText().toString());
  }

  @Test
  public void footnoteOpensPopupWithoutChangingReadingChapter() throws Exception {
    BookReaderSession r = open("reader3.epub");
    String original = a.current.chmPath;
    var target = r.book.target("глава%201.xhtml#note", original);
    r.open(target, "");
    await(() -> r.toolDialog != null && r.toolDialog.isShowing());
    assertEquals(original, a.current.chmPath);
    assertTrue(r.dismissTransientUI());
  }

  @Test
  public void fontSettingsReloadKeepParagraphPositionAndUpdateStyles() throws Exception {
    BookReaderSession r = open("reader3.epub");
    a.current.bookAnchor = "3";
    a.current.bookOffset = .4f;
    a.current.bookProgress = .25f;
    int token = r.loadToken;
    r.choose(
        R.string.book_font,
        new String[] {"Author", "Sans", "Serif", "Mono"},
        2,
        value -> a.prefs.edit().putInt("book_font", value).apply());
    AlertDialog d = ShadowAlertDialog.getLatestAlertDialog();
    d.getListView().performItemClick(null, 3, 3);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
    assertTrue(r.loadToken > token);
    finish();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(250));
    assertEquals("3", a.current.bookAnchor);
    assertEquals(.4f, a.current.bookOffset, 0);
    assertTrue(r.book.readerCss.contains("font-family:monospace"));
    assertTrue(
        Shadows.shadowOf(a.page).getLastEvaluatedJavascript().contains("data-reader-anchor"));
  }

  @Test
  public void bookmarksKeepChapterParagraphAndReadingProgress() throws Exception {
    BookReaderSession r = open("reader.fb2");
    a.current.bookAnchor = "4";
    a.current.bookOffset = .2f;
    a.current.bookProgress = .6f;
    a.store.places.add(a.current, "Place", "", "text", false, 0, -1);
    var mark = a.store.places.list(a.current).get(0);
    assertEquals("4", mark.ref().bookAnchor);
    assertEquals(.2f, mark.ref().bookOffset, 0);
    assertEquals(.6f, mark.ref().bookProgress, 0);
    r.step(1);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
    finish();
    assertNotEquals(mark.ref().chmPath, a.current.chmPath);
    r.bookmarks();
    AlertDialog d = ShadowAlertDialog.getLatestAlertDialog();
    ((android.widget.ListView) d.findViewById(android.R.id.content).findViewWithTag("navigation-items"))
        .performItemClick(null, 0, 0);
    Shadows.shadowOf(a.page).getLastEvaluatedJavascriptCallback().onReceiveValue(
        org.json.JSONObject.quote("{\"anchor\":\"0\",\"offset\":0,\"ratio\":0,\"text\":\"Text\"}"));
    finish();
    assertEquals(mark.ref().chmPath, a.current.chmPath);
    assertEquals("4", a.current.bookAnchor);
  }

  @Test
  public void libraryStoresBookTitleAuthorAndRetainsExistingDocuments() throws Exception {
    BookReaderSession r = open("reader3.epub");
    DocRef saved = a.store.get(a.current.id());
    assertEquals("EPUB Контроль", saved.title);
    assertEquals("Иван Читатель", saved.author);
    a.store.places.add(a.current, "Place", "", BookmarkStore.kind(a.current), false, 0, -1);
    a.showScreen("bookmarks");
    assertEquals(1, a.store.documents(false).size());
  }

  @Test
  public void reopeningBookRestoresChapterAndParagraph() throws Exception {
    BookReaderSession r = open("reader.fb2");
    r.step(1);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
    finish();
    a.current.bookAnchor = "2";
    a.current.bookOffset = .3f;
    a.savePosition();
    String path = a.current.chmPath;
    a.openUri(Uri.parse(a.current.uri), a.current.mime);
    await(() -> a.readerSession != r && a.readerSession instanceof BookReaderSession);
    finish();
    assertEquals(path, a.current.chmPath);
    assertEquals("2", a.current.bookAnchor);
  }

  @Test
  public void readerChoosesPagedOrContinuousModeWithoutChangingBookFormat() throws Exception {
    BookReaderSession r = open("reader.md");
    a.prefs.edit().putBoolean("book_paged", true).apply();
    r.turn(1);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
    finish();
    assertEquals(r.book.chapters.get(1), a.current.chmPath);
    a.prefs.edit().putBoolean("book_paged", false).apply();
    r.turn(-1);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
    finish();
    assertEquals(r.book.chapters.get(0), a.current.chmPath);
  }

  @Test
  public void versionThreeUpgradeDeletesOldChapterBookmarks() throws Exception {
    a.store.close();
    a.deleteDatabase("library.db");
    try (var old =
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(
            a.getDatabasePath("library.db"), null)) {
      old.execSQL("CREATE TABLE docs(uri TEXT PRIMARY KEY,data TEXT NOT NULL)");
      old.execSQL("CREATE TABLE bookmarks(uri TEXT PRIMARY KEY)");
      old.execSQL("CREATE TABLE history(uri TEXT PRIMARY KEY,time INTEGER NOT NULL)");
      old.execSQL("CREATE TABLE folders(uri TEXT PRIMARY KEY,name TEXT NOT NULL)");
      old.execSQL(
          "CREATE TABLE pdf_bookmarks(uri TEXT NOT NULL,page INTEGER NOT NULL,PRIMARY"
              + " KEY(uri,page))");
      old.execSQL(
          "CREATE TABLE chm_bookmarks(uri TEXT NOT NULL,path TEXT NOT NULL,fragment TEXT NOT"
              + " NULL,title TEXT NOT NULL,x REAL NOT NULL,y REAL NOT NULL,PRIMARY"
              + " KEY(uri,path,fragment))");
      old.execSQL(
          "INSERT INTO chm_bookmarks"
              + " VALUES('content://books/old.chm','/old.htm','part','Old',0,123)");
      old.setVersion(3);
    }
    a.store = new LibraryStore(a);
    var marks = a.store.places.list(new DocRef("content://books/old.chm"));
    assertTrue(marks.isEmpty());
    assertEquals(6, a.store.getReadableDatabase().getVersion());
  }
}
