package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.R;
import app.reader404.formats.DjvuEngine;
import app.reader404.library.ReadingBookmark;
import app.reader404.media.ImageSettings;
import app.reader404.reader.SpreadSettings;
import app.reader404.storage.DocRef;
import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.*;
import kotlin.Unit;

/** Real renderers and private QA files; no user documents or main-package preferences. */
public final class SpreadAcceptance {
  private static void choose(AcceptanceRunner r, String label) throws Exception {
    r.until(() -> r.accessibleBounds(label) != null);
    r.waitForIdleSync();
    Rect bounds = r.accessibleBounds(label);
    r.check(bounds != null && !bounds.isEmpty(), "visible spread option");
    long time = SystemClock.uptimeMillis();
    for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
      MotionEvent event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, bounds.centerX(), bounds.centerY(), 0);
      event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
      try { r.sendPointerSync(event); } finally { event.recycle(); }
    }
  }

  private static <T> T worker(PdfReaderSession pdf, Callable<T> operation) throws Exception {
    CompletableFuture<T> result = new CompletableFuture<>();
    pdf.task(() -> { try { result.complete(operation.call()); } catch (Throwable e) { result.completeExceptionally(e); } });
    return result.get(30, TimeUnit.SECONDS);
  }

  private static void open(AcceptanceRunner r, File file, String mime) throws Exception {
    ReaderSession[] previous = {null};
    r.ui(() -> { previous[0] = r.a.readerSession; r.a.openUri(Uri.fromFile(file), mime); });
    r.until(() -> r.state(() -> r.a.ready && r.a.readerSession != previous[0]
        && (!(r.a.readerSession instanceof PdfReaderSession pdf) || pdf.canvas.getWidth() > 0 && pdf.canvas.getHeight() > 0)
        && (!(r.a.readerSession instanceof ImageReaderSession images) || images.canvas.getWidth() > 0 && images.canvas.getHeight() > 0)));
  }

  private static PdfReaderSession pdfAfter(AcceptanceRunner r, ReaderSession previous) throws Exception {
    r.until(() -> r.state(() -> r.a.ready && r.a.readerSession != previous && r.a.readerSession instanceof PdfReaderSession pdf
        && pdf.canvas.getWidth() > 0 && pdf.canvas.getHeight() > 0));
    return (PdfReaderSession) r.a.readerSession;
  }

  private static void copy(AcceptanceRunner r, String asset, File file) throws Exception {
    try (InputStream input = r.getTargetContext().getAssets().open(asset); OutputStream output = new FileOutputStream(file)) {
      byte[] buffer = new byte[32768]; int count;
      while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
    }
  }

  private static File pdf(File folder) throws Exception {
    File file = new File(folder, "reading-spreads.pdf");
    PdfDocument document = new PdfDocument();
    try {
      Paint text = new Paint(Paint.ANTI_ALIAS_FLAG); text.setColor(Color.BLACK); text.setTextSize(28);
      PdfDocument.Page page = document.startPage(new PdfDocument.PageInfo.Builder(1200, 800, 1).create());
      page.getCanvas().drawColor(Color.WHITE);
      page.getCanvas().drawText("LEFT ONLY: half of a whole", 70, 100, text);
      page.getCanvas().drawText("One half plus one half is one.", 70, 180, text);
      page.getCanvas().drawText("RIGHT ONLY: reading order", 680, 470, text);
      page.getCanvas().drawText("A spread contains two pages.", 680, 600, text);
      document.finishPage(page);
      page = document.startPage(new PdfDocument.PageInfo.Builder(600, 800, 2).create());
      page.getCanvas().drawColor(Color.WHITE);
      page.getCanvas().drawText("SINGLE COVER", 70, 100, text);
      document.finishPage(page);
      try (OutputStream output = new FileOutputStream(file)) { document.writeTo(output); }
    } finally { document.close(); }
    return file;
  }

  private static File comic(File folder) throws Exception {
    File file = new File(folder, "reading-spreads.cbz");
    Bitmap image = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888);
    try {
      Canvas canvas = new Canvas(image); canvas.drawColor(Color.WHITE);
      Paint paint = new Paint(); paint.setColor(Color.RED); canvas.drawRect(30, 30, 270, 150, paint);
      paint.setColor(Color.BLUE); canvas.drawRect(340, 230, 570, 370, paint);
      ByteArrayOutputStream bytes = new ByteArrayOutputStream(); image.compress(Bitmap.CompressFormat.PNG, 100, bytes);
      try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
        // Deliberately write the archive out of order; the natural page order remains 2, 11.
        for (String name : new String[]{"11.png", "2.png"}) {
          zip.putNextEntry(new ZipEntry(name)); zip.write(bytes.toByteArray()); zip.closeEntry();
        }
      }
    } finally { image.recycle(); }
    return file;
  }

  private static File automaticPdf(File folder) throws Exception {
    File file = new File(folder, "automatic-spreads.pdf");
    PdfDocument document = new PdfDocument();
    try {
      Paint paint = new Paint(); paint.setColor(Color.BLACK);
      PdfDocument.Page page = document.startPage(new PdfDocument.PageInfo.Builder(1200, 800, 1).create());
      page.getCanvas().drawColor(Color.WHITE);
      for (int y = 80; y < 720; y += 32) {
        page.getCanvas().drawRect(60, y, 612, y + 8, paint);
        page.getCanvas().drawRect(732, y, 1140, y + 8, paint);
      }
      paint.setTextSize(20);
      page.getCanvas().drawText("LEFT ONLY", 60, 760, paint);
      page.getCanvas().drawText("RIGHT ONLY", 732, 760, paint);
      document.finishPage(page);
      page = document.startPage(new PdfDocument.PageInfo.Builder(600, 800, 2).create());
      page.getCanvas().drawColor(Color.WHITE); page.getCanvas().drawText("SINGLE COVER", 60, 100, paint);
      document.finishPage(page);
      page = document.startPage(new PdfDocument.PageInfo.Builder(1200, 800, 3).create());
      page.getCanvas().drawColor(Color.BLUE); document.finishPage(page);
      try (OutputStream output = new FileOutputStream(file)) { document.writeTo(output); }
    } finally { document.close(); }
    return file;
  }

  private static File automaticComic(File folder) throws Exception {
    File file = new File(folder, "automatic-spreads.cbz");
    try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
      for (String name : new String[]{"20.png", "2.png", "11.png"}) {
        Bitmap image = Bitmap.createBitmap(name.equals("11.png") ? 300 : 600, 400, Bitmap.Config.ARGB_8888);
        try {
          Canvas canvas = new Canvas(image); canvas.drawColor(name.equals("20.png") ? Color.BLUE : Color.WHITE);
          Paint ink = new Paint(); ink.setColor(Color.BLACK);
          if (name.equals("2.png")) for (int y = 40; y < 360; y += 16) {
            canvas.drawRect(30, y, 306, y + 4, ink); canvas.drawRect(366, y, 570, y + 4, ink);
          }
          zip.putNextEntry(new ZipEntry(name)); image.compress(Bitmap.CompressFormat.PNG, 100, zip); zip.closeEntry();
        } finally { image.recycle(); }
      }
    }
    return file;
  }

  public static void run(AcceptanceRunner r) throws Exception {
    File folder = new File(r.a.getFilesDir(), "spread-fixtures-" + System.nanoTime()); folder.mkdirs();
    File pdfFile = pdf(folder), comicFile = comic(folder);
    int documents = r.a.prefs.getInt(SpreadSettings.DOCUMENTS, 0), images = r.a.prefs.getInt(SpreadSettings.IMAGES, 0);
    int documentOrder = r.a.prefs.getInt(SpreadSettings.DOCUMENTS + ":order", 0), imageOrder = r.a.prefs.getInt(SpreadSettings.IMAGES + ":order", 0);
    String pdfMode = r.a.prefs.getString("pdf_read_mode", "continuous"), imageMode = r.a.prefs.getString("image_read_mode", "continuous");
    boolean autoVideo = r.a.prefs.getBoolean(ImageSettings.AUTO_VIDEO, false);
    int preload = r.a.prefs.getInt(ImageSettings.PRELOAD, 1), animationTime = r.a.prefs.getInt(ImageSettings.ANIMATION_TIME, 1000);
    boolean continuation = r.a.prefs.getBoolean(ImageSettings.CONTINUE, false), loop = r.a.prefs.getBoolean(ImageSettings.LOOP, false);
    try {
      r.ui(() -> {
        r.a.display.set(false); r.a.bookmarks.mode(false);
        if (r.a.sourceOpen) r.a.closeSource();
        r.a.prefs.edit().putInt(SpreadSettings.DOCUMENTS, 1).putInt(SpreadSettings.IMAGES, 1)
            .putInt(SpreadSettings.DOCUMENTS + ":order", 0).putInt(SpreadSettings.IMAGES + ":order", 0)
            .putString("pdf_read_mode", "paged").putString("image_read_mode", "paged")
            .putBoolean(ImageSettings.AUTO_VIDEO, false).apply();
        String id = new DocRef(Uri.fromFile(pdfFile).toString()).id();
        SpreadSettings.INSTANCE.choose(r.a.prefs, id, null); SpreadSettings.INSTANCE.pageRule(r.a.prefs, id, "0", SpreadSettings.Rule.DEFAULT);
        id = new DocRef(Uri.fromFile(comicFile).toString()).id();
        SpreadSettings.INSTANCE.choose(r.a.prefs, id, null); SpreadSettings.INSTANCE.pageRule(r.a.prefs, id, "1", SpreadSettings.Rule.DEFAULT);
      });

      r.step("PDF halves have separate text, search matches and independently cropped margins", () -> {
        open(r, pdfFile, "application/pdf");
        PdfReaderSession pdf = (PdfReaderSession) r.a.readerSession;
        r.check(pdf.pageEngine.sizes().size() == 4, "two source pages become four reading pages");
        r.ui(() -> pdf.go(1, false));
        r.until(() -> r.state(() -> pdf.canvas.currentPage() == 1));
        r.ui(() -> r.a.savePosition());
        r.check(r.state(() -> r.a.current.pdfPage == 0 && r.a.current.pageHalf == 2), "right half retains source page zero");
        AtomicReference<String> text = new AtomicReference<>();
        r.ui(() -> pdf.pageText((payload, error) -> { text.set(payload == null ? "ERROR " + error : payload.getText()); return Unit.INSTANCE; }));
        r.until(() -> text.get() != null);
        r.check(text.get().contains("RIGHT ONLY") && !text.get().contains("LEFT ONLY"), "text panel contains only the right half");
        r.check(worker(pdf, () -> pdf.pageEngine.search(0, "RIGHT", () -> false).isEmpty()), "right text is absent from the left half");
        r.check(worker(pdf, () -> pdf.pageEngine.search(1, "RIGHT", () -> false).size()) == 1, "right result appears once");
        r.ui(() -> { pdf.canvas.crop(true); pdf.go(0, false); });
        r.until(() -> r.state(() -> pdf.canvas.margins[0] != null));
        r.ui(() -> pdf.go(1, false));
        r.until(() -> r.state(() -> pdf.canvas.margins[1] != null));
        r.check(r.state(() -> pdf.canvas.margins[0].bottom() < pdf.canvas.margins[1].top()), "unequal margins are detected for each half");
      });

      r.step("Reversing PDF order and excluding a cover preserve the source bookmark", () -> {
        PdfReaderSession previous = (PdfReaderSession) r.a.readerSession;
        DocRef[] saved = {null};
        r.ui(() -> { r.a.savePosition(); saved[0] = r.a.current.copy(); SpreadUi.INSTANCE.document(r.a, false, r.a.current.id()); });
        choose(r, r.a.s(R.string.spread_use_defaults));
        choose(r, r.a.s(R.string.spread_right_first));
        choose(r, r.a.s(R.string.spread_apply));
        PdfReaderSession pdf = pdfAfter(r, previous);
        r.check(r.state(() -> pdf.canvas.currentPage() == 0 && pdf.sequence.part(0).getHalf() == 2), "right half becomes first without moving the reading position");
        r.ui(() -> ReaderToolEntry.find(pdf.tools(), R.string.spread_page_rule).activate());
        choose(r, r.a.s(R.string.spread_keep_whole));
        PdfReaderSession whole = pdfAfter(r, pdf);
        r.check(whole.pageEngine.sizes().size() == 3, "one source page stays whole");
        r.ui(() -> {
          ReadingBookmark mark = new ReadingBookmark("qa-right", saved[0], "Right", "Right", "page", false, 0, 0, 1);
          r.check(whole.openBookmark(mark), "source bookmark is accepted");
          r.check(whole.canvas.currentPage() == 0, "bookmark opens the same source when kept whole");
        });
      });

      r.step("DjVu halves render through the native decoder with the original source DPI", () -> {
        r.djvuOpen("reader.djvu");
        PdfReaderSession pdf = (PdfReaderSession) r.a.readerSession;
        r.check(pdf.pageEngine.sizes().size() == pdf.engine.sizes().size() * 2, "DjVu reading page count doubles");
        r.ui(() -> { pdf.go(1, false); r.a.savePosition(); });
        r.until(() -> r.state(() -> pdf.canvas.previews.get(1) != null));
        r.check(r.state(() -> r.a.current.pdfPage == 0 && r.a.current.pageHalf == 2), "DjVu source position retained");
        r.check(pdf.canvas.sourceDpi.applyAsDouble(1) == ((DjvuEngine) pdf.engine).dpi(0), "DPI uses the physical page");
      });

      r.step("Comic halves keep natural order, on-demand extraction and single-page exceptions", () -> {
        open(r, comicFile, "application/vnd.comicbook+zip");
        ImageReaderSession reader = (ImageReaderSession) r.a.readerSession;
        r.check(reader.count == 4, "two archive entries become four reading pages");
        r.ui(() -> reader.go(3));
        r.until(() -> r.state(() -> reader.photo(3) != null));
        r.ui(() -> {
          r.a.savePosition();
          r.check(r.a.current.pdfPage == 1 && r.a.current.pageHalf == 2, "last half refers to the second source entry");
          r.check(reader.row(3).name().equals("11.png"), "natural order remains 2 before 11");
          SpreadUi.INSTANCE.exception(r.a, reader.getSpreadIdentity(), "1");
        });
        choose(r, r.a.s(R.string.spread_keep_whole));
        r.until(() -> r.state(() -> r.a.ready && r.a.readerSession != reader && r.a.readerSession instanceof ImageReaderSession));
        ImageReaderSession whole = (ImageReaderSession) r.a.readerSession;
        r.check(whole.count == 3 && whole.sequence.part(2).getHalf() == 0, "excluded archive page is one reading page");
      });

      r.step("RAR comic extraction uses source entries rather than virtual page numbers", () -> {
        File file = new File(folder, "reader4.cbr"); copy(r, "comics/reader4.cbr", file);
        open(r, file, "application/vnd.comicbook-rar");
        ImageReaderSession reader = (ImageReaderSession) r.a.readerSession;
        int sources = reader.comic.pages.size(), last = reader.count - 1;
        r.check(reader.count == sources * 2, "RAR pages are projected without extracting a second copy");
        r.ui(() -> reader.go(last));
        r.until(() -> r.state(() -> reader.photo(last) != null));
        r.check(r.state(() -> reader.photo(last).error().isEmpty()), "last virtual page decodes the correct RAR entry");
      });

      r.step("A mixed folder splits static images while keeping GIF and video single", () -> {
        File media = new File(folder, "mixed"); media.mkdirs();
        copy(r, "images/1.png", new File(media, "2.png"));
        copy(r, "images/15.gif", new File(media, "3.gif"));
        copy(r, "video/2.mp4", new File(media, "11.mp4"));
        ReaderSession[] previous = {null};
        r.ui(() -> {
          previous[0] = r.a.readerSession;
          DocRef ref = new DocRef(Uri.fromFile(new File(media, "2.png")).toString());
          ref.name = "2.png"; ref.mime = "image/png"; ref.tree = Uri.fromFile(media).toString(); ref.path = "2.png";
          r.a.open(ref, true, true, false);
        });
        r.until(() -> r.state(() -> r.a.ready && r.a.readerSession != previous[0] && r.a.readerSession instanceof ImageReaderSession));
        ImageReaderSession reader = (ImageReaderSession) r.a.readerSession;
        r.until(() -> r.state(() -> reader.index != null && reader.count == 4));
        r.ui(() -> reader.go(2));
        r.until(() -> r.state(() -> reader.photo(2) != null));
        r.check(reader.sequence.part(2).getHalf() == 0 && reader.sequence.part(3).getHalf() == 0, "animation and video have one logical item each");
        AtomicReference<Integer> next = new AtomicReference<>(-1);
        r.ui(() -> reader.findNextVideo(1, false, value -> { next.set(value); return Unit.INSTANCE; }));
        r.until(() -> next.get() != -1);
        r.check(next.get() == 3, "playback continuation resolves the projected video index");
      });
      r.step("Late animation classification preserves video continuation and the pending decoder", () -> {
        File media = new File(folder, "late-animation"); media.mkdirs();
        copy(r, "video/2.mp4", new File(media, "0.mp4"));
        // The valid GIF signature is discovered only on decode, not from its misleading extension.
        copy(r, "images/15.gif", new File(media, "1.webp"));
        copy(r, "video/2.mp4", new File(media, "2.mp4"));
        ReaderSession[] previous = {null};
        r.ui(() -> {
          r.a.prefs.edit().putString("image_read_mode", "continuous").putInt(ImageSettings.PRELOAD, 0)
              .putBoolean(ImageSettings.CONTINUE, true).putBoolean(ImageSettings.LOOP, false)
              .putInt(ImageSettings.ANIMATION_TIME, 2000).apply();
          previous[0] = r.a.readerSession;
          DocRef ref = new DocRef(Uri.fromFile(new File(media, "0.mp4")).toString());
          ref.name = "0.mp4"; ref.mime = "video/mp4"; ref.tree = Uri.fromFile(media).toString(); ref.path = "0.mp4";
          ref.pdfZoom = 4f; ref.pageZoomMode = "free";
          r.a.open(ref, true, true, false);
        });
        r.until(() -> r.state(() -> r.a.ready && r.a.readerSession != previous[0] && r.a.readerSession instanceof ImageReaderSession));
        ImageReaderSession reader = (ImageReaderSession) r.a.readerSession;
        r.until(() -> r.state(() -> reader.index != null && reader.video.getViewState().getVisible()));
        r.ui(() -> reader.video.togglePlay());
        r.until(() -> r.state(() -> reader.video.getViewState().getPlaying()));
        r.until(() -> r.state(() -> reader.count == 3 && reader.canvas.currentPage() == 1
            && reader.animation != null && !reader.canvas.getPlaybackMoving()));
        r.check(r.state(() -> reader.getPlayback().getRunning()), "projection change keeps continuation active");
        r.until(() -> r.state(() -> reader.canvas.currentPage() == 2 && reader.video.getViewState().getPlaying()));
      });
      r.step("Independent automatic method and reading order controls apply to real PDF pages", () -> {
        r.ui(() -> SpreadUi.INSTANCE.chooseDefault(r.a, false));
        choose(r, r.a.s(R.string.spread_auto));
        choose(r, r.a.s(R.string.spread_right_first));
        choose(r, r.a.s(R.string.spread_apply));
        r.check(r.a.prefs.getInt(SpreadSettings.DOCUMENTS, -1) == 2 &&
            r.a.prefs.getInt(SpreadSettings.DOCUMENTS + ":order", -1) == 1, "method and order are independent");
        File file = automaticPdf(folder);
        r.ui(() -> {
          String id = new DocRef(Uri.fromFile(file).toString()).id();
          SpreadSettings.INSTANCE.choose(r.a.prefs, id, null);
          SpreadSettings.INSTANCE.pageRule(r.a.prefs, id, "0", SpreadSettings.Rule.DEFAULT);
        });
        open(r, file, "application/pdf");
        PdfReaderSession pdf = (PdfReaderSession) r.a.readerSession;
        r.until(() -> r.state(() -> pdf.pageEngine.sizes().size() == 4 && !pdf.sequence.isWhole(0)));
        r.check(Math.abs(pdf.sequence.cut(0) - .56f) < .015f, "off-centre gutter is detected by the native preview");
        r.check(pdf.sequence.part(0).getHalf() == 2 && pdf.sequence.isWhole(1) && pdf.sequence.isWhole(2), "right first, cover and illustration whole");
        r.check(worker(pdf, () -> pdf.pageEngine.text(0).contains("RIGHT ONLY") && !pdf.pageEngine.text(0).contains("LEFT ONLY")), "text uses the detected boundary");
        r.check(r.state(() -> pdf.documentProgress().getLabel().startsWith("1R/") && pdf.documentProgress().getLabel().endsWith("/3")), "stable source page numbers");
      });
      r.step("Automatic page exceptions and saved canonical halves survive a direction change", () -> {
        PdfReaderSession previous = (PdfReaderSession) r.a.readerSession;
        r.ui(() -> {
          previous.go(0, false); r.a.savePosition();
          r.check(r.a.current.pdfPage == 0 && r.a.current.pageHalf == 2, "canonical right half saved");
          SpreadSettings.INSTANCE.choose(r.a.prefs, r.a.current.id(), new SpreadSettings.Configuration(SpreadSettings.Method.AUTO, SpreadSettings.Order.LEFT));
          r.a.open(r.a.current.copy(), false, false, false);
        });
        PdfReaderSession pdf = pdfAfter(r, previous);
        r.until(() -> r.state(() -> !pdf.sequence.isWhole(0)));
        r.check(r.state(() -> pdf.sequence.part(pdf.canvas.currentPage()).getHalf() == 2), "same right half after asynchronous analysis");
        r.ui(() -> SpreadUi.INSTANCE.exception(r.a, r.a.current.id(), "0"));
        choose(r, r.a.s(R.string.spread_keep_whole));
        PdfReaderSession whole = pdfAfter(r, pdf);
        r.check(whole.sequence.isWhole(0) && whole.sequence.getSources() == 3, "whole override wins over detection");
      });
      r.step("Automatic comic detection keeps covers whole and uses independent half margins", () -> {
        r.ui(() -> r.a.prefs.edit().putInt(SpreadSettings.IMAGES, 2).putInt(SpreadSettings.IMAGES + ":order", 0).apply());
        File file = automaticComic(folder);
        r.ui(() -> {
          String id = new DocRef(Uri.fromFile(file).toString()).id();
          SpreadSettings.INSTANCE.choose(r.a.prefs, id, null);
          SpreadSettings.INSTANCE.pageRule(r.a.prefs, id, "1", SpreadSettings.Rule.DEFAULT);
        });
        open(r, file, "application/vnd.comicbook+zip");
        ImageReaderSession reader = (ImageReaderSession) r.a.readerSession;
        r.until(() -> r.state(() -> reader.count == 4 && !reader.sequence.isWhole(0)));
        r.check(Math.abs(reader.sequence.cut(0) - .56f) < .015f, "comic gutter uses the same detector");
        r.check(reader.sequence.isWhole(1) && reader.sequence.isWhole(2), "portrait and illustration stay whole");
        r.ui(() -> { reader.go(reader.sequence.index(0, 2)); r.a.savePosition(); });
        r.check(r.state(() -> r.a.current.pdfPage == 0 && r.a.current.pageHalf == 2 &&
            reader.documentProgress().getLabel().endsWith("/3")), "comic source numbering and canonical side");
        r.ui(() -> { reader.go(reader.sequence.index(1, 0)); SpreadUi.INSTANCE.exception(r.a, reader.getSpreadIdentity(), "1"); });
        choose(r, r.a.s(R.string.spread_half));
        r.until(() -> r.state(() -> r.a.ready && r.a.readerSession != reader));
        ImageReaderSession forced = (ImageReaderSession) r.a.readerSession;
        r.check(!forced.sequence.isWhole(1) && Math.abs(forced.sequence.cut(1) - .5f) < .0001f, "single-page force overrides the detector");
      });
    } finally {
      // Instrumentation.finish exits the process before an asynchronous apply is guaranteed to flush.
      r.check(r.a.prefs.edit().putInt(SpreadSettings.DOCUMENTS, documents).putInt(SpreadSettings.IMAGES, images)
          .putInt(SpreadSettings.DOCUMENTS + ":order", documentOrder).putInt(SpreadSettings.IMAGES + ":order", imageOrder)
          .putString("pdf_read_mode", pdfMode).putString("image_read_mode", imageMode)
          .putInt(ImageSettings.PRELOAD, preload).putInt(ImageSettings.ANIMATION_TIME, animationTime)
          .putBoolean(ImageSettings.CONTINUE, continuation).putBoolean(ImageSettings.LOOP, loop)
          .putBoolean(ImageSettings.AUTO_VIDEO, autoVideo).commit(), "QA reading defaults restored");
    }
  }
}
