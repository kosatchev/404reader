package app.reader404.ui;

import static org.junit.Assert.*;

import android.graphics.RectF;
import android.net.Uri;
import android.os.Looper;
import android.webkit.WebView;
import app.reader404.MainActivity;
import app.reader404.formats.PdfEngine;
import app.reader404.library.ReadingBookmark;
import java.io.File;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

/** Regression. Real Activity, bookmark capture/storage/navigation and PDF controller. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "en", shadows = ActivityTest.Workers.class)
public class PdfTextBookmarkTest {
  @Rule public final ReaderUiRule readerUi = new ReaderUiRule();
  private org.robolectric.android.controller.ActivityController<MainActivity> controller;
  private MainActivity app;
  private PdfReaderSession pdf;

  public static class Engine extends PdfReaderTest.FakePdf {
    private final int pages;
    Engine(int pages) { this.pages = pages; }
    @Override public List<PdfEngine.PageSize> sizes() {
      return Collections.nCopies(pages, new PdfEngine.PageSize(300, 600));
    }
    @Override public String text(int page) {
      StringBuilder result = new StringBuilder();
      for (int line = 1; line <= 40; line++) result.append("Page ").append(page + 1).append(" line ").append(line).append('\n');
      return result.toString();
    }
    @Override public List<PdfEngine.Link> links(int page) {
      List<PdfEngine.Link> links = new ArrayList<>();
      for (int i = 0; i < 16; i++)
        links.add(new PdfEngine.Link(new RectF(.1f, i / 20f, .8f, (i + 1) / 20f), (page + 1) % pages, null));
      return links;
    }
  }

  @Before public void start() {
    controller = Robolectric.buildActivity(MainActivity.class).setup(); app = controller.get();
  }
  @After public void stop() { controller.pause().stop().destroy(); }
  private boolean until(BooleanSupplier ready, int milliseconds) throws Exception {
    long deadline = System.currentTimeMillis() + milliseconds;
    do {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (ready.getAsBoolean()) return true;
      Thread.sleep(5);
    } while (System.currentTimeMillis() < deadline);
    return false;
  }
  private void await(BooleanSupplier ready) throws Exception { assertTrue("PDF audit did not settle", until(ready, 12000)); }
  private void open(int pages) throws Exception {
    app.pdfFactory = (file, password) -> new Engine(pages);
    File file = new File(app.getFilesDir(), "text-bookmarks.pdf"); Files.writeString(file.toPath(), "%PDF-1.7 fixture");
    app.openUri(Uri.fromFile(file), "application/pdf");
    await(() -> app.ready && app.readerSession instanceof PdfReaderSession);
    pdf = (PdfReaderSession) app.readerSession; pdf.canvas.resize(360, 640);
  }
  private void finishSource() throws Exception {
    await(() -> app.code != null);
    var source = app.code;
    source.getWebViewClient().shouldInterceptRequest(source, ActivityTest.sourceRequest(SourceViewClient.DOCUMENT_URL));
    source.getWebViewClient().onPageFinished(source, SourceViewClient.DOCUMENT_URL);
    await(() -> app.sourceReady);
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250));
  }
  private String capture(int line) throws Exception {
    return JSONObject.quote(new JSONObject().put("line", line).put("text", "A saved text line").toString());
  }
  private ReadingBookmark bookmark() throws Exception {
    app.toggleSource(); finishSource();
    app.bookmarks.add(null);
    String script = Shadows.shadowOf(app.code).getLastEvaluatedJavascript();
    assertTrue("Complete the real bookmark capture callback", script.contains("p.line"));
    Shadows.shadowOf(app.code).getLastEvaluatedJavascriptCallback().onReceiveValue(capture(5));
    await(() -> !app.store.places.list(app.current).isEmpty());
    var mark = app.store.places.list(app.current).get(0);
    assertTrue(mark.source()); assertEquals(5, mark.line()); assertEquals(0, mark.ref().pdfPage);
    return mark;
  }

  @Test public void aTextBookmarkOnTheSamePdfPageMustReopenTheClosedInspector() throws Exception {
    open(4); var mark = bookmark();
    app.closeSource(); assertNull(app.code);
    app.bookmarks.open(mark);
    boolean created = until(() -> app.code != null, 3000);
    System.out.println("CLOSED_PDF_TEXT_BOOKMARK sourceOpen=" + app.sourceOpen + " sourceReady=" + app.sourceReady
        + " codeCreated=" + created + " pending=" + (app.bookmarks.pendingSource != null));
    assertTrue("Opening a saved text line must recreate the closed PDF text panel on the same page", created);
    finishSource();
    assertNull(app.bookmarks.pendingSource);
    assertTrue(Shadows.shadowOf(app.code).getLastEvaluatedJavascript().contains("[4]"));
  }

  @Test public void aTextBookmarkOnTheSamePdfPageMustScrollTheExistingInspector() throws Exception {
    open(4); var mark = bookmark();
    var source = app.code; source.scrollTo(0, 320);
    app.bookmarks.open(mark);
    assertTrue(Shadows.shadowOf(source).getLastEvaluatedJavascript().contains("p.line"));
    Shadows.shadowOf(source).getLastEvaluatedJavascriptCallback().onReceiveValue(capture(20));
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250));
    assertSame(source, app.code);
    System.out.println("OPEN_PDF_TEXT_BOOKMARK pending=" + (app.bookmarks.pendingSource != null)
        + " lastScript=" + Shadows.shadowOf(source).getLastEvaluatedJavascript());
    assertNull("An already loaded text panel must consume and navigate to the selected line", app.bookmarks.pendingSource);
    assertTrue(Shadows.shadowOf(source).getLastEvaluatedJavascript().contains("[4]"));
  }

  @Test public void returningToABookmarkFromAnotherTextPageReopensAndNavigatesNormally() throws Exception {
    open(4); var mark = bookmark();
    var first = app.code;
    pdf.go(1, false);
    await(() -> app.code != null && app.code != first);
    finishSource();
    assertTrue(app.sourceText.contains("Page 2 line 1"));
    app.closeSource(); app.bookmarks.open(mark);
    finishSource();
    assertTrue(app.sourceText.contains("Page 1 line 1"));
    assertNull(app.bookmarks.pendingSource);
    assertTrue(Shadows.shadowOf(app.code).getLastEvaluatedJavascript().contains("[4]"));
  }

  private void drainPdf() throws Exception {
    pdf.worker.submit(() -> {}).get(12, TimeUnit.SECONDS);
    Shadows.shadowOf(Looper.getMainLooper()).idle();
  }
  private long retainedVisited(int pages) { return java.util.stream.IntStream.range(0, pages).filter(pdf.links::containsKey).count(); }
  @Test public void pageLinksMustNotAccumulateForEveryPagePreviouslyVisited() throws Exception {
    open(256);
    for (int page = 0; page < 256; page++) {
      pdf.go(page, false); pdf.loadLinks(page);
      if ((page + 1) % 32 == 0) {
        drainPdf();
        if (page == 63) System.out.println("PDF_LINK_CACHE visited=64 retained=" + retainedVisited(64));
      }
    }
    drainPdf();
    int links = pdf.links.values().stream().mapToInt(List::size).sum();
    long retained = retainedVisited(256);
    System.out.println("PDF_LINK_CACHE visited=256 retained=" + retained + " linkReferences=" + links
        + " currentPage=" + pdf.canvas.currentPage());
    assertTrue("Link metadata from distant visited pages must be evicted instead of accumulating for the whole document", retained < 256);
    assertTrue(retained <= 32);
    assertTrue(pdf.links.containsKey(255));
  }
}
