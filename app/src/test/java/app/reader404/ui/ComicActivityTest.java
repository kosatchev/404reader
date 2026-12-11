package app.reader404.ui;

import app.reader404.MainActivity;
import app.reader404.formats.ComicTest;
import app.reader404.formats.PdfReadMode;
import app.reader404.reader.DocumentKind;
import app.reader404.reader.PageZoom;
import app.reader404.reader.SpreadSettings;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.net.Uri;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, shadows = ActivityTest.Workers.class)
public class ComicActivityTest {
  @org.junit.Rule public final ReaderUiRule readerUi = new ReaderUiRule();

  public org.robolectric.android.controller.ActivityController<MainActivity> controller;
  public MainActivity a;

  @Before
  public void setup() {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
  }

  @After
  public void close() {
    controller.pause().stop().destroy();
  }

  public ImageReaderSession open(String name) throws Exception {
    ImageReaderSession previous = a.readerSession instanceof ImageReaderSession images ? images : null;
    java.io.File file = new java.io.File(a.getFilesDir(), name);
    java.nio.file.Files.copy(ComicTest.fixture(name).toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    a.openUri(Uri.fromFile(file), DocumentKind.mime(name));
    ImageReaderSession next = awaitComic(previous);
    assertEquals(Uri.fromFile(file).toString(), a.current.uri);
    assertEquals(file.getCanonicalFile(), next.comic.source.getCanonicalFile());
    return next;
  }

  private ImageReaderSession awaitComic(ImageReaderSession previous) throws Exception {
    long until = System.currentTimeMillis() + 5000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (a.ready && a.readerSession != previous && a.readerSession instanceof ImageReaderSession image && image.comic != null) return image;
      Thread.sleep(10);
    }
    throw new AssertionError("Comic did not open");
  }

  @Test
  public void cbzUsesImageSurfaceAndSavesPageBookmarksAgainstArchiveUri() throws Exception {
    var reader = open("reader.cbz");
    reader.active(false);
    String original = a.current.uri;
    assertEquals(3, reader.count);
    assertNull(reader.index);
    assertEquals(0, reader.comic.extractedPages);
    reader.canvas.resize(390, 844);
    reader.canvas.setMode(PdfReadMode.PAGED);
    reader.canvas.go(2);
    reader.focus(2);
    a.store.places.addPage(a.current, 2);
    a.savePosition();
    a.store.save(a.current);
    DocRef saved = a.store.get(original);
    assertEquals(original, saved.uri);
    assertEquals(2, saved.pdfPage);
    assertEquals(java.util.List.of(2), a.store.places.pages(saved));
    assertEquals("pages/11.png", reader.comic.pages.get(2).name());
    assertFalse(reader.sourceAvailable());
    reader.canvas.setMode(PdfReadMode.CONTINUOUS);
    reader.canvas.go(1);
    reader.focus(1);
    a.savePosition();
    assertEquals(1, a.current.pdfPage);
    assertEquals(original, a.current.uri);
  }

  @Test
  public void cbrIsOpenedWithRarDecoderAndFitNeverSelectsThumbnailMode() throws Exception {
    var reader = open("reader5.cbr");
    reader.active(false);
    assertNotNull(reader.comic.rar);
    assertNull(reader.comic.zip);
    reader.canvas.resize(390, 844);
    reader.canvas.zoomTo(PageZoom.Mode.FIT);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(500, TimeUnit.MILLISECONDS);
    assertFalse(reader.canvas.grid());
    assertEquals("fit", reader.canvas.zoomMode);
  }

  @Test public void reopeningSolidComicsRestoresTheArchivePageAndKeepsBookmarksOutOfThePageCache() throws Exception {
    for (String name : app.reader404.formats.ComicFixtures.SOLID_ARCHIVES) {
      ImageReaderSession previous = open(name);
      previous.active(false);
      String identity = a.current.uri;
      previous.canvas.resize(390, 844);
      previous.canvas.setMode(PdfReadMode.PAGED);
      previous.canvas.go(2);
      previous.focus(2);
      a.store.places.addPage(a.current, 1);
      a.savePosition();
      a.store.save(a.current);
      DocRef saved = a.store.get(identity);
      assertEquals(2, saved.pdfPage);
      a.open(saved.copy(), false, false, false);
      ImageReaderSession restored = awaitComic(previous);
      restored.active(false);
      assertEquals(identity, a.current.uri);
      assertEquals(2, restored.canvas.currentPage());
      assertEquals(java.util.List.of(1), a.store.places.pages(a.current));
      assertEquals("pages/11.png", restored.comic.pages.get(2).name());
      assertFalse(a.current.uri.contains("comic-pages-"));
    }
  }

  @Test public void comicHalvesRestoreThePhysicalPageAndBookmarkInBothReadingOrders() throws Exception {
    a.prefs.edit().putInt(SpreadSettings.IMAGES, SpreadSettings.Method.HALF.ordinal())
        .putString("image_read_mode", "paged").apply();
    for (int order : new int[] {0, 1}) {
      a.prefs.edit().putInt(SpreadSettings.IMAGES + ":order", order).apply();
      for (String name : java.util.List.of("solid5.cbr", "solid7.cbr", "mixed57.cbr", "fractional7.cbr")) {
        ImageReaderSession reader = open(name);
        reader.active(false);
        assertEquals(6, reader.count);
        reader.canvas.resize(390, 844);
        reader.canvas.setMode(PdfReadMode.PAGED);
        int selected = reader.sequence.index(2, 2);
        reader.canvas.go(selected); reader.focus(selected);
        a.savePosition(); a.store.save(a.current);
        DocRef saved = a.store.get(a.current.uri);
        assertEquals(2, saved.pdfPage); assertEquals(2, saved.pageHalf);
        var mark = new app.reader404.library.ReadingBookmark(
            "comic-half", saved.copy(), "Right half", "Right half", "page", false, 0, 0, 1);
        reader.canvas.go(0); reader.focus(0);
        assertTrue(reader.openBookmark(mark));
        assertEquals(selected, reader.canvas.currentPage());
        a.open(saved.copy(), false, false, false);
        ImageReaderSession restored = awaitComic(reader);
        restored.active(false);
        assertEquals(2, restored.sequence.part(restored.canvas.currentPage()).getSource());
        assertEquals(2, restored.sequence.part(restored.canvas.currentPage()).getHalf());
        assertEquals(saved.uri, a.current.uri);
        assertEquals("pages/11.png", restored.comic.pages.get(2).name());
      }
    }
  }
}
