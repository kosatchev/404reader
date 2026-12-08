package app.reader404.ui;

import static org.junit.Assert.*;

import android.net.Uri;
import android.os.Looper;
import app.reader404.MainActivity;
import app.reader404.reader.DocumentKind;
import app.reader404.storage.DocRef;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import org.jsoup.Jsoup;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

/** Regression: production links and direct opens against the same real local files. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, qualifiers = "en", shadows = {ActivityTest.Workers.class, ChmActivityTest.ScaledWeb.class})
public class LinkedDocumentTest {
  @Rule public final ReaderUiRule readerUi = new ReaderUiRule();
  private org.robolectric.android.controller.ActivityController<MainActivity> controller;
  private MainActivity app;
  private File folder;
  private boolean pdfOpenedOnMain;
  private java.util.concurrent.CountDownLatch releaseLink;

  @Before public void start() throws Exception {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    app = controller.get();
    app.pdfFactory = (file, password) -> {
      pdfOpenedOnMain = Looper.myLooper() == Looper.getMainLooper();
      return new PdfReaderTest.FakePdf();
    };
    folder = new File(app.getFilesDir(), "linked-documents");
    assertTrue(folder.mkdirs() || folder.isDirectory());
    Files.writeString(new File(folder, "index.md").toPath(),
        "# Reading list\n\n[PDF](manual.pdf)\n\n[Comic](sample.cbz)\n\n[Next](next.md#second)\n");
    Files.writeString(new File(folder, "next.md").toPath(), "# Second\n\nA second document.\n");
    Files.copy(Path.of("../testdata/pdf/reader.pdf"), new File(folder, "manual.pdf").toPath());
    Files.copy(Path.of("../testdata/comics/reader.cbz"), new File(folder, "sample.cbz").toPath());
  }

  @After public void stop() {
    if (releaseLink != null) releaseLink.countDown();
    controller.pause().stop().destroy();
  }

  private void await(BooleanSupplier done) throws Exception {
    long deadline = System.currentTimeMillis() + 15000;
    while (System.currentTimeMillis() < deadline) {
      Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20));
      if (done.getAsBoolean()) return;
      Thread.sleep(5);
    }
    fail("Linked document operation did not settle");
  }

  private BookReaderSession markdown() throws Exception {
    DocRef ref = new DocRef(Uri.fromFile(new File(folder, "index.md")).toString());
    ref.name = "index.md";
    ref.mime = "text/markdown";
    ref.tree = Uri.fromFile(folder).toString();
    ref.path = ref.name;
    app.open(ref, true, true, false);
    await(() -> app.readerSession instanceof BookReaderSession && app.page != null);
    BookReaderSession session = (BookReaderSession) app.readerSession;
    session.intercept(Uri.parse(app.page.getUrl())).getData().close();
    app.page.getWebViewClient().onPageFinished(app.page, app.page.getUrl());
    assertTrue(app.ready);
    return session;
  }

  private void click(BookReaderSession session, String caption) throws Exception {
    String before = app.current.chmPath;
    String href = Jsoup.parse(session.book.renderedHtml(app.current.chmPath))
        .select("a").stream().filter(a -> caption.equals(a.text())).findFirst().orElseThrow().attr("href");
    assertTrue("An actual rendered link must be handled", app.page.getWebViewClient()
        .shouldOverrideUrlLoading(app.page, ActivityTest.sourceRequest(href)));
    await(() -> app.readerSession != session || session.closed ||
        !session.chapterPending && !before.equals(app.current.chmPath));
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
  }

  @Test public void aPdfLinkedFromMarkdownMustUseThePdfReader() throws Exception {
    BookReaderSession session = markdown();
    click(session, "PDF");
    await(() -> app.ready && app.readerSession instanceof PdfReaderSession);
    String uri = app.current.uri;
    String chapter = app.current.chmPath;
    String kind = app.readerSession.getClass().getSimpleName();
    System.out.println("LINKED_PDF reader=" + kind + " uri=" + uri + " chapter=" + chapter);
    assertTrue("A supported PDF link must select PdfReaderSession, not a Markdown chapter", app.readerSession instanceof PdfReaderSession);
  }

  @Test public void aComicLinkedFromMarkdownMustUseTheComicReader() throws Exception {
    BookReaderSession session = markdown();
    click(session, "Comic");
    await(() -> app.ready && app.readerSession instanceof ImageReaderSession);
    System.out.println("LINKED_COMIC reader=" + app.readerSession.getClass().getSimpleName()
        + " uri=" + app.current.uri + " chapter=" + app.current.chmPath);
    assertTrue("A supported comic link must select ImageReaderSession", app.readerSession instanceof ImageReaderSession);
  }

  @Test public void directOpeningOfTheSamePdfUsesThePdfReader() throws Exception {
    app.openUri(Uri.fromFile(new File(folder, "manual.pdf")), "application/pdf");
    await(() -> app.ready && app.readerSession instanceof PdfReaderSession);
    assertEquals("manual.pdf", app.current.name);
    assertFalse("Ordinary document preparation stays off the main thread", pdfOpenedOnMain);
  }

  @Test public void directOpeningOfTheSameComicUsesTheComicReader() throws Exception {
    app.openUri(Uri.fromFile(new File(folder, "sample.cbz")), DocumentKind.mime("sample.cbz"));
    await(() -> app.ready && app.readerSession instanceof ImageReaderSession);
    assertEquals("sample.cbz", app.current.name);
    assertTrue(((ImageReaderSession)app.readerSession).comic != null);
  }

  @Test public void linkedMarkdownStillOpensAsItsOwnDocument() throws Exception {
    BookReaderSession previous = markdown();
    click(previous, "Next");
    await(() -> app.readerSession != previous && app.readerSession instanceof BookReaderSession);
    assertEquals("next.md", app.current.name);
    assertEquals(Uri.fromFile(new File(folder, "next.md")).toString(), app.current.uri);
    assertEquals("second", app.current.fragment);
  }

  private java.util.List<String> traceNeighbours(BookReaderSession session) {
    var book = (app.reader404.formats.EbookBook) session.book;
    app.reader404.formats.EbookBook.Neighbours delegate = org.robolectric.util.ReflectionHelpers.getField(book, "neighbours");
    java.util.List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
    org.robolectric.util.ReflectionHelpers.setField(book, "neighbours", new app.reader404.formats.EbookBook.Neighbours() {
      private void record(String operation, String path) {
        calls.add(operation + " path=" + path + " main=" + (Looper.myLooper() == Looper.getMainLooper())
            + " thread=" + Thread.currentThread().getName());
      }
      public java.io.InputStream open(String path) throws java.io.IOException {
        record("open", path); return delegate.open(path);
      }
      public DocRef document(String path) throws java.io.IOException {
        record("document", path); return delegate.document(path);
      }
      public String remoteBase() { return delegate.remoteBase(); }
    });
    return calls;
  }

  @Test public void pdfLinkMustNotProbeFilesSynchronouslyOnTheUiThread() throws Exception {
    BookReaderSession session = markdown();
    var calls = traceNeighbours(session);
    click(session, "PDF");
    assertFalse("The production link must have reached actual neighbour I/O", calls.isEmpty());
    System.out.println("LINKED_PDF_IO " + calls);
    assertFalse("A tap must not block the UI while opening neighbouring resources",
        calls.stream().anyMatch(value -> value.contains("main=true")));
  }

  @Test public void markdownLinkMustNotResolveFilesSynchronouslyOnTheUiThread() throws Exception {
    BookReaderSession session = markdown();
    var calls = traceNeighbours(session);
    click(session, "Next");
    await(() -> app.readerSession != session);
    assertFalse("The production link must have resolved the actual neighbouring document", calls.isEmpty());
    System.out.println("LINKED_MARKDOWN_IO " + calls);
    assertFalse("Resolving a neighbouring document must happen off the UI thread",
        calls.stream().anyMatch(value -> value.contains("main=true")));
  }

  @Test public void aSlowNeighbourLookupCannotReplaceALaterOpenedDocument() throws Exception {
    BookReaderSession previous = markdown();
    var book = (app.reader404.formats.EbookBook) previous.book;
    String href = Jsoup.parse(book.renderedHtml(app.current.chmPath)).select("a").stream()
        .filter(a -> "Next".equals(a.text())).findFirst().orElseThrow().attr("href");
    var delegate = book.neighbours;
    var entered = new java.util.concurrent.CountDownLatch(1);
    releaseLink = new java.util.concurrent.CountDownLatch(1);
    org.robolectric.util.ReflectionHelpers.setField(book, "neighbours", new app.reader404.formats.EbookBook.Neighbours() {
      public java.io.InputStream open(String path) throws java.io.IOException { return delegate.open(path); }
      public DocRef document(String path) throws java.io.IOException {
        assertNotSame(Looper.getMainLooper(), Looper.myLooper());
        entered.countDown();
        boolean interrupted = false;
        try {
          for (;;) try { assertTrue(releaseLink.await(10, java.util.concurrent.TimeUnit.SECONDS)); break; }
          catch (InterruptedException ignored) { interrupted = true; }
          return delegate.document(path);
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
      }
      public String remoteBase() { return delegate.remoteBase(); }
    });
    assertTrue(app.page.getWebViewClient().shouldOverrideUrlLoading(app.page, ActivityTest.sourceRequest(href)));
    assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
    File later = new File(app.getFilesDir(), "later.html");
    Files.writeString(later.toPath(), "<!doctype html><p>A later article selected by the reader.</p>");
    app.openUri(Uri.fromFile(later), "text/html");
    await(() -> app.readerSession instanceof WebReaderSession && app.page != null);
    app.page.getWebViewClient().onPageFinished(app.page, app.page.getUrl());
    Object active = app.readerSession;
    releaseLink.countDown();
    await(() -> previous.getReleased().isCompleted());
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
    assertSame(active, app.readerSession);
    assertEquals(Uri.fromFile(later).toString(), app.current.uri);
    assertEquals("home", app.screen);
  }
}
