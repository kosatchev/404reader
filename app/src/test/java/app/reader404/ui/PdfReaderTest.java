package app.reader404.ui;

import app.reader404.MainActivity;
import app.reader404.PdfReaderSession;
import app.reader404.R;
import app.reader404.WebReaderSession;
import app.reader404.formats.PdfEngine;
import app.reader404.formats.PdfPageLayout;
import app.reader404.formats.PdfReadMode;
import app.reader404.library.LibraryStore;
import app.reader404.reader.DocumentRoute;
import app.reader404.storage.DocRef;

import static org.junit.Assert.*;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, shadows = ActivityTest.Workers.class)
public class PdfReaderTest {
  public org.robolectric.android.controller.ActivityController<MainActivity> controller;
  public MainActivity a;

  @Before
  public void start() {
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
  }

  @After
  public void stop() {
    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    if (dialog != null && dialog.isShowing()) dialog.dismiss();
    controller.pause().stop().destroy();
  }

  public void await(java.util.function.BooleanSupplier condition) throws Exception {
    long until = System.currentTimeMillis() + 7000;
    while (System.currentTimeMillis() < until) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (condition.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("Async PDF operation timed out");
  }

  public FakePdf fake;

  public static class FakePdf implements PdfEngine {
    public volatile boolean closed;
    public final List<String> text =
        Arrays.asList("Поиск needle first", "Second page", "needle needle last", "");
    public final AtomicInteger renders = new AtomicInteger();
    public final List<PageSize> sizes =
        Arrays.asList(
            new PageSize(300, 600),
            new PageSize(600, 300),
            new PageSize(300, 600),
            new PageSize(300, 600));

    public List<PageSize> sizes() {
      return sizes;
    }

    public String title() {
      return "PDF test";
    }

    public List<Outline> outline() {
      return Arrays.asList(new Outline("First", 0, 0), new Outline("Second", 1, 1));
    }

    public Bitmap render(int page, int w, int h, int x, int y, int tw, int th) {
      assertFalse(closed);
      renders.incrementAndGet();
      Bitmap b = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
      b.eraseColor(Color.WHITE);
      return b;
    }

    public List<Link> links(int page) {
      return Collections.singletonList(new Link(new RectF(.1f, .1f, .3f, .3f), 2, null));
    }

    public List<Match> search(
        int page, String query, java.util.function.BooleanSupplier cancelled) {
      if (query.equals("slow"))
        try {
          Thread.sleep(100);
        } catch (InterruptedException ignored) {
        }
      List<Match> result = new ArrayList<>();
      String s = text.get(page).toLowerCase(Locale.ROOT);
      int at = 0;
      while (!cancelled.getAsBoolean()
          && (at = s.indexOf(query.toLowerCase(Locale.ROOT), at)) >= 0) {
        result.add(new Match(page, at, query.length()));
        at += Math.max(1, query.length());
      }
      return result;
    }

    public List<RectF> bounds(Match m) {
      return Collections.singletonList(new RectF(.1f, .2f, .5f, .25f));
    }

    public Selection select(int page, float x, float y, Integer anchor) {
      return new Selection(page, 0, 4, "text", bounds(new Match(page, 0, 4)));
    }

    public String text(int page) {
      return text.get(page);
    }

    public void close() {
      closed = true;
    }
  }

  public PdfReaderSession openPdf() throws Exception {
    fake = new FakePdf();
    a.pdfFactory =
        (file, password) -> {
          fake = new FakePdf();
          return fake;
        };
    File file = new File(a.getFilesDir(), "sample.pdf");
    Files.write(
        file.toPath(), "%PDF-1.7\nfixture".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    a.openUri(Uri.fromFile(file), "application/pdf");
    await(() -> a.ready && a.readerSession instanceof PdfReaderSession);
    PdfReaderSession pdf = (PdfReaderSession) a.readerSession;
    pdf.root.measure(
        View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY));
    pdf.root.layout(0, 0, 360, 640);
    return pdf;
  }

  @Test
  public void pdfUsesCommonLibraryAndHidesSourceInspector() throws Exception {
    PdfReaderSession pdf = openPdf();
    assertEquals("PDF test", a.current.title);
    assertNull(a.page);
    assertNull(a.code);
    assertEquals(View.GONE, a.sourceButton.getVisibility());
    assertEquals(1, a.store.documents(true).size());
    assertFalse(a.standalone);
    a.toggleSource();
    assertFalse(a.sourceOpen);
    assertFalse(pdf.sourceAvailable());
    pdf.go(2);
    a.savePosition();
    assertEquals(2, a.store.get(a.current.id()).pdfPage);
    a.store.places.addPage(a.current, 0);
    a.store.places.addPage(a.current, 2);
    a.store.places.addPage(a.current, 2);
    assertEquals(Arrays.asList(0, 2), a.store.places.pages(a.current));
    assertEquals(1, a.store.documents(false).size());
    a.store.places.remove(
        a.store.places.list(a.current).stream()
            .filter(m -> m.ref().pdfPage == 0)
            .findFirst()
            .orElseThrow()
            .id());
    assertEquals(Collections.singletonList(2), a.store.places.pages(a.current));
  }

  @Test
  public void pdfFindSearchesEveryPageAndNavigatesResults() throws Exception {
    PdfReaderSession pdf = openPdf();
    a.startSearch(false);
    a.searchInput.setText("needle");
    await(() -> !a.busySearch && a.searchTotal == 3);
    assertEquals(1, a.searchCurrent);
    assertTrue(a.finder instanceof PdfReaderSession.PdfSearch);
    a.finder.next(true);
    await(() -> pdf.canvas.currentPage() == 2);
    assertEquals(2, a.searchCurrent);
    a.finder.next(false);
    await(() -> pdf.canvas.currentPage() == 0);
    assertEquals(1, a.searchCurrent);
    a.closeSearch();
    assertEquals(-1, pdf.canvas.highlightPage);
    assertNull(a.finder);
  }

  @Test
  public void replacingAQueryCannotPublishOldResults() throws Exception {
    openPdf();
    a.startSearch(false);
    a.searchInput.setText("slow");
    a.searchInput.setText("Поиск");
    await(() -> !a.busySearch && a.searchTotal == 1);
    assertEquals(1, a.searchCurrent);
    assertEquals("Поиск", a.query);
    a.searchInput.setText("");
    await(() -> a.searchTotal == 0);
    assertEquals("", a.searchCount.getText().toString());
  }

  @Test
  public void nativeTilesAreBoundedAndDocumentIsClosedOnSwitch() throws Exception {
    PdfReaderSession pdf = openPdf();
    Bitmap preview = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888);
    pdf.canvas.draw(new Canvas(preview));
    await(() -> pdf.canvas.tiles.size() > 0);
    assertTrue(fake.renders.get() > 0);
    assertTrue(pdf.canvas.tiles.size() <= 32 * 1024 * 1024);
    File html = new File(a.getFilesDir(), "after-pdf.html");
    Files.write(html.toPath(), "<p>HTML</p>".getBytes());
    a.openUri(Uri.fromFile(html), "text/html");
    await(() -> a.page != null && fake.closed);
    assertTrue(a.readerSession instanceof WebReaderSession);
    assertTrue(pdf.closed);
    await(() -> !pdf.cache.exists());
  }

  @Test
  public void pdfInternalLinksUseTheirOwnBackHistory() throws Exception {
    PdfReaderSession pdf = openPdf();
    pdf.loadLinks(0);
    await(() -> !pdf.links.get(0).isEmpty());
    pdf.tap(0, .2f, .2f);
    assertEquals(2, pdf.canvas.currentPage());
    assertTrue(pdf.canNavigate(-1));
    a.moveInDocument(-1);
    assertEquals(0, pdf.canvas.currentPage());
    a.moveInDocument(1);
    assertEquals(2, pdf.canvas.currentPage());
    assertEquals(1, a.navigation.entries.size());
  }

  @Test
  public void pdfHeaderNeverOpensAdjacentFilesAtTheLocalHistoryBounds() throws Exception {
    PdfReaderSession pdf = openPdf();
    a.navigation.entries.add(0, new DocRef("file:///earlier.html"));
    a.navigation.index++;
    a.navigation.entries.add(new DocRef("file:///later.html"));
    a.updateHeader();
    assertFalse(a.header.findViewWithTag("document-back").isEnabled());
    pdf.go(2);
    assertTrue(a.header.findViewWithTag("document-back").isEnabled());
    a.header.findViewWithTag("document-back").performClick();
    assertEquals(0, pdf.canvas.currentPage());
    assertFalse(a.header.findViewWithTag("document-back").isEnabled());
    int epoch = a.loadEpoch;
    a.moveInDocument(-1);
    assertSame(pdf, a.readerSession);
    a.header.findViewWithTag("document-forward").performClick();
    assertEquals(2, pdf.canvas.currentPage());
    assertFalse(a.header.findViewWithTag("document-forward").isEnabled());
    a.moveInDocument(1);
    assertSame(pdf, a.readerSession);
    assertEquals(epoch, a.loadEpoch);
  }

  @Test
  public void restoringSmallScaleWithoutAPresetDoesNotGuessThumbnailMode() throws Exception {
    PdfReaderSession pdf = openPdf();
    DocRef position = a.current.copy();
    position.pdfZoom = .1f;
    position.pageZoomMode = "";
    pdf.canvas.position(position);
    assertFalse(pdf.canvas.overview());
    assertEquals("free", pdf.canvas.zoomMode);
    assertEquals(.1f, pdf.canvas.zoom, 0);
  }

  @Test
  public void zoomAndPositionSurviveLibraryRoundTrip() throws Exception {
    PdfReaderSession pdf = openPdf();
    DocRef position = a.current.copy();
    position.pdfPage = 1;
    position.pdfZoom = 3;
    position.pdfOffset = .2f;
    position.pdfX = .2f;
    pdf.canvas.position(position);
    a.savePosition();
    DocRef saved = a.store.get(a.current.id());
    assertEquals(1, saved.pdfPage);
    assertEquals(3, saved.pdfZoom, 0);
    assertEquals(.2f, saved.pdfOffset, .01f);
    a.open(saved, false, false, false);
    await(() -> a.readerSession != pdf && a.ready);
    PdfReaderSession replacement = (PdfReaderSession) a.readerSession;
    replacement.root.measure(
        View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
    replacement.root.layout(0, 0, 500, 800);
    assertEquals(1, replacement.canvas.currentPage());
    assertEquals(3, replacement.canvas.zoom, 0);
  }

  @Test
  public void invalidPageNumberDoesNotCloseTheDialog() throws Exception {
    PdfReaderSession pdf = openPdf();
    pdf.pageDialog();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    EditText input = findEdit(dialog.getWindow().getDecorView());
    assertNotNull(input);
    input.setText("999");
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
    assertTrue(dialog.isShowing());
    assertNotNull(input.getError());
    input.setText("3");
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
    assertFalse(dialog.isShowing());
    assertEquals(2, pdf.canvas.currentPage());
  }

  public static EditText findEdit(View view) {
    if (view instanceof EditText) return (EditText) view;
    if (view instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) {
        EditText found = findEdit(group.getChildAt(i));
        if (found != null) return found;
      }
    }
    return null;
  }

  @Test
  public void pdfMenuPersistsCropColumnsAndTwoReadingModesWithoutOldThumbnailDialog()
      throws Exception {
    PdfReaderSession pdf = openPdf();
    PopupMenu menu = pdf.tools(pdf.next);
    assertNull(menu.getMenu().findItem(2));
    assertEquals(2, menu.getMenu().findItem(11).getSubMenu().size());
    assertFalse(menu.getMenu().findItem(13).isChecked());
    menu.getMenu().performIdentifierAction(13, 0);
    assertTrue(pdf.canvas.cropEnabled);
    assertTrue(a.prefs.getBoolean("pdf_crop_margins", false));
    menu = pdf.tools(pdf.next);
    menu.getMenu().performIdentifierAction(104, 0);
    assertEquals(4, pdf.canvas.thumbnailColumns);
    assertEquals(4, a.prefs.getInt("pdf_thumbnail_columns", 0));
    menu = pdf.tools(pdf.next);
    menu.getMenu().performIdentifierAction(21, 0);
    assertEquals(PdfReadMode.PAGED, pdf.canvas.readMode);
    assertTrue(pdf.canvas.layout.paged);
    a.open(a.current.copy(), false, false, false);
    await(() -> a.ready && a.readerSession != pdf);
    PdfReaderSession replacement = (PdfReaderSession) a.readerSession;
    assertEquals(PdfReadMode.PAGED, replacement.canvas.readMode);
    assertEquals(4, replacement.canvas.thumbnailColumns);
    assertTrue(replacement.canvas.cropEnabled);
  }

  @Test
  public void realPdfiumClassInitializesWithRequiredCoroutineRuntime() {
    assertNotNull(io.legere.pdfiumandroid.PdfiumCore.Companion.getSurfaceMutex());
  }

  @Test
  public void missingPdfEngineHasDistinctErrorAndCopyableDetails() throws Exception {
    a.pdfFactory =
        (file, password) -> {
          throw new IOException(
              "pdf_engine", new UnsatisfiedLinkError("missing native PDF engine"));
        };
    File file = new File(a.getFilesDir(), "valid.pdf");
    Files.write(file.toPath(), "%PDF-1.7\nvalid header".getBytes());
    a.openUri(Uri.fromFile(file), "application/pdf");
    await(
        () ->
            ShadowAlertDialog.getLatestAlertDialog() != null
                && ShadowAlertDialog.getLatestAlertDialog().isShowing());
    AlertDialog error = ShadowAlertDialog.getLatestAlertDialog();
    assertEquals(
        a.getString(R.string.pdf_engine_error), Shadows.shadowOf(error).getMessage().toString());
    error.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    AlertDialog details = ShadowAlertDialog.getLatestAlertDialog();
    assertNotSame(error, details);
    details.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    android.content.ClipboardManager clipboard =
        (android.content.ClipboardManager)
            a.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
    String text = clipboard.getPrimaryClip().getItemAt(0).getText().toString();
    assertTrue(text.contains("UnsatisfiedLinkError"));
    assertTrue(text.contains("missing native PDF engine"));
    assertTrue(text.contains("API 29"));
    assertTrue(text.contains("ABI"));
  }

  @Test
  public void passwordIsRetriedAndNeverStored() throws Exception {
    a.pdfFactory =
        (file, password) -> {
          if (!"secret".equals(password)) throw new IOException("pdf_password");
          return new FakePdf();
        };
    File file = new File(a.getFilesDir(), "locked.pdf");
    Files.write(file.toPath(), "%PDF-1.7\nlocked".getBytes());
    a.openUri(Uri.fromFile(file), "application/pdf");
    await(
        () ->
            ShadowAlertDialog.getLatestAlertDialog() != null
                && ShadowAlertDialog.getLatestAlertDialog().isShowing());
    assertNull(a.current);
    AlertDialog first = ShadowAlertDialog.getLatestAlertDialog();
    findEdit(first.getWindow().getDecorView()).setText("wrong");
    first.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
    await(() -> ShadowAlertDialog.getLatestAlertDialog() != first);
    AlertDialog second = ShadowAlertDialog.getLatestAlertDialog();
    findEdit(second.getWindow().getDecorView()).setText("secret");
    second.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
    await(() -> a.ready && a.readerSession instanceof PdfReaderSession);
    assertFalse(a.current.json().toString().contains("secret"));
    assertFalse(a.prefs.getAll().toString().contains("secret"));
  }

  @Test
  public void pdfNightModeIsIndependentOfApplicationTheme() throws Exception {
    PdfReaderSession pdf = openPdf();
    assertFalse(pdf.canvas.night);
    pdf.nightPages(true);
    assertFalse(a.dark);
    assertTrue(a.prefs.getBoolean("pdf_night", false));
    a.prefs.edit().putInt("theme", 2).apply();
    a.applyTheme();
    await(() -> a.ready && a.readerSession != pdf);
    assertTrue(((PdfReaderSession) a.readerSession).canvas.night);
    assertTrue(a.dark);
  }

  @Test
  public void lastShortPageCanBeReachedAndRestored() throws Exception {
    PdfReaderSession pdf = openPdf();
    pdf.root.measure(
        View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.EXACTLY));
    pdf.root.layout(0, 0, 360, 1400);
    pdf.go(3);
    assertEquals(3, pdf.canvas.currentPage());
    a.savePosition();
    assertEquals(3, a.store.get(a.current.id()).pdfPage);
  }

  @Test
  public void pdfPageGeometrySupportsMixedSizesAndGaps() {
    PdfPageLayout layout = new PdfPageLayout(new FakePdf().sizes(), 300, 12);
    assertEquals(600, layout.height[0], 0);
    assertEquals(150, layout.height[1], 0);
    assertEquals(624, layout.top[1], 0);
    assertEquals(0, layout.pageAt(-5));
    assertEquals(1, layout.pageAt(630));
    assertEquals(3, layout.pageAt(Float.MAX_VALUE));
    assertEquals(1, PdfPageLayout.clamp(Float.NaN, 1, 5), 0);
  }

  @Test
  public void databaseMigrationKeepsExistingLibraryAndAddsPageBookmarks() throws Exception {
    a.store.close();
    a.deleteDatabase("library.db");
    try (android.database.sqlite.SQLiteDatabase old =
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(
            a.getDatabasePath("library.db"), null)) {
      old.execSQL("CREATE TABLE docs (uri TEXT PRIMARY KEY, data TEXT NOT NULL)");
      old.execSQL("CREATE TABLE bookmarks (uri TEXT PRIMARY KEY)");
      old.execSQL("CREATE TABLE history (uri TEXT PRIMARY KEY, time INTEGER NOT NULL)");
      old.execSQL("CREATE TABLE folders (uri TEXT PRIMARY KEY, name TEXT NOT NULL)");
      old.execSQL(
          "INSERT INTO docs VALUES (?,?)",
          new Object[] {
            "content://test/old.html",
            "{\"uri\":\"content://test/old.html\",\"name\":\"Old book\",\"y\":137}"
          });
      old.execSQL("INSERT INTO bookmarks VALUES (?)", new Object[] {"content://test/old.html"});
      old.setVersion(1);
    }
    a.store = new LibraryStore(a);
    DocRef previous = a.store.get("content://test/old.html");
    assertNotNull(previous);
    assertEquals(137, previous.y, 0);
    assertEquals(1, previous.pdfZoom, 0);
    assertFalse(a.store.places.contains(previous));
    assertEquals(6, a.store.getReadableDatabase().getVersion());
    DocRef pdf = new DocRef("content://test/book.pdf");
    pdf.pdfPage = 7;
    pdf.pdfZoom = 2;
    a.store.places.addPage(pdf, 7);
    assertEquals(Collections.singletonList(7), a.store.places.pages(pdf));
    assertEquals(1, a.store.documents(false).size());
  }

  @Test
  public void documentRouteRestoresSavedStateAndKeepsPdfPositions() {
    DocumentRoute route = new DocumentRoute();
    DocRef r = new DocRef("file:///a.pdf");
    r.pdfPage = 12;
    r.pdfZoom = 2;
    route.accept(r, true);
    route.accept(new DocRef("file:///b.html"), true);
    android.os.Bundle state = new android.os.Bundle();
    route.save(state);
    DocumentRoute restored = new DocumentRoute();
    restored.restore(state);
    assertEquals(1, restored.index);
    assertEquals(12, restored.entries.get(0).pdfPage);
    restored.index = 0;
    restored.accept(new DocRef("file:///c.pdf"), true);
    assertEquals(2, restored.entries.size());
    assertEquals("file:///c.pdf", restored.entries.get(1).uri);
  }

  @Test
  public void corruptPdfDoesNotReplaceTheCurrentDocument() throws Exception {
    File html = new File(a.getFilesDir(), "before.html");
    Files.write(html.toPath(), "<p>Retained</p>".getBytes());
    a.openUri(Uri.fromFile(html), "text/html");
    await(() -> a.page != null);
    a.page.getWebViewClient().onPageFinished(a.page, a.page.getUrl());
    String id = a.current.id();
    WebReaderSession old = (WebReaderSession) a.readerSession;
    File bad = new File(a.getFilesDir(), "bad.pdf");
    Files.write(bad.toPath(), "Not a PDF".getBytes());
    a.openUri(Uri.fromFile(bad), "application/pdf");
    await(() -> ShadowAlertDialog.getLatestAlertDialog() != null);
    assertEquals(id, a.current.id());
    assertSame(old, a.readerSession);
  }
}
