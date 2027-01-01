package app.reader404.ui;

import app.reader404.library.ReadingBookmark;
import app.reader404.storage.DocRef;
import android.net.Uri;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import org.json.JSONObject;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=29, shadows={ActivityTest.Workers.class, ChmActivityTest.ScaledWeb.class})
public class WebBookmarkTest {
  private final ActivityTest fixture = new ActivityTest();
  @Rule public final ReaderUiRule ui = fixture.readerUi;
  @Before public void start() { fixture.start(); }
  @After public void stop() { fixture.stop(); }

  private WebReaderSession open(boolean overview) throws Exception {
    var a = fixture.a;
    a.prefs.edit().putBoolean("book_paged", false).putBoolean("book_scroll", false).apply();
    File file = new File(a.getFilesDir(), "bookmark.html");
    Files.write(file.toPath(), "<!doctype html><p>Bookmark test</p>".getBytes(StandardCharsets.UTF_8));
    a.openUri(Uri.fromFile(file), "text/html");
    fixture.await(() -> a.page != null && a.readerSession instanceof WebReaderSession);
    a.page.getWebViewClient().onPageFinished(a.page, a.page.getUrl());
    WebReaderSession session = (WebReaderSession)a.readerSession;
    if (overview) ReflectionHelpers.callInstanceMethod(session.getTextPages(), "accept",
        ReflectionHelpers.ClassParameter.from(String.class,
          "{\"page\":3,\"count\":12,\"overview\":true,\"columns\":3}"));
    return session;
  }

  @Test public void savingUsesTheScaleReportedByTheCurrentPage() throws Exception {
    WebReaderSession session = open(false);
    var view = fixture.a.page;
    view.getWebViewClient().onScaleChanged(view, 1f, 2.5f);
    view.scrollTo(30, 750);
    DocRef saved = fixture.a.current.copy();
    session.savePosition(saved);
    assertEquals(12f, saved.x, 0f);
    assertEquals(300f, saved.y, 0f);
  }

  private ReadingBookmark mark() {
    DocRef ref = fixture.a.current.copy(); ref.x = 0f; ref.y = 1200f;
    return new ReadingBookmark("test", ref, "Place", "", "text", false, 0, 0, 0);
  }

  private String navigationCommand(String name, int y) throws Exception {
    String command = Shadows.shadowOf(fixture.a.page).getLastEvaluatedJavascript();
    assertTrue(command.indexOf("cancelThumbnails()") >= 0);
    assertTrue(command.indexOf("cancelThumbnails()") < command.indexOf("window.scrollTo("));
    // The DOM verifier executes the actual native command against the shipped scripts.
    System.out.println("WEB_HOST_CASE=" + new JSONObject().put("type", "navigation")
        .put("name", name).put("command", command).put("y", y));
    return command;
  }

  @Test public void continuousBookmarkClosesThumbnailsBeforeScrolling() throws Exception {
    WebReaderSession session = open(true);
    assertTrue(session.openBookmark(mark()));
    navigationCommand("continuous-bookmark", 1200);
  }

  @Test public void continuousDocumentStartClosesThumbnailsBeforeScrolling() throws Exception {
    WebReaderSession session = open(true);
    session.sections().get(0).open().run();
    navigationCommand("continuous-document-start", 0);
  }

  @Test public void disabledJavascriptBookmarkKeepsNativeScrolling() throws Exception {
    WebReaderSession session = open(false);
    fixture.a.page.getSettings().setJavaScriptEnabled(false);
    fixture.a.page.evaluateJavascript("/* unchanged */", null);
    assertTrue(session.openBookmark(mark()));
    assertEquals(1200, fixture.a.page.getScrollY());
    assertEquals("/* unchanged */", Shadows.shadowOf(fixture.a.page).getLastEvaluatedJavascript());
  }

  @Test public void bookmarkDoesNotDependOnTheLastOverviewNotification() throws Exception {
    WebReaderSession session = open(false);
    assertFalse(session.getTextPages().getOverview());
    assertTrue(session.openBookmark(mark()));
    navigationCommand("continuous-bookmark-stale-notification", 1200);
  }

  @Test public void pagedBookmarkKeepsLogicalPositionRestoration() throws Exception {
    WebReaderSession session = open(true);
    fixture.a.prefs.edit().putBoolean("book_paged", true).apply();
    ReadingBookmark mark = mark(); mark.ref().bookAnchor = "12"; mark.ref().bookOffset = .2f;
    assertTrue(session.openBookmark(mark));
    String command = Shadows.shadowOf(fixture.a.page).getLastEvaluatedJavascript();
    assertTrue(command.startsWith("ReaderPages.cancelThumbnails();"));
    assertTrue(command.contains("\"anchor\":\"12\""));
  }
}
