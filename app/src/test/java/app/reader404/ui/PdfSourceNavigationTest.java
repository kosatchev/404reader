package app.reader404.ui;

import static org.junit.Assert.*;
import android.net.Uri;
import android.os.Looper;
import app.reader404.MainActivity;
import app.reader404.library.ReadingBookmark;
import java.io.File;
import java.nio.file.Files;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "en", shadows = {ActivityTest.Workers.class, ChmActivityTest.ScaledWeb.class})
public class PdfSourceNavigationTest {
  @Rule public final ReaderUiRule readerUi = new ReaderUiRule();
  private org.robolectric.android.controller.ActivityController<MainActivity> controller;
  private MainActivity app;
  private PdfReaderSession pdf;
  private CountDownLatch release;
  public static class Engine extends PdfReaderTest.FakePdf {
    @Override public String text(int page) {
      StringBuilder result = new StringBuilder();
      for (int line = 1; line <= 40; line++) result.append("Page ").append(page + 1).append(" line ").append(line).append('\n');
      return result.toString();
    }
  }
  @Before public void start() throws Exception {
    controller = Robolectric.buildActivity(MainActivity.class).setup(); app = controller.get();
    app.pdfFactory = (file, password) -> new Engine();
    File file = new File(app.getFilesDir(), "navigation-callbacks.pdf"); Files.writeString(file.toPath(), "%PDF-1.7 fixture");
    app.openUri(Uri.fromFile(file), "application/pdf");
    await(() -> app.ready && app.readerSession instanceof PdfReaderSession);
    pdf = (PdfReaderSession) app.readerSession; pdf.canvas.resize(360, 640);
  }
  @After public void stop() {
    if (release != null) release.countDown(); controller.pause().stop().destroy();
  }
  private void await(BooleanSupplier ready) throws Exception {
    long until = System.currentTimeMillis() + 12000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(Looper.getMainLooper()).idle(); if (ready.getAsBoolean()) return; Thread.sleep(5);
    }
    fail("PDF callback scenario did not settle");
  }
  private ReadingBookmark bookmark(boolean source) {
    var ref = app.current.copy(); ref.pdfPage = 0; ref.codeY = 100;
    return app.store.places.add(ref, "Saved line on page one", "Page 1", source ? "code" : "page", source, source ? 5 : 0, 0);
  }
  private void finishSource() throws Exception {
    await(() -> app.code != null); var code = app.code;
    code.getWebViewClient().shouldInterceptRequest(code, ActivityTest.sourceRequest(SourceViewClient.DOCUMENT_URL));
    code.getWebViewClient().onPageFinished(code, SourceViewClient.DOCUMENT_URL);
    assertTrue(app.sourceReady);
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250));
  }
  private void backToThirdPage() {
    assertTrue("The upper Back arrow must be available", app.canMoveInDocument(-1));
    app.moveInDocument(-1); assertEquals(2, pdf.canvas.currentPage());
  }
  @Test public void leavingTheBookmarkedPdfPageMustNotApplyItsPendingSourceLineToAnotherPage() throws Exception {
    ReadingBookmark mark = bookmark(true); pdf.go(2); assertEquals(2, pdf.canvas.currentPage());
    CountDownLatch entered = new CountDownLatch(1); release = new CountDownLatch(1);
    pdf.worker.execute(() -> {
      entered.countDown();
      try { if (!release.await(15, TimeUnit.SECONDS)) throw new AssertionError("Worker gate timed out"); }
      catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    app.bookmarks.open(mark); assertEquals(0, pdf.canvas.currentPage());
    assertNotNull(app.bookmarks.pendingSource); assertTrue(app.sourceOpen);
    backToThirdPage(); release.countDown(); finishSource();
    assertTrue(app.sourceText.contains("Page 3 line 1"));
    String script = Shadows.shadowOf(app.code).getLastEvaluatedJavascript();
    System.out.println("PDF_STALE_SOURCE_LINE savedPage=" + mark.ref().pdfPage + " currentPage="
        + pdf.canvas.currentPage() + " text=" + app.sourceText.substring(0, 13) + " script=" + script);
    assertFalse("Leaving the saved page must retire its pending source-line jump", script.contains(BookmarkController.lineScript(5)));
  }
  @Test public void remainingOnTheBookmarkedPageStillRestoresTheSavedLine() throws Exception {
    ReadingBookmark mark = bookmark(true); pdf.go(2); app.bookmarks.open(mark); finishSource();
    assertEquals(0, pdf.canvas.currentPage()); assertTrue(app.sourceText.contains("Page 1 line 1"));
    assertNull(app.bookmarks.pendingSource);
    assertTrue(Shadows.shadowOf(app.code).getLastEvaluatedJavascript().contains(BookmarkController.lineScript(5)));
  }
  @Test public void ordinaryPageBookmarksKeepTheUpperNavigationHistory() throws Exception {
    ReadingBookmark mark = bookmark(false); pdf.go(2); app.bookmarks.open(mark);
    assertEquals(0, pdf.canvas.currentPage()); backToThirdPage();
    assertFalse(app.sourceOpen); assertNull(app.bookmarks.pendingSource);
  }

  @Test public void closingTheInspectorRetiresItsPendingBookmarkJump() throws Exception {
    ReadingBookmark mark = bookmark(true); pdf.go(2);
    CountDownLatch entered = new CountDownLatch(1); release = new CountDownLatch(1);
    pdf.worker.execute(() -> {
      entered.countDown();
      try { assertTrue(release.await(10, TimeUnit.SECONDS)); }
      catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    app.bookmarks.open(mark); assertNotNull(app.bookmarks.pendingSource);
    app.closeSource(); assertNull(app.bookmarks.pendingSource);
    release.countDown(); pdf.worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250));
    assertFalse(app.sourceOpen); assertNull(app.code);
    app.toggleSource(); finishSource();
    assertFalse(Shadows.shadowOf(app.code).getLastEvaluatedJavascript().contains(BookmarkController.lineScript(5)));
  }
}
