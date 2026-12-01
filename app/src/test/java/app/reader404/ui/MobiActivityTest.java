package app.reader404.ui;

import app.reader404.BookReaderSession;
import app.reader404.MainActivity;
import app.reader404.ReaderSession;
import app.reader404.formats.MobiConverter;
import app.reader404.formats.MobiTest;
import app.reader404.formats.OcrModels;
import app.reader404.reader.DocumentKind;
import app.reader404.reader.DocumentLoader;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.app.AlertDialog;
import android.net.Uri;
import android.os.Looper;
import java.io.*;
import java.nio.file.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(
    sdk = 29,
    shadows = {ActivityTest.Workers.class, ChmActivityTest.ScaledWeb.class})
public class MobiActivityTest {
  public MainActivity a;
  public org.robolectric.android.controller.ActivityController<MainActivity> controller;
  public MobiConverter.Factory old;

  @Before
  public void start() {
    old = DocumentLoader.kindleFactory;
    DocumentLoader.kindleFactory =
        (context, file) -> {
          String hash = OcrModels.hash(file, () -> false);
          for (String name :
              new String[] {"reader", "palmdoc", "cp1252", "sample-obfuscated-fonts"}) {
            File source =
                name.startsWith("sample-")
                    ? new File("../third_party/libmobi/tests/samples/" + name + ".mobi")
                    : MobiTest.original(name + ".mobi");
            if (hash.equals(OcrModels.hash(source, () -> false))) {
              Files.copy(
                  MobiTest.decoded(name).toPath(),
                  file.toPath(),
                  StandardCopyOption.REPLACE_EXISTING);
              return hash;
            }
          }
          throw new IOException("book_drm");
        };
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
  }

  @After
  public void stop() {
    DocumentLoader.kindleFactory = old;
    AlertDialog d = ShadowAlertDialog.getLatestAlertDialog();
    if (d != null && d.isShowing()) d.dismiss();
    controller.pause().stop().destroy();
  }

  public void await(java.util.function.BooleanSupplier done) throws Exception {
    long end = System.currentTimeMillis() + 9000;
    while (System.currentTimeMillis() < end) {
      Shadows.shadowOf(Looper.getMainLooper()).idle();
      if (done.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("Kindle operation timed out");
  }

  public BookReaderSession open(String source, String name) throws Exception {
    File target = new File(a.getFilesDir(), name);
    Files.copy(
        (source.startsWith("sample-")
                ? new File("../third_party/libmobi/tests/samples/" + source + ".mobi")
                : MobiTest.original(source + ".mobi"))
            .toPath(),
        target.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    ReaderSession previous = a.readerSession;
    a.openUri(Uri.fromFile(target), DocumentKind.mime(name));
    await(
        () ->
            a.readerSession instanceof BookReaderSession
                && a.current.name.equals(name)
                && a.readerSession != previous);
    BookReaderSession r = (BookReaderSession) a.readerSession;
    r.intercept(Uri.parse(a.page.getUrl()));
    finish();
    return r;
  }

  public void finish() {
    a.page.getWebViewClient().onPageFinished(a.page, a.page.getUrl());
  }

  @Test
  public void mobiAndAzw3UseBookReaderAndOriginalDocumentIdentity() throws Exception {
    BookReaderSession mobi = open("reader", "reader.mobi");
    assertEquals("Kindle Контроль", a.current.title);
    assertEquals(2, mobi.book.chapters.size());
    assertEquals(
        OcrModels.hash(MobiTest.original("reader.mobi"), () -> false), mobi.book.fingerprint);
    assertEquals("reader.mobi", new File(Uri.parse(a.current.uri).getPath()).getName());
    BookReaderSession azw = open("sample-obfuscated-fonts", "font.azw3");
    assertTrue(azw.book.plainText(azw.book.home).contains("Font obfuscation test"));
    assertFalse(azw.book.firstExtension("otf").isEmpty());
    BookReaderSession palmdoc = open("palmdoc", "book.azw");
    assertTrue(palmdoc.book.plainText(palmdoc.book.home).contains("Москва"));
  }

  @Test
  public void sourceAndFileposLinkOpenCorrectSplitChapter() throws Exception {
    BookReaderSession r = open("reader", "reader.mobi");
    var link = org.jsoup.Jsoup.parse(r.book.renderedHtml(r.book.home)).selectFirst("a[href]");
    var target = r.book.target(link.attr("href"), r.book.home);
    r.open(target, "");
    finish();
    assertEquals(r.book.chapters.get(1), a.current.chmPath);
    r.source.performClick();
    await(() -> a.sourceText != null && a.sourceText.contains("Second KINDLE606"));
    assertEquals(
        200,
        a.code
            .getWebViewClient()
            .shouldInterceptRequest(a.code, ActivityTest.sourceRequest(a.code.getUrl()))
            .getStatusCode());
    a.code.getWebViewClient().onPageFinished(a.code, a.code.getUrl());
    assertTrue(a.sourceReady);
    assertTrue(a.code.getSettings().getJavaScriptEnabled());
  }

  @Test
  public void bookSearchFindsBothLegacyParts() throws Exception {
    BookReaderSession r = open("reader", "reader.mobi");
    r.searchDialog();
    r.bookQuery.setText("KINDLE606");
    await(() -> !r.indexing && r.results.size() == 2);
    r.searchResults.performItemClick(null, 1, 1);
    finish();
    assertTrue(a.finding);
    assertEquals("KINDLE606", a.searchInput.getText().toString());
  }

  @Test
  public void reopenRestoresChapterAndBookmarksWithoutChangingOriginalBytes() throws Exception {
    BookReaderSession r = open("reader", "reader.mobi");
    r.step(1);
    finish();
    a.current.bookAnchor = "2";
    a.current.bookOffset = .3f;
    a.store.places.add(a.current, "Place", "", "text", false, 0, -1);
    a.store.save(a.current);
    String path = a.current.chmPath, fp = r.book.fingerprint;
    BookReaderSession again = open("reader", "reader.mobi");
    assertEquals(fp, again.book.fingerprint);
    assertEquals(path, a.current.chmPath);
    assertEquals(1, a.store.places.list(a.current).size());
    assertArrayEquals(
        Files.readAllBytes(MobiTest.original("reader.mobi").toPath()),
        Files.readAllBytes(new File(a.getFilesDir(), "reader.mobi").toPath()));
  }

  @Test
  public void conversionFailureLeavesNoBookCacheOrHistoryAndKeepsSource() throws Exception {
    File source = new File(a.getFilesDir(), "drm.mobi");
    Files.copy(
        MobiTest.original("drm.mobi").toPath(),
        source.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    DocRef ref = new DocRef(Uri.fromFile(source).toString());
    ref.name = "drm.mobi";
    ref.mime = DocumentKind.mime(ref.name);
    try {
      a.loader.prepare(ref, 100, "");
      fail();
    } catch (IOException expected) {
      assertEquals("book_drm", expected.getMessage());
    }
    assertEquals(0, a.store.documents(false).size());
    assertEquals(0, a.getCacheDir().listFiles((dir, name) -> name.startsWith("book-100-")).length);
    assertArrayEquals(
        Files.readAllBytes(MobiTest.original("drm.mobi").toPath()),
        Files.readAllBytes(source.toPath()));
  }
}
