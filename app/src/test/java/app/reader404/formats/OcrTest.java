package app.reader404.formats;

import app.reader404.MainActivity;
import app.reader404.PdfReaderSession;
import app.reader404.R;
import app.reader404.ui.ActivityTest;

import static org.junit.Assert.*;

import android.app.AlertDialog;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, shadows = ActivityTest.Workers.class)
public class OcrTest {
  public Context context;
  public final List<Harness> owned = new ArrayList<>();

  @Before
  public void before() {
    context = RuntimeEnvironment.getApplication();
  }

  @After
  public void after() throws Exception {
    for (Harness h : owned) {
      h.engine.close();
      waitFor(() -> h.nativePdf.closed);
    }
  }

  public static void waitFor(BooleanSupplier ready) throws Exception {
    long deadline = System.currentTimeMillis() + 7000;
    while (System.currentTimeMillis() < deadline) {
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
      if (ready.getAsBoolean()) return;
      Thread.sleep(10);
    }
    fail("OCR operation timed out");
  }

  public static OcrPage recognized(OcrProfile profile) {
    OcrPage.Builder b = new OcrPage.Builder();
    b.word("Москва", new RectF(.1f, .1f, .5f, .2f), false);
    b.word(profile.id.toUpperCase(Locale.ROOT), new RectF(.55f, .1f, .8f, .2f), false);
    return b.build();
  }

  public static class Native implements PdfEngine {
    public final List<String> texts = new ArrayList<>(Arrays.asList("", "NATIVE404", "", ""));
    public volatile boolean closed;
    public int broken = -1;
    public final AtomicInteger renders = new AtomicInteger();

    public List<PageSize> sizes() {
      return Collections.nCopies(4, new PageSize(120, 160));
    }

    public String title() {
      return "OCR fixture";
    }

    public List<Outline> outline() {
      return Collections.emptyList();
    }

    public Bitmap render(int p, int w, int h, int x, int y, int tw, int th) {
      if (p == broken) throw new IllegalStateException("bad page");
      assertFalse(closed);
      renders.incrementAndGet();
      return Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
    }

    public List<Link> links(int page) {
      return Collections.emptyList();
    }

    public List<Match> search(int page, String query, BooleanSupplier cancelled) {
      int index = texts.get(page).indexOf(query);
      return index < 0
          ? Collections.emptyList()
          : Collections.singletonList(new Match(page, index, query.length()));
    }

    public List<RectF> bounds(Match m) {
      return Collections.singletonList(new RectF(.1f, .2f, .4f, .3f));
    }

    public Selection select(int page, float x, float y, Integer anchor) {
      return null;
    }

    public String text(int page) {
      return texts.get(page);
    }

    public void close() {
      closed = true;
    }
  }

  public final class Harness {
    public final Native nativePdf = new Native();
    public final AtomicInteger calls = new AtomicInteger(), opens = new AtomicInteger();
    public final AtomicBoolean recognizerClosed = new AtomicBoolean();
    public final CountDownLatch paused = new CountDownLatch(1), release = new CountDownLatch(1);
    public volatile int pauseCall = -1;
    public volatile boolean initError;
    public final OcrCache cache;
    public final OcrPdfEngine engine;

    public Harness(String hash) {
      cache = new OcrCache(context);
      engine =
          new OcrPdfEngine(
              nativePdf,
              cache,
              hash,
              OcrProfile.FAST,
              p -> "revision-" + p.id,
              (profile, cancelled) -> {
                opens.incrementAndGet();
                if (initError) throw new IOException("ocr_init");
                return new OcrRecognizer() {
                  public final AtomicBoolean stopped = new AtomicBoolean();

                  public OcrPage recognize(
                      Bitmap bitmap, BooleanSupplier cancelled, IntConsumer progress) {
                    int count = calls.incrementAndGet();
                    if (count == pauseCall) {
                      paused.countDown();
                      try {
                        while (!release.await(10, TimeUnit.MILLISECONDS)) {
                          OcrModels.check(() -> cancelled.getAsBoolean() || stopped.get());
                        }
                      } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new CancellationException();
                      }
                    }
                    OcrModels.check(() -> cancelled.getAsBoolean() || stopped.get());
                    progress.accept(50);
                    return recognized(profile);
                  }

                  public void cancel() {
                    stopped.set(true);
                  }

                  public void close() {
                    recognizerClosed.set(true);
                  }
                };
              });
      owned.add(this);
    }

    public OcrPdfEngine.Outcome run(int first, int last, boolean skip) throws Exception {
      AtomicReference<OcrPdfEngine.Outcome> outcome = new AtomicReference<>();
      engine.recognize(first, last, skip, listener(outcome));
      waitFor(() -> outcome.get() != null);
      return outcome.get();
    }

    public OcrPdfEngine.Listener listener(AtomicReference<OcrPdfEngine.Outcome> value) {
      return new OcrPdfEngine.Listener() {
        public void progress(int completed, int total, int page, int percent) {}

        public void finished(OcrPdfEngine.Outcome outcome) {
          value.set(outcome);
        }
      };
    }
  }

  @Test
  public void unicodeOffsetsAndWordBoundsRoundTrip() throws Exception {
    OcrPage page = recognized(OcrProfile.FAST);
    List<PdfEngine.Match> matches = page.search(2, "СКВА F", () -> false);
    assertEquals(1, matches.size());
    assertEquals(2, matches.get(0).page());
    assertTrue(matches.get(0).ocr());
    assertEquals(2, page.bounds(matches.get(0).start(), matches.get(0).count()).size());
    OcrPage restored = OcrPage.parse(page.json());
    assertEquals(page.text, restored.text);
    assertEquals("Москва", restored.select(2, .2f, .15f, null).text());
    assertEquals("Москва FAST", restored.select(2, .7f, .15f, 0).text());
  }

  @Test
  public void malformedWordCoordinatesAreRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OcrPage(
                "a", Collections.singletonList(new OcrPage.Word(0, 1, new RectF(-1, 0, 1, 1)))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new OcrPage(
                "a", Collections.singletonList(new OcrPage.Word(0, 2, new RectF(0, 0, 1, 1)))));
  }

  @Test
  public void cacheSeparatesPdfContentModelsAndPages() {
    try (OcrCache cache = new OcrCache(context)) {
      cache.put("doc", OcrProfile.FAST, "v1", 0, recognized(OcrProfile.FAST), OcrCache.epoch());
      assertNotNull(cache.get("doc", OcrProfile.FAST, "v1", 0));
      assertNull(cache.get("changed-doc", OcrProfile.FAST, "v1", 0));
      assertNull(cache.get("doc", OcrProfile.BEST, "v1", 0));
      assertNull(cache.get("doc", OcrProfile.FAST, "v2", 0));
      assertNull(cache.get("doc", OcrProfile.FAST, "v1", 1));
    }
  }

  @Test
  public void cacheSurvivesReopening() {
    try (OcrCache cache = new OcrCache(context)) {
      cache.put("doc", OcrProfile.BEST, "v1", 3, recognized(OcrProfile.BEST), OcrCache.epoch());
    }
    try (OcrCache cache = new OcrCache(context)) {
      assertEquals("Москва BEST", cache.get("doc", OcrProfile.BEST, "v1", 3).text);
    }
  }

  @Test
  public void clearingCacheInvalidatesHotPagesAndInFlightWrites() {
    try (OcrCache cache = new OcrCache(context)) {
      long old = OcrCache.epoch();
      cache.put("doc", OcrProfile.FAST, "v1", 0, recognized(OcrProfile.FAST), old);
      OcrCache.clear(context);
      assertNull(cache.get("doc", OcrProfile.FAST, "v1", 0));
      assertThrows(
          CancellationException.class,
          () -> cache.put("doc", OcrProfile.FAST, "v1", 0, recognized(OcrProfile.FAST), old));
    }
  }

  @Test
  public void corruptCacheEntryFallsBackToOriginalText() {
    try (OcrCache cache = new OcrCache(context)) {
      cache.put("doc", OcrProfile.FAST, "v1", 0, recognized(OcrProfile.FAST), OcrCache.epoch());
      cache.getWritableDatabase().execSQL("UPDATE pages SET data='not json'");
    }
    try (OcrCache cache = new OcrCache(context)) {
      assertNull(cache.get("doc", OcrProfile.FAST, "v1", 0));
    }
  }

  @Test
  public void fastAndBestResultsRemainIndependent() throws Exception {
    Harness h = new Harness("doc");
    assertEquals(1, h.run(0, 0, false).recognized());
    assertTrue(h.engine.text(0).contains("FAST"));
    assertTrue(h.engine.search(0, "FAST", () -> false).get(0).ocr());
    assertEquals("Москва", h.engine.select(0, .2f, .15f, null).text());
    assertFalse(h.engine.bounds(h.engine.search(0, "Москва", () -> false).get(0)).isEmpty());
    h.engine.profile(OcrProfile.BEST);
    assertEquals("", h.engine.text(0));
    assertEquals(1, h.run(0, 0, false).recognized());
    assertTrue(h.engine.text(0).contains("BEST"));
    h.engine.profile(OcrProfile.FAST);
    assertTrue(h.engine.text(0).contains("FAST"));
    assertEquals(2, h.calls.get());
    assertTrue(h.recognizerClosed.get());
  }

  @Test
  public void documentOcrSkipsNativeTextAndSelectedProfileCache() throws Exception {
    Harness h = new Harness("doc");
    h.run(0, 0, false);
    OcrPdfEngine.Outcome outcome = h.run(0, 3, true);
    assertEquals(2, outcome.recognized());
    assertEquals(2, outcome.skipped());
    assertEquals("NATIVE404", h.engine.text(1));
    assertFalse(h.engine.search(1, "NATIVE404", () -> false).get(0).ocr());
    assertEquals(0, outcome.failed());
  }

  @Test
  public void forcedRecognitionDoesNotModifyTheOriginalText() throws Exception {
    Harness h = new Harness("doc");
    h.run(1, 1, false);
    assertTrue(h.engine.text(1).contains("FAST"));
    assertEquals("NATIVE404", h.nativePdf.text(1));
  }

  @Test
  public void cancellationKeepsCompletedPagesAndDiscardsPartialPage() throws Exception {
    Harness h = new Harness("doc");
    h.pauseCall = 2;
    AtomicReference<OcrPdfEngine.Outcome> result = new AtomicReference<>();
    h.engine.recognize(0, 3, false, h.listener(result));
    assertTrue(h.paused.await(5, TimeUnit.SECONDS));
    h.engine.cancel();
    waitFor(() -> result.get() != null);
    assertTrue(result.get().cancelled());
    assertEquals(1, result.get().recognized());
    assertNotNull(h.engine.layer(0));
    assertNull(h.engine.layer(1));
    assertTrue(h.recognizerClosed.get());
  }

  @Test
  public void changingQualityCancelsThePreviousJob() throws Exception {
    Harness h = new Harness("doc");
    h.pauseCall = 1;
    AtomicReference<OcrPdfEngine.Outcome> result = new AtomicReference<>();
    h.engine.recognize(0, 0, false, h.listener(result));
    assertTrue(h.paused.await(5, TimeUnit.SECONDS));
    h.engine.profile(OcrProfile.BEST);
    waitFor(() -> result.get() != null);
    assertTrue(result.get().cancelled());
    assertNull(h.engine.layer(0));
    h.pauseCall = -1;
    assertEquals(1, h.run(0, 0, false).recognized());
    assertTrue(h.engine.text(0).contains("BEST"));
  }

  @Test
  public void closingDocumentStopsOcrAndClosesThePdf() throws Exception {
    Harness h = new Harness("doc");
    h.pauseCall = 1;
    AtomicReference<OcrPdfEngine.Outcome> result = new AtomicReference<>();
    h.engine.recognize(0, 0, false, h.listener(result));
    assertTrue(h.paused.await(5, TimeUnit.SECONDS));
    h.engine.close();
    waitFor(() -> h.nativePdf.closed);
    assertTrue(result.get().cancelled());
  }

  @Test
  public void brokenPageDoesNotDiscardOtherPages() throws Exception {
    Harness h = new Harness("doc");
    h.nativePdf.broken = 1;
    OcrPdfEngine.Outcome result = h.run(0, 3, false);
    assertEquals(3, result.recognized());
    assertEquals(1, result.failed());
    assertNotNull(h.engine.layer(0));
    assertNull(h.engine.layer(1));
    assertNotNull(h.engine.layer(2));
  }

  @Test
  public void missingModelsAbortWithoutRetryingEveryPage() throws Exception {
    Harness h = new Harness("doc");
    h.initError = true;
    OcrPdfEngine.Outcome result = h.run(0, 3, false);
    assertEquals(1, result.failed());
    assertEquals("models", result.error());
    assertEquals(1, h.opens.get());
    assertEquals(0, h.nativePdf.renders.get());
  }

  @Test
  public void rasterizationIsBoundedForHugePdfPages() {
    for (PdfEngine.PageSize size :
        Arrays.asList(
            new PdfEngine.PageSize(595, 842),
            new PdfEngine.PageSize(200000, 100000),
            new PdfEngine.PageSize(1, 100000))) {
      int[] raster = OcrPdfEngine.rasterSize(size);
      assertTrue(raster[0] > 0 && raster[1] > 0);
      assertTrue(raster[0] <= 4000 && raster[1] <= 4000);
      assertTrue((long) raster[0] * raster[1] <= 8000000);
    }
  }

  @Test
  public void bothBundledProfilesHaveDistinctModelRevisions() throws Exception {
    OcrModels models = new OcrModels(context);
    assertEquals(2, models.files(OcrProfile.FAST).size());
    assertEquals(2, models.files(OcrProfile.BEST).size());
    assertNotEquals(models.revision(OcrProfile.FAST), models.revision(OcrProfile.BEST));
    assertEquals(OcrProfile.FAST, OcrProfile.from("invalid"));
  }

  @Test
  public void bundledFastModelsInstallAndVerifyOffline() throws Exception {
    OcrModels models = new OcrModels(context);
    File root = models.install(OcrProfile.FAST, () -> false);
    assertTrue(new File(root, "tessdata/rus.traineddata").length() > 1000000);
    assertTrue(new File(root, "tessdata/eng.traineddata").length() > 1000000);
    assertEquals(root, models.install(OcrProfile.FAST, () -> false));
  }

  @Test
  public void cancelledModelCopyDoesNotPublishPartialFiles() throws Exception {
    OcrModels models = new OcrModels(context);
    AtomicInteger polls = new AtomicInteger();
    assertThrows(
        CancellationException.class,
        () -> models.install(OcrProfile.BEST, () -> polls.incrementAndGet() > 12));
    File root =
        new File(
            context.getFilesDir(),
            "ocr-models/best-" + models.revision(OcrProfile.BEST) + "/tessdata");
    File[] partial = root.listFiles((dir, name) -> name.endsWith(".part"));
    assertNotNull(partial);
    assertEquals(0, partial.length);
  }

  @Test
  public void settingsSwitchQualityWithoutReopeningPdf() throws Exception {
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    Harness h = new Harness("ui-doc");
    a.pdfFactory = (file, password) -> h.engine;
    try {
      File file = new File(a.getFilesDir(), "ocr-ui.pdf");
      Files.write(file.toPath(), "%PDF-1.7\nfixture".getBytes());
      a.openUri(Uri.fromFile(file), "application/pdf");
      waitFor(() -> a.ready && a.readerSession instanceof PdfReaderSession);
      PdfReaderSession pdf = (PdfReaderSession) a.readerSession;
      pdf.beginOcr(0, 0, false);
      waitFor(() -> !h.engine.busy() && h.engine.layer(0) != null);
      waitFor(() -> pdf.ocrProgress.getVisibility() == View.GONE);
      a.startSearch(false);
      a.searchInput.setText("Москва");
      waitFor(() -> !a.busySearch && a.searchTotal == 1);
      a.openAux("settings");
      a.ocrQualityDialog();
      AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
      dialog.getListView().performItemClick(null, 1, 1);
      assertEquals(OcrProfile.BEST, OcrProfile.selected(a.prefs));
      assertSame(pdf, a.readerSession);
      waitFor(() -> !a.busySearch && a.searchTotal == 0);
      a.ocrQualityDialog();
      ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null, 0, 0);
      waitFor(() -> !a.busySearch && a.searchTotal == 1);
      assertEquals(1, h.calls.get());
      assertEquals(OcrProfile.FAST, h.engine.profile());
    } finally {
      AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
      if (dialog != null) dialog.dismiss();
      controller.pause().stop().destroy();
    }
  }

  @Test
  public void progressAndCancelButtonPreserveCompletedPages() throws Exception {
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = controller.get();
    Harness h = new Harness("ui-cancel");
    h.pauseCall = 2;
    a.pdfFactory = (file, password) -> h.engine;
    try {
      File file = new File(a.getFilesDir(), "cancel-ocr.pdf");
      Files.write(file.toPath(), "%PDF-1.7\nfixture".getBytes());
      a.openUri(Uri.fromFile(file), "application/pdf");
      waitFor(() -> a.ready && a.readerSession instanceof PdfReaderSession);
      PdfReaderSession pdf = (PdfReaderSession) a.readerSession;
      pdf.beginOcr(0, 3, false);
      assertTrue(h.paused.await(5, TimeUnit.SECONDS));
      waitFor(() -> pdf.ocrProgress.getProgress() == 25);
      pdf.ocrCancel.performClick();
      waitFor(() -> !h.engine.busy() && pdf.ocrProgress.getVisibility() == View.GONE);
      assertTrue(pdf.ocrStatus.getText().toString().contains(a.getString(R.string.ocr_cancelled)));
      assertNotNull(h.engine.layer(0));
      assertNull(h.engine.layer(1));
    } finally {
      controller.pause().stop().destroy();
    }
  }

  @Test
  public void oversizedCachePageIsRejectedBeforeDatabaseWrite() {
    StringBuilder text = new StringBuilder();
    List<OcrPage.Word> words = new ArrayList<>();
    for (int i = 0; i < 32000; i++) {
      int start = text.length();
      text.append("я ");
      words.add(
          new OcrPage.Word(
              start, start + 1, new RectF(.1234567f, .2345678f, .8765432f, .9876543f)));
    }
    OcrPage page = new OcrPage(text.toString(), words);
    try (OcrCache cache = new OcrCache(context)) {
      assertThrows(
          IllegalArgumentException.class,
          () -> cache.put("large", OcrProfile.FAST, "v1", 0, page, OcrCache.epoch()));
      assertNull(cache.get("large", OcrProfile.FAST, "v1", 0));
    }
  }
}
