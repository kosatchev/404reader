package app.reader404.ui;

import app.reader404.MainActivity;
import app.reader404.PdfReaderSession;
import app.reader404.R;
import app.reader404.ReaderSession;
import app.reader404.formats.DjvuEngine;
import app.reader404.formats.DjvuTest;
import app.reader404.formats.PdfReadMode;
import app.reader404.reader.DocumentKind;
import app.reader404.reader.DocumentLoader;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.app.AlertDialog;
import android.graphics.RectF;
import android.net.Uri;
import android.view.*;
import android.widget.PopupMenu;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, shadows = ActivityTest.Workers.class)
public class DjvuActivityTest {
  public MainActivity a;
  public org.robolectric.android.controller.ActivityController<MainActivity> controller;
  public DocumentLoader.DjvuFactory old;
  public DjvuTest.NativeResults transport;

  @Before
  public void start() {
    old = DocumentLoader.djvuFactory;
    DocumentLoader.djvuFactory =
        (context, file) -> {
          transport = new DjvuTest.NativeResults();
          return new DjvuEngine(transport, file);
        };
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
  }

  @After
  public void stop() {
    DocumentLoader.djvuFactory = old;
    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    if (dialog != null && dialog.isShowing()) dialog.dismiss();
    controller.pause().stop().destroy();
  }

  public void await(java.util.function.BooleanSupplier condition) throws Exception {
    long end = System.currentTimeMillis() + 9000;
    while (System.currentTimeMillis() < end) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (condition.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("DjVu operation timed out");
  }

  public PdfReaderSession open(String name) throws Exception {
    File file = new File(a.getFilesDir(), name);
    Files.copy(
        DjvuTest.fixture("reader.djvu").toPath(),
        file.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    ReaderSession previous = a.readerSession;
    a.openUri(Uri.fromFile(file), DocumentKind.mime(name));
    await(
        () ->
            a.ready && a.readerSession instanceof PdfReaderSession && a.readerSession != previous);
    PdfReaderSession r = (PdfReaderSession) a.readerSession;
    r.root.measure(
        View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
    r.root.layout(0, 0, 360, 640);
    return r;
  }

  @Test
  public void djvuAndDjvUsePageReaderAndHideSource() throws Exception {
    for (String name : Arrays.asList("book.djvu", "book.djv")) {
      PdfReaderSession r = open(name);
      assertTrue(r.engine instanceof DjvuEngine);
      assertFalse(r.sourceAvailable());
      assertEquals(View.GONE, a.sourceButton.getVisibility());
      assertNull(a.page);
      assertFalse(a.standalone);
      assertEquals("image/vnd.djvu", a.current.mime);
      assertTrue(r.s(R.string.pdf_tools).contains("DjVu"));
    }
  }

  @Test
  public void sharedControlsPersistCropThumbnailColumnsAndReadingMode() throws Exception {
    PdfReaderSession r = open("book.djvu");
    PopupMenu tools = r.tools(r.next);
    assertNull(tools.getMenu().findItem(8));
    assertNull(tools.getMenu().findItem(9));
    tools.getMenu().performIdentifierAction(13, 0);
    assertTrue(r.canvas.cropEnabled);
    tools = r.tools(r.next);
    tools.getMenu().performIdentifierAction(104, 0);
    assertEquals(4, r.canvas.thumbnailColumns);
    tools = r.tools(r.next);
    tools.getMenu().performIdentifierAction(21, 0);
    assertEquals(PdfReadMode.PAGED, r.canvas.readMode);
  }

  @Test
  public void searchUsesTextLayerAndHighlightsRotatedPage() throws Exception {
    PdfReaderSession r = open("book.djvu");
    a.startSearch(false);
    a.searchInput.setText("DJVU707");
    await(() -> !a.busySearch && r.canvas.highlightPage >= 0);
    assertTrue(a.finding);
    assertFalse(r.canvas.highlights.isEmpty());
  }

  @Test
  public void nativeInternalLinkUsesPageHistory() throws Exception {
    PdfReaderSession r = open("book.djvu");
    r.loadLinks(0);
    await(() -> r.links.containsKey(0) && !r.links.get(0).isEmpty());
    RectF box = r.links.get(0).get(0).bounds();
    r.tap(0, box.centerX(), box.centerY());
    assertEquals(1, r.canvas.currentPage());
    r.navigate(-1);
    assertEquals(0, r.canvas.currentPage());
  }

  @Test
  public void bookmarkAndZoomSurviveReopenWithoutChangingInput() throws Exception {
    PdfReaderSession r = open("book.djvu");
    DocRef position = a.current.copy();
    position.pdfPage = 2;
    position.pdfZoom = 2.5f;
    position.pdfOffset = .2f;
    r.canvas.position(position);
    a.savePosition();
    a.store.places.addPage(a.current, 2);
    PdfReaderSession reopened = open("book.djvu");
    assertEquals(2, reopened.canvas.currentPage());
    assertEquals(2.5f, a.current.pdfZoom, 0);
    assertEquals(Collections.singletonList(2), a.store.places.pages(a.current));
    assertArrayEquals(
        Files.readAllBytes(DjvuTest.fixture("reader.djvu").toPath()),
        Files.readAllBytes(new File(a.getFilesDir(), "book.djvu").toPath()));
  }

  @Test
  public void leavingDocumentClosesDecoderAndDeletesCopiedContainer() throws Exception {
    PdfReaderSession r = open("book.djvu");
    DjvuTest.NativeResults oldTransport = transport;
    File html = new File(a.getFilesDir(), "next.html");
    Files.writeString(html.toPath(), "<p>Next</p>");
    a.openUri(Uri.fromFile(html), "text/html");
    await(() -> a.page != null && oldTransport.closed && !r.cache.exists());
  }

  @Test
  public void invalidDjvuDoesNotCreateHistoryAndCleansTemporaryInput() throws Exception {
    DocumentLoader.djvuFactory =
        (context, file) -> {
          throw new IOException("djvu_indirect");
        };
    File source = new File(a.getFilesDir(), "invalid.djvu");
    Files.copy(
        DjvuTest.fixture("broken.djvu").toPath(),
        source.toPath(),
        StandardCopyOption.REPLACE_EXISTING);
    DocRef ref = new DocRef(Uri.fromFile(source).toString());
    ref.name = source.getName();
    ref.mime = "image/vnd.djvu";
    try {
      a.loader.prepare(ref, 700, "");
      fail();
    } catch (IOException expected) {
      assertEquals("djvu_indirect", expected.getMessage());
    }
    assertTrue(a.store.documents(true).isEmpty());
    assertEquals(0, a.getCacheDir().listFiles((dir, name) -> name.startsWith("djvu-700-")).length);
    assertTrue(source.exists());
  }
}
