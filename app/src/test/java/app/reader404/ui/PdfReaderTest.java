package app.reader404.ui;

import app.reader404.reader.PageThemeScope;

import app.reader404.MainActivity;
import app.reader404.R;
import app.reader404.formats.PdfEngine;
import app.reader404.formats.PdfPageLayout;
import app.reader404.formats.PdfReadMode;
import app.reader404.library.DocumentSnapshot;
import app.reader404.library.LibraryStore;
import app.reader404.reader.DocumentLocations;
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
    public final AtomicInteger selections = new AtomicInteger();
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
      selections.incrementAndGet();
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
    return openPdf(FakePdf::new);
  }

  private PdfReaderSession openPdf(java.util.function.Supplier<FakePdf> factory) throws Exception {
    a.pdfFactory =
        (file, password) -> {
          fake = factory.get();
          return fake;
        };
    File file = new File(a.getFilesDir(), "sample.pdf");
    Files.write(
        file.toPath(), "%PDF-1.7\nfixture".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    a.openUri(Uri.fromFile(file), "application/pdf");
    await(() -> a.ready && a.readerSession instanceof PdfReaderSession);
    PdfReaderSession pdf = (PdfReaderSession) a.readerSession;
    pdf.canvas.resize(360, 640);
    return pdf;
  }

  @Test
  public void fullscreenClearsSelectionAndSkipsFurtherTextExtractionUntilExit() throws Exception {
    PdfReaderSession pdf = openPdf();
    pdf.select(0, .2f, .2f, null);
    await(() -> pdf.canvas.selection != null);
    a.display.set(true);
    assertNull(pdf.canvas.selection);
    assertNull(pdf.selectionMode);
    int requests = fake.selections.get();
    int epoch = pdf.selectionEpoch.get();
    pdf.select(0, .2f, .2f, null);
    assertEquals(epoch, pdf.selectionEpoch.get());
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    assertEquals(requests, fake.selections.get());
    assertNull(pdf.canvas.selection);
    a.display.set(false);
    pdf.select(0, .2f, .2f, null);
    await(() -> pdf.canvas.selection != null);
    assertEquals(requests + 1, fake.selections.get());
  }

  public DocRef committed(String id) {
    readerUi.libraryBarrier(a);
    return a.store.get(id);
  }

  @Test
  public void pdfUsesCommonLibraryAndHidesSourceInspector() throws Exception {
    PdfReaderSession pdf = openPdf();
    assertEquals("PDF test", a.current.title);
    assertNull(a.page);
    assertNull(a.code);
    assertFalse(a.getWorkspace().getValue().getSourceVisible());
    readerUi.libraryBarrier(a);
    assertEquals(1, a.store.documents(true).size());
    assertFalse(a.standalone);
    a.toggleSource();
    assertTrue(a.sourceOpen);
    assertTrue(pdf.sourceAvailable());
    await(() -> a.code != null);
    a.code.getWebViewClient().shouldInterceptRequest(a.code, ActivityTest.sourceRequest(SourceViewClient.DOCUMENT_URL));
    a.code.getWebViewClient().onPageFinished(a.code, SourceViewClient.DOCUMENT_URL);
    await(() -> a.sourceReady);
    assertEquals("Поиск needle first", a.sourceText);
    a.closeSource();
    pdf.go(2);
    a.savePosition();
    assertEquals(2, committed(a.current.id()).pdfPage);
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
    a.changeSearch("needle");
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
    a.changeSearch("slow");
    a.changeSearch("Поиск");
    await(() -> !a.busySearch && a.searchTotal == 1);
    assertEquals(1, a.searchCurrent);
    assertEquals("Поиск", a.query);
    a.changeSearch("");
    await(() -> a.searchTotal == 0);
    assertEquals(a.getString(R.string.matches, 0, 0), a.searchCounter());
  }

  @Test
  public void currentPageSearchUsesTheDisplayedPageForANewQueryAfterTurning() throws Exception {
    PdfReaderSession pdf = openPdf();
    a.startSearch(false);
    a.setSearchScope(false);
    a.changeSearch("needle");
    await(() -> !a.busySearch && pdf.canvas.highlightPage == 0);
    pdf.go(2, false);
    a.changeSearch("last");
    await(() -> !a.busySearch && pdf.canvas.highlightPage == 2);
    assertEquals(1, a.searchTotal);
    assertEquals("last", a.query);
    assertEquals(2, pdf.canvas.currentPage());
  }

  @Test
  public void currentPageSearchRefreshesTheQueryAndHighlightWithoutMovingTheReader() throws Exception {
    PdfReaderSession pdf = openPdf();
    a.startSearch(false);
    a.setSearchScope(false);
    a.changeSearch("needle");
    await(() -> !a.busySearch && pdf.canvas.highlightPage == 0);
    pdf.canvas.go(2, .65f);
    float offset = pdf.canvas.sy;
    float scale = pdf.canvas.zoom;
    await(() -> !a.busySearch && pdf.canvas.highlightPage == 2);
    assertEquals(2, a.searchTotal);
    assertEquals(2, pdf.canvas.currentPage());
    assertEquals(offset, pdf.canvas.sy, .001f);
    assertEquals(scale, pdf.canvas.zoom, .0001f);
  }

  private static class HeldSearchPdf extends FakePdf {
    final CountDownLatch entered = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final List<Integer> searched = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile boolean cancelled;

    @Override public List<PdfEngine.Match> search(int page, String query,
        java.util.function.BooleanSupplier stop) {
      searched.add(page);
      if (page == 0 && query.equals("needle")) {
        entered.countDown();
        try { assertTrue(release.await(7, TimeUnit.SECONDS)); }
        catch (InterruptedException error) { throw new AssertionError(error); }
        cancelled = stop.getAsBoolean();
        // An uninterruptible decoder may still return the obsolete result.
        return List.of(new PdfEngine.Match(0, 0, 6));
      }
      return super.search(page, query, stop);
    }
  }

  private void drainReader(PdfReaderSession pdf) throws Exception {
    for (int i = 0; i < pdf.pageEngine.sizes().size() * 3 + 4; i++) {
      pdf.worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    }
  }

  @Test
  public void backgroundSearchWaitsAndResumesWithoutRepeatingCompletedPages() throws Exception {
    HeldSearchPdf engine = new HeldSearchPdf();
    PdfReaderSession pdf = openPdf(() -> engine);
    boolean stopped = false;
    try {
      a.startSearch(false);
      a.changeSearch("needle");
      assertTrue(engine.entered.await(5, TimeUnit.SECONDS));
      controller.pause().stop(); stopped = true;
      engine.release.countDown();
      drainReader(pdf);
      assertEquals(List.of(0), engine.searched);
      assertTrue(a.busySearch);
      controller.restart().start().resume(); stopped = false;
      await(() -> !a.busySearch && pdf.canvas.highlightPage == 0);
      assertEquals(List.of(0, 1, 2, 3), engine.searched);
      assertEquals(3, a.searchTotal);
    } finally {
      engine.release.countDown();
      if (stopped) controller.restart().start().resume();
    }
  }

  @Test
  public void settingsPauseSearchAndOnlyTheLatestHiddenQueryResumes() throws Exception {
    HeldSearchPdf engine = new HeldSearchPdf();
    PdfReaderSession pdf = openPdf(() -> engine);
    try {
      a.startSearch(false); a.changeSearch("needle");
      assertTrue(engine.entered.await(5, TimeUnit.SECONDS));
      a.showScreen("settings");
      engine.release.countDown();
      drainReader(pdf);
      assertTrue(a.resumed);
      assertEquals(List.of(0), engine.searched);
      for (int i = 0; i < 80; i++) a.changeSearch("missing" + i);
      a.changeSearch("last");
      drainReader(pdf);
      assertEquals(List.of(0), engine.searched);
      a.showScreen("home");
      await(() -> !a.busySearch && pdf.canvas.highlightPage == 2);
      assertEquals(1, a.searchTotal);
      assertEquals(List.of(0, 0, 1, 2, 3), engine.searched);
    } finally { engine.release.countDown(); }
  }

  @Test
  public void closingPausedReaderDiscardsDeferredWorkAndCompletesItsReleaseFence() throws Exception {
    HeldSearchPdf engine = new HeldSearchPdf();
    PdfReaderSession pdf = openPdf(() -> engine);
    try {
      a.startSearch(false); a.changeSearch("needle");
      assertTrue(engine.entered.await(5, TimeUnit.SECONDS));
      a.showScreen("settings");
      engine.release.countDown();
      drainReader(pdf);
      pdf.close();
      await(() -> pdf.getReleased().isCompleted());
      pdf.active(true);
      assertEquals(List.of(0), engine.searched);
      assertTrue(pdf.worker.isShutdown());
      assertEquals(-1, pdf.canvas.highlightPage);
    } finally { engine.release.countDown(); }
  }

  @Test
  public void queuedRastersWaitForForegroundAndTheirPendingSlotsRecoverOnReturn() throws Exception {
    CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    FakePdf engine = new FakePdf() {
      @Override public Bitmap render(int p, int w, int h, int x, int y, int tw, int th) {
        if (renders.get() == 0) {
          entered.countDown();
          try { assertTrue(release.await(7, TimeUnit.SECONDS)); }
          catch (InterruptedException error) { throw new AssertionError(error); }
        }
        return super.render(p, w, h, x, y, tw, th);
      }
    };
    PdfReaderSession pdf = openPdf(() -> engine);
    Bitmap surface = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888);
    boolean stopped = false;
    try {
      pdf.canvas.draw(new Canvas(surface));
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      controller.pause().stop(); stopped = true;
      release.countDown();
      drainReader(pdf);
      assertEquals(1, engine.renders.get());
      int waiting = pdf.canvas.pending.size();
      assertTrue(waiting > 0);
      controller.restart().start().resume(); stopped = false;
      pdf.canvas.draw(new Canvas(surface));
      drainReader(pdf);
      assertEquals(0, pdf.canvas.pending.size());
      assertTrue(engine.renders.get() > 1);
      assertTrue(pdf.canvas.tiles.size() > 0);
    } finally {
      release.countDown(); surface.recycle();
      if (stopped) controller.restart().start().resume();
    }
  }

  @Test
  public void hiddenReaderDefersPageTextAndLinksUntilReturn() throws Exception {
    AtomicInteger reads = new AtomicInteger(), links = new AtomicInteger(), callbacks = new AtomicInteger();
    FakePdf engine = new FakePdf() {
      @Override public String text(int page) { reads.incrementAndGet(); return super.text(page); }
      @Override public List<Link> links(int page) { links.incrementAndGet(); return super.links(page); }
    };
    PdfReaderSession pdf = openPdf(() -> engine);
    a.showScreen("settings");
    pdf.loadLinks(0);
    pdf.pageText((payload, error) -> { assertNotNull(payload); callbacks.incrementAndGet(); return kotlin.Unit.INSTANCE; });
    drainReader(pdf);
    assertEquals(0, reads.get()); assertEquals(0, links.get()); assertEquals(0, callbacks.get());
    a.showScreen("home");
    await(() -> callbacks.get() == 1);
    assertEquals(1, reads.get()); assertEquals(1, links.get());
  }

  @Test
  public void foregroundGateKeepsVisiblePreviewAheadOfFullResolutionTiles() throws Exception {
    List<Integer> edges = new java.util.concurrent.CopyOnWriteArrayList<>();
    FakePdf engine = new FakePdf() {
      @Override public Bitmap render(int p, int w, int h, int x, int y, int tw, int th) {
        edges.add(Math.max(w, h));
        return super.render(p, w, h, x, y, tw, th);
      }
    };
    PdfReaderSession pdf = openPdf(() -> engine);
    Bitmap surface = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888);
    try {
      pdf.canvas.draw(new Canvas(surface));
      drainReader(pdf);
      assertFalse(edges.isEmpty());
      assertTrue("The visible preview must reach the decoder first", edges.get(0) <= 256);
      assertTrue(edges.stream().anyMatch(edge -> edge > 256));
    } finally { surface.recycle(); }
  }

  @Test
  public void rapidPageChangesCancelObsoleteSearchesAndOnlyExtractTheLatestPage() throws Exception {
    HeldSearchPdf engine = new HeldSearchPdf();
    PdfReaderSession pdf = openPdf(() -> engine);
    try {
      a.startSearch(false);
      a.setSearchScope(false);
      a.changeSearch("needle");
      assertTrue(engine.entered.await(5, TimeUnit.SECONDS));
      pdf.go(2, false);
      pdf.go(1, false);
      engine.release.countDown();
      await(() -> !a.busySearch);
      assertTrue(engine.cancelled);
      assertEquals(List.of(0, 1), engine.searched);
      assertEquals(1, pdf.canvas.currentPage());
      assertEquals(0, a.searchTotal);
      assertEquals(-1, pdf.canvas.highlightPage);
    } finally { engine.release.countDown(); }
  }

  @Test
  public void changingSearchScopeKeepsWholeDocumentNavigationAndCanReturnToTheCurrentPage() throws Exception {
    PdfReaderSession pdf = openPdf();
    a.startSearch(false);
    a.setSearchScope(false);
    a.changeSearch("needle");
    await(() -> !a.busySearch && pdf.canvas.highlightPage == 0);
    pdf.go(2, false);
    await(() -> !a.busySearch && a.searchTotal == 2);
    a.setSearchScope(true);
    await(() -> !a.busySearch && a.searchTotal == 3);
    a.finder.next(true);
    await(() -> pdf.canvas.currentPage() == 2);
    assertEquals(2, a.searchCurrent);
    a.setSearchScope(false);
    await(() -> !a.busySearch && a.searchTotal == 2);
    assertEquals(2, pdf.canvas.currentPage());
  }

  @Test
  public void closingCurrentPageSearchRetiresPendingResults() throws Exception {
    HeldSearchPdf engine = new HeldSearchPdf();
    PdfReaderSession pdf = openPdf(() -> engine);
    try {
      a.startSearch(false);
      a.setSearchScope(false);
      a.changeSearch("needle");
      assertTrue(engine.entered.await(5, TimeUnit.SECONDS));
      a.closeSearch();
      pdf.go(2, false);
      engine.release.countDown();
      pdf.worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      assertTrue(engine.cancelled);
      assertEquals(List.of(0), engine.searched);
      assertNull(a.finder);
      assertFalse(a.finding);
      assertEquals(2, pdf.canvas.currentPage());
      assertEquals(-1, pdf.canvas.highlightPage);
    } finally { engine.release.countDown(); }
  }

  @Test
  public void nativeTilesAreBoundedAndDocumentIsClosedOnSwitch() throws Exception {
    PdfReaderSession pdf = openPdf();
    File cache = a.getLibraryState().getReading().getPrepared().getCache();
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
    await(() -> !cache.exists());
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
    assertEquals(1, a.getNavigation().entries.size());
  }

  @Test
  public void jumpingToTheCurrentPageReturnsToItsStartAndCanBeUndone() throws Exception {
    PdfReaderSession pdf = openPdf();
    pdf.canvas.resize(600, 300);
    pdf.canvas.go(0, .4f);
    DocRef before = a.current.copy();
    pdf.savePosition(before);
    assertTrue(before.pdfOffset > .1f);
    pdf.go(0);
    DocRef top = a.current.copy();
    pdf.savePosition(top);
    assertEquals(0f, top.pdfOffset, .01f);
    assertTrue(a.canMoveInDocument(-1));
    a.moveInDocument(-1);
    DocRef restored = a.current.copy();
    pdf.savePosition(restored);
    assertEquals(before.pdfOffset, restored.pdfOffset, .01f);
  }

  @Test
  public void ordinaryPageTurnsPreserveOnlyDeliberateJumpHistory() throws Exception {
    PdfReaderSession pdf = openPdf();
    pdf.turn(1);
    assertEquals(1, pdf.canvas.currentPage());
    assertFalse(a.canMoveInDocument(-1));
    pdf.swipeCommand(2).run();
    assertEquals(2, pdf.canvas.currentPage());
    assertFalse(a.canMoveInDocument(-1));
    pdf.go(0);
    assertTrue(a.canMoveInDocument(-1));
    pdf.turn(1);
    a.moveInDocument(-1);
    assertEquals(2, pdf.canvas.currentPage());
    a.moveInDocument(1);
    assertEquals(1, pdf.canvas.currentPage());
    assertFalse(a.canMoveInDocument(1));
  }

  @Test
  public void pdfHeaderNeverOpensAdjacentFilesAtTheLocalHistoryBounds() throws Exception {
    PdfReaderSession pdf = openPdf();
    a.getNavigation().entries.add(0, new DocRef("file:///earlier.html"));
    a.getNavigation().index++;
    a.getNavigation().entries.add(new DocRef("file:///later.html"));
    a.updateHeader();
    assertFalse(a.canMoveInDocument(-1));
    pdf.go(2);
    assertTrue(a.canMoveInDocument(-1));
    a.moveInDocument(-1);
    assertEquals(0, pdf.canvas.currentPage());
    assertFalse(a.canMoveInDocument(-1));
    int epoch = a.loadEpoch;
    a.moveInDocument(-1);
    assertSame(pdf, a.readerSession);
    a.moveInDocument(1);
    assertEquals(2, pdf.canvas.currentPage());
    assertFalse(a.canMoveInDocument(1));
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
    DocRef saved = committed(a.current.id());
    assertEquals(1, saved.pdfPage);
    assertEquals(3, saved.pdfZoom, 0);
    assertEquals(.2f, saved.pdfOffset, .01f);
    a.open(saved, false, false, false);
    await(() -> a.readerSession != pdf && a.ready);
    PdfReaderSession replacement = (PdfReaderSession) a.readerSession;
    replacement.canvas.resize(500, 800);
    assertEquals(1, replacement.canvas.currentPage());
    assertEquals(3, replacement.canvas.zoom, 0);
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
    var menu = pdf.tools();
    assertNull(ReaderToolEntry.find(menu, 2));
    assertNotNull(ReaderToolEntry.find(menu, 20));
    assertNotNull(ReaderToolEntry.find(menu, 21));
    assertNull(ReaderToolEntry.find(menu, 104));
    assertFalse(ReaderToolEntry.find(menu, 13).getChecked());
    assertTrue(ReaderToolEntry.find(menu, 13).activate());
    assertTrue(pdf.canvas.cropEnabled);
    assertTrue(a.prefs.getBoolean("pdf_crop_margins", false));
    menu = pdf.tools();
    ZoomSettingsUi.INSTANCE.layouts(a);
    readerUi.choose(a.getString(R.string.zoom_thumbnail_columns, 3));
    readerUi.choose(a.getString(R.string.zoom_thumbnail_columns, 4));
    readerUi.choose(a.getString(android.R.string.ok));
    assertEquals(4, pdf.canvas.thumbnailColumns);
    assertEquals(java.util.List.of(4), app.reader404.reader.PageLayouts.INSTANCE.columns(a.prefs));
    menu = pdf.tools();
    assertTrue(ReaderToolEntry.find(menu, 21).activate());
    assertEquals(PdfReadMode.PAGED, pdf.canvas.readMode);
    assertTrue(pdf.canvas.getLayout().paged);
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
            a.getPrompt() != null);
    ReaderModal error = a.getPrompt();
    assertEquals(
        a.getString(R.string.pdf_engine_error), ReaderTestDialogs.message(a));
    ReaderTestDialogs.positive(a);
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    ReaderModal details = a.getPrompt();
    assertNotSame(error, details);
    ReaderTestDialogs.positive(a);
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
            a.getPrompt() != null);
    assertNull(a.current);
    ReaderModal first = a.getPrompt();
    ReaderTestDialogs.password(a, "wrong");
    await(() -> a.getPrompt() != null && a.getPrompt() != first);
    ReaderTestDialogs.password(a, "secret");
    await(() -> a.ready && a.readerSession instanceof PdfReaderSession);
    assertFalse(a.current.json().toString().contains("secret"));
    assertFalse(a.prefs.getAll().toString().contains("secret"));
  }

  @Test
  public void pageColorsAreGlobalForDocumentsAndIndependentOfApplicationTheme() throws Exception {
    PdfReaderSession pdf = openPdf();
    assertNull(pdf.canvas.pageColors);
    pdf.themePages(PageThemeScope.ALL);
    assertFalse(a.dark);
    assertNotNull(pdf.canvas.pageColors);
    assertEquals(PageThemeScope.ALL, PageThemeScope.selected(a.prefs, PageThemeScope.DOCUMENTS));
    assertEquals(PageThemeScope.OFF, PageThemeScope.selected(a.prefs, PageThemeScope.IMAGES));
    a.prefs.edit().putInt("theme", 2).apply();
    a.applyTheme();
    await(() -> a.ready && a.readerSession != pdf);
    assertNotNull(((PdfReaderSession) a.readerSession).canvas.pageColors);
    assertTrue(a.dark);
  }

  @Test
  public void lastShortPageCanBeReachedAndRestored() throws Exception {
    PdfReaderSession pdf = openPdf();
    pdf.canvas.resize(360, 1400);
    pdf.go(3);
    assertEquals(3, pdf.canvas.currentPage());
    a.savePosition();
    assertEquals(3, committed(a.current.id()).pdfPage);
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
  public void currentSchemaStoresPageBookmarksAndPositions() throws Exception {
    assertEquals(LibraryStore.SCHEMA, a.store.getReadableDatabase().getVersion());
    DocRef pdf = new DocRef("content://test/book.pdf");
    pdf.pdfPage = 7;
    pdf.pdfZoom = 2;
    a.store.places.addPage(pdf, 7);
    assertEquals(Collections.singletonList(7), a.store.places.pages(pdf));
    assertEquals(1, a.store.documents(false).size());
  }

  @Test
  public void documentRouteRestoresSavedStateAndKeepsPdfPositions() {
    DocumentRoute route = new DocumentRoute(ref -> new DocumentLocations().attach(DocumentSnapshot.Companion.capture(ref)));
    DocRef r = new DocRef("file:///a.pdf");
    r.pdfPage = 12;
    r.pdfZoom = 2;
    route.accept(r, true);
    route.accept(new DocRef("file:///b.html"), true);
    android.os.Bundle state = new android.os.Bundle();
    route.save(state);
    DocumentRoute restored = new DocumentRoute(ref -> new DocumentLocations().attach(DocumentSnapshot.Companion.capture(ref)));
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
    await(() -> a.getPrompt() != null);
    assertEquals(id, a.current.id());
    assertSame(old, a.readerSession);
  }
}
