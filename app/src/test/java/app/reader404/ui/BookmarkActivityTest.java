package app.reader404.ui;

import app.reader404.BookReaderSession;
import app.reader404.MainActivity;
import app.reader404.PdfReaderSession;
import app.reader404.R;
import app.reader404.SourceViewClient;
import app.reader404.formats.EbookTest;
import app.reader404.library.ReadingBookmark;

import static org.junit.Assert.*;

import android.app.*;
import android.net.Uri;
import android.os.Looper;
import android.view.*;
import android.webkit.WebView;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 29,
    shadows = {ActivityTest.Workers.class, ChmActivityTest.ScaledWeb.class})
public class BookmarkActivityTest {
  public org.robolectric.android.controller.ActivityController<MainActivity> lifecycle;
  public MainActivity app;
  public BookReaderSession reader;

  @Before
  public void setup() throws Exception {
    lifecycle = Robolectric.buildActivity(MainActivity.class).setup();
    app = lifecycle.get();
    File file = new File(app.getFilesDir(), "reader.fb2");
    Files.copy(
        EbookTest.fixture("reader.fb2").toPath(),
        file.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    app.openUri(Uri.fromFile(file), "application/x-fictionbook+xml");
    await(() -> app.readerSession instanceof BookReaderSession);
    reader = (BookReaderSession) app.readerSession;
    finish();
  }

  @After
  public void close() {
    lifecycle.pause().stop().destroy();
  }

  public void await(java.util.function.BooleanSupplier done) throws Exception {
    long end = System.currentTimeMillis() + 9000;
    while (System.currentTimeMillis() < end) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (done.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("Timed out");
  }

  public void finish() {
    reader.view.getWebViewClient().onPageFinished(reader.view, reader.view.getUrl());
  }

  public void captured(String anchor, double progress, String text) throws Exception {
    Shadows.shadowOf(app.page)
        .getLastEvaluatedJavascriptCallback()
        .onReceiveValue(
            JSONObject.quote(
                new JSONObject()
                    .put("anchor", anchor)
                    .put("offset", 0)
                    .put("ratio", progress)
                    .put("text", text)
                    .put("line", 0)
                    .toString()));
  }

  public ReadingBookmark save(String anchor, float y, double progress) throws Exception {
    app.page.scrollTo(0, (int) y);
    app.bookmarks.add(null);
    captured(anchor, progress, "Paragraph " + anchor);
    return app.store.places.list(app.current).stream()
        .filter(m -> m.ref().bookAnchor.equals(anchor))
        .findFirst()
        .orElseThrow();
  }

  public ListView items() {
    return app.bookmarks
        .dialog
        .findViewById(android.R.id.content)
        .findViewWithTag("navigation-items");
  }

  @Test
  public void menuAddsActualParagraphsIncludingSeveralInTheSameChapter() throws Exception {
    save("3", 140, .1);
    save("19", 1300, .8);
    assertEquals(2, app.store.places.count(app.current));
    assertEquals("3", app.store.places.list(app.current).get(0).ref().bookAnchor);
    assertEquals(140, app.store.places.list(app.current).get(0).ref().y, 0);
    app.menu(app.header);
    var menu = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu().getMenu();
    assertFalse(menu.findItem(2).isCheckable());
    assertEquals(app.s(R.string.add_reading_bookmark), menu.findItem(2).getTitle());
  }

  @Test
  public void chaptersDialogHasTwoTabsAndSelectionChangesTheNavigationMode() throws Exception {
    save("3", 140, .1);
    reader.chapter.performClick();
    var root = app.bookmarks.dialog.findViewById(android.R.id.content);
    Button chapters = root.findViewWithTag("navigation-chapters-tab");
    Button marks = root.findViewWithTag("navigation-bookmarks-tab");
    assertFalse(app.bookmarks.mode());
    assertFalse(items().getAdapter().isEmpty());
    marks.performClick();
    assertTrue(app.bookmarks.mode());
    assertEquals(1, items().getAdapter().getCount());
    assertEquals("navigation-bookmarks", reader.chapter.getTag());
    assertNotNull(reader.chapter.getCompoundDrawablesRelative()[0]);
    chapters.performClick();
    assertFalse(app.bookmarks.mode());
    assertEquals("navigation-chapters", reader.chapter.getTag());
  }

  @Test
  public void arrowsAndSwipesMoveBetweenBookmarksRatherThanChapters() throws Exception {
    var first = save("3", 140, .1);
    var second = save("19", 1300, .8);
    app.bookmarks.mode(true);
    app.bookmarks.restore(first);
    finish();
    reader.next.performClick();
    captured("3", .1, "First");
    assertEquals(second.ref().chmPath, app.current.chmPath);
    assertEquals("19", app.current.bookAnchor);
    finish();
    float density = app.getResources().getDisplayMetrics().density;
    long time = android.os.SystemClock.uptimeMillis();
    MotionEvent down =
        MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, 60 * density, 100 * density, 0);
    reader.swipes.touch(down);
    down.recycle();
    Shadows.shadowOf(app.page).getLastEvaluatedJavascriptCallback().onReceiveValue("false");
    MotionEvent up =
        MotionEvent.obtain(
            time, time + 180, MotionEvent.ACTION_UP, 240 * density, 100 * density, 0);
    reader.swipes.touch(up);
    up.recycle();
    captured("19", .8, "Second");
    assertEquals("3", app.current.bookAnchor);
    assertEquals(first.ref().chmPath, app.current.chmPath);
  }

  @Test
  public void bookmarkFoldersOpenTheExactStoredPositionAfterProgressMoves() throws Exception {
    var mark = save("3", 140, .1);
    app.current.bookAnchor = "25";
    app.page.scrollTo(0, 1900);
    app.savePosition();
    app.showScreen("bookmarks");
    ListView books = app.body.findViewWithTag("bookmark-books");
    assertEquals(1, books.getAdapter().getCount());
    books.performItemClick(null, 0, 0);
    ListView places = app.body.findViewWithTag("bookmark-places");
    assertEquals(1, places.getAdapter().getCount());
    places.performItemClick(null, 0, 0);
    finish();
    assertEquals("home", app.screen);
    assertEquals(mark.ref().bookAnchor, app.current.bookAnchor);
    assertEquals(140, app.current.y, 0);
  }

  @Test
  public void backFromAStoredBookFolderReturnsToTheBookmarkRoot() throws Exception {
    save("3", 140, .1);
    app.showScreen("bookmarks");
    ((ListView) app.body.findViewWithTag("bookmark-books")).performItemClick(null, 0, 0);
    assertFalse(app.bookmarkLibrary.document.isEmpty());
    app.onBackPressed();
    assertEquals("bookmarks", app.screen);
    assertEquals("", app.bookmarkLibrary.document);
    assertNotNull(app.body.findViewWithTag("bookmark-books"));
  }

  @Test
  public void emptyBookmarkTabStaysUsableAndDoesNotTurnPages() {
    app.bookmarks.show(true);
    assertTrue(app.bookmarks.mode());
    assertEquals(0, items().getAdapter().getCount());
    assertFalse(reader.previous.isEnabled());
    assertFalse(reader.next.isEnabled());
  }

  @Test
  public void deletingAPlaceUpdatesTheBookFolderAndKeepsTheFileAndHistory() throws Exception {
    var mark = save("3", 140, .1);
    app.store.places.remove(mark.id());
    app.bookmarks.changed();
    app.showScreen("bookmarks");
    assertEquals(
        0, ((ListView) app.body.findViewWithTag("bookmark-books")).getAdapter().getCount());
    assertNotNull(app.store.get(app.current.id()));
    assertFalse(app.store.documents(true).isEmpty());
  }

  @Test
  public void pdfArrowsAndCanvasGesturesShareBookmarkNavigation() throws Exception {
    app.pdfFactory = (file, password) -> new PdfReaderTest.FakePdf();
    File file = new File(app.getFilesDir(), "marks.pdf");
    Files.writeString(file.toPath(), "%PDF-1.7 fixture");
    app.openUri(Uri.fromFile(file), "application/pdf");
    await(() -> app.ready && app.readerSession instanceof PdfReaderSession);
    PdfReaderSession pdf = (PdfReaderSession) app.readerSession;
    pdf.root.measure(
        View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY));
    pdf.root.layout(0, 0, 390, 844);
    app.store.places.addPage(app.current, 0);
    app.store.places.addPage(app.current, 2);
    app.bookmarks.mode(true);
    pdf.turn(1);
    assertEquals(2, pdf.canvas.currentPage());
    pdf.canvas.turn(-1);
    assertEquals(0, pdf.canvas.currentPage());
    pdf.pageButton.performClick();
    assertEquals(2, items().getAdapter().getCount());
    assertEquals("navigation-bookmarks", pdf.pageButton.getTag());
  }

  @Test
  public void sourceBookmarksRestoreLogicalLinesWithoutReloadingTheDocument() throws Exception {
    File file = new File(app.getFilesDir(), "marks.json");
    Files.writeString(file.toPath(), "[\n" + "404,\n".repeat(30) + "404\n]");
    app.openUri(Uri.fromFile(file), "application/json");
    await(() -> app.standalone && app.code != null);
    WebView code = app.code;
    code.getWebViewClient()
        .shouldInterceptRequest(
            code, MarkdownActivityTest.request(SourceViewClient.DOCUMENT_URL, true));
    code.getWebViewClient().onPageFinished(code, code.getUrl());
    assertTrue(app.sourceReady);
    code.scrollTo(0, 200);
    app.bookmarks.add(null);
    Shadows.shadowOf(code)
        .getLastEvaluatedJavascriptCallback()
        .onReceiveValue(
            JSONObject.quote(
                new JSONObject()
                    .put("anchor", "")
                    .put("offset", 0)
                    .put("ratio", .3)
                    .put("line", 11)
                    .put("text", "value")
                    .toString()));
    ReadingBookmark mark = app.store.places.list(app.current).get(0);
    assertTrue(mark.source());
    assertEquals(11, mark.line());
    app.bookmarks.show(true);
    assertEquals(1, items().getAdapter().getCount());
    app.bookmarks.dialog.dismiss();
    app.bookmarks.restore(mark);
    assertSame(code, app.code);
    assertTrue(Shadows.shadowOf(code).getLastEvaluatedJavascript().contains("[10]"));
  }

  @Test
  public void sourceBookmarkInAnotherBookReopensItsChapterAndSourcePanel() throws Exception {
    File original = new File(app.getFilesDir(), "reader.md");
    Files.copy(
        EbookTest.fixture("reader.md").toPath(),
        original.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    app.openUri(Uri.fromFile(original), "text/markdown");
    await(
        () ->
            app.readerSession instanceof BookReaderSession && app.current.name.equals("reader.md"));
    reader = (BookReaderSession) app.readerSession;
    finish();
    app.toggleSource();
    await(() -> app.code != null);
    WebView source = app.code;
    source
        .getWebViewClient()
        .shouldInterceptRequest(
            source, MarkdownActivityTest.request(SourceViewClient.DOCUMENT_URL, true));
    source.getWebViewClient().onPageFinished(source, source.getUrl());
    app.bookmarks.add(null);
    Shadows.shadowOf(source)
        .getLastEvaluatedJavascriptCallback()
        .onReceiveValue(
            JSONObject.quote(new JSONObject().put("line", 5).put("text", "Markup").toString()));
    ReadingBookmark mark = app.store.places.list(app.current).get(0);
    app.closeSource();
    File other = new File(app.getFilesDir(), "reader.fb2");
    Files.copy(
        EbookTest.fixture("reader.fb2").toPath(),
        other.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    app.openUri(Uri.fromFile(other), "application/x-fictionbook+xml");
    await(
        () ->
            app.readerSession instanceof BookReaderSession
                && app.current.name.equals("reader.fb2"));
    reader = (BookReaderSession) app.readerSession;
    finish();
    app.bookmarks.restore(mark);
    await(
        () ->
            app.readerSession instanceof BookReaderSession
                && app.current.id().equals(mark.ref().id()));
    reader = (BookReaderSession) app.readerSession;
    finish();
    await(() -> app.code != null && app.code != source);
    WebView restored = app.code;
    restored
        .getWebViewClient()
        .shouldInterceptRequest(
            restored, MarkdownActivityTest.request(SourceViewClient.DOCUMENT_URL, true));
    restored.getWebViewClient().onPageFinished(restored, restored.getUrl());
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(250));
    assertTrue(app.sourceOpen);
    assertTrue(app.expanded);
    assertEquals(mark.ref().chmPath, app.current.chmPath);
    assertTrue(Shadows.shadowOf(restored).getLastEvaluatedJavascript().contains("[4]"));
  }
}
