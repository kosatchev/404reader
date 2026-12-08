package app.reader404.ui;

import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.formats.EbookTest;
import app.reader404.formats.TextCodec;
import app.reader404.library.BookmarkStore;
import app.reader404.library.LibraryBookmark;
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
  @org.junit.Rule public final ReaderUiRule readerUi = new ReaderUiRule();

  public org.robolectric.android.controller.ActivityController<MainActivity> controller;
  public MainActivity a;

  @Before
  public void start() {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
  }

  @After
  public void stop() {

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
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
    readerUi.awaitChapter((BookReaderSession) a.readerSession);
    a.page.getWebViewClient().onPageFinished(a.page, a.page.getUrl());
  }

  public DocRef committed(String id) {
    readerUi.libraryBarrier(a);
    return a.store.get(id);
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
      assertFalse(a.getWorkspace().getValue().getSourceVisible());
      assertTrue(r.book.plainText(a.current.chmPath).contains("Москва"));
      a.toggleSource();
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
    r.getSearchModel().configure(app.reader404.reader.BookSearchFixture.source(r.book));
    r.searchQuery("ORCHID505");
    await(() -> !r.getIndexing() && r.getResults().size() == 2);
    r.openSearchResult(r.getResults().get(0));
    finish();
    assertTrue(a.finding);
    assertEquals("ORCHID505", a.query);
  }

  @Test
  public void footnoteOpensPopupWithoutChangingReadingChapter() throws Exception {
    BookReaderSession r = open("reader3.epub");
    String original = a.current.chmPath;
    var target = r.book.target("глава%201.xhtml#note", original);
    r.open(target, "");
    await(() -> r.getDialog() instanceof BookDialog.Text);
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
    ViewerSettingsUi.INSTANCE.typographyOption(a, 0);
    readerUi.choose(a.s(R.string.book_mono));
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
    await(() -> a.bookmarks.dialog != null && a.bookmarks.dialog.getData().row(0) != null);
    LibraryBookmark selected = a.bookmarks.dialog.getData().row(0);
    a.bookmarks.dismissDialog();
    a.bookmarks.open(selected.restore());
    Shadows.shadowOf(a.page)
        .getLastEvaluatedJavascriptCallback()
        .onReceiveValue(
            org.json.JSONObject.quote(
                "{\"anchor\":\"0\",\"offset\":0,\"ratio\":0,\"text\":\"Text\"}"));
    finish();
    assertEquals(mark.ref().chmPath, a.current.chmPath);
    assertEquals("4", a.current.bookAnchor);
  }

  @Test
  public void libraryStoresBookTitleAuthorAndRetainsExistingDocuments() throws Exception {
    BookReaderSession r = open("reader3.epub");
    DocRef saved = committed(a.current.id());
    assertEquals("EPUB Контроль", saved.title);
    assertEquals("Иван Читатель", saved.author);
    a.store.places.add(a.current, "Place", "", BookmarkStore.kind(a.current), false, 0, -1);
    a.showScreen("bookmarks");
    assertEquals(1, a.store.documents(false).size());
  }

  @Test
  public void chapterLookupFinishesWhenAnotherLibraryScreenIsOpen() throws Exception {
    a.prefs.edit().putBoolean("book_scroll", false).putBoolean("book_paged", false).apply();
    BookReaderSession r = open("reader3.epub");
    String target = r.book.chapters.get(1);
    r.open(new app.reader404.formats.BookContent.Target(target, ""), "");
    assertTrue(r.chapterPending);
    a.showScreen("folders");
    await(() -> !r.chapterPending);
    assertEquals("folders", a.screen);
    assertEquals(target, a.current.chmPath);
    assertSame(r, a.readerSession);
    a.showScreen("home");
    finish();
    assertTrue(a.ready);
    assertFalse(a.getLoading());
    assertEquals(target, a.current.chmPath);
  }

  @Test
  public void pendingChapterLookupDoesNotReplaceANewlyOpenedBook() throws Exception {
    a.prefs.edit().putBoolean("book_scroll", false).putBoolean("book_paged", false).apply();
    BookReaderSession previous = open("reader3.epub");
    previous.open(new app.reader404.formats.BookContent.Target(previous.book.chapters.get(1), ""), "");
    a.showScreen("folders");
    BookReaderSession replacement = open("reader.fb2");
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
    assertSame(replacement, a.readerSession);
    assertNotSame(previous, replacement);
    assertEquals("reader.fb2", a.current.name);
    assertTrue(previous.closed);
    assertTrue(a.ready);
    assertFalse(a.getLoading());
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
}
