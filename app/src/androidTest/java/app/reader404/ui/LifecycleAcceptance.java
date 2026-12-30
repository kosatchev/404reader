package app.reader404.ui;

import app.reader404.AcceptanceRunner;
import app.reader404.MainActivity;
import app.reader404.formats.BookContent;
import app.reader404.formats.OcrPdfEngine;
import app.reader404.reader.DocumentOcr;
import app.reader404.reader.ReadingDocument;

import android.app.Activity;
import android.app.Application;
import android.net.Uri;
import android.os.Bundle;
import android.view.WindowManager;
import java.io.File;
import java.util.concurrent.atomic.AtomicReference;

/** Resource ownership checks on the real Activity, WebView, archive decoder and OCR worker. */
public final class LifecycleAcceptance {
  private static void recreate(AcceptanceRunner runner) throws Exception {
    reconfigure(runner, () -> runner.a.recreate());
  }

  public static void reconfigure(AcceptanceRunner runner, Runnable configuration) throws Exception {
    MainActivity previous = runner.a;
    Application application = previous.getApplication();
    AtomicReference<MainActivity> replacement = new AtomicReference<>();
    Application.ActivityLifecycleCallbacks callbacks =
        new Application.ActivityLifecycleCallbacks() {
          public void onActivityCreated(Activity activity, Bundle state) {}

          public void onActivityStarted(Activity activity) {}

          public void onActivityResumed(Activity activity) {
            if (activity instanceof MainActivity && activity != previous)
              replacement.set((MainActivity) activity);
          }

          public void onActivityPaused(Activity activity) {}

          public void onActivityStopped(Activity activity) {}

          public void onActivitySaveInstanceState(Activity activity, Bundle state) {}

          public void onActivityDestroyed(Activity activity) {}
        };
    runner.ui(
        () -> {
          application.registerActivityLifecycleCallbacks(callbacks);
          configuration.run();
        });
    try {
      runner.until(() -> replacement.get() != null);
      runner.a = replacement.get();
      runner.ui(
          () -> runner.a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
    } finally {
      runner.ui(() -> application.unregisterActivityLifecycleCallbacks(callbacks));
    }
  }

  public static void run(AcceptanceRunner runner) throws Exception {
    runner.step(
        "Real PDF engine, input container and navigation survive Activity recreation",
        () -> {
          File fixture = runner.pdfFixture("reader.pdf");
          AtomicReference<ReaderSession> openingPrevious = new AtomicReference<>();
          runner.ui(
              () -> {
                runner
                    .a
                    .prefs
                    .edit()
                    .putString("pdf_read_mode", "paged")
                    .putBoolean("pdf_crop_margins", false)
                    .apply();
                openingPrevious.set(runner.a.readerSession);
                runner.a.openUri(Uri.fromFile(fixture), "application/pdf");
              });
          runner.until(
              () ->
                  runner.state(
                      () ->
                          runner.a.ready
                              && runner.a.readerSession != openingPrevious.get()
                              && runner.a.readerSession instanceof PdfReaderSession));
          ReadingDocument owner = runner.a.getLibraryState().getReading();
          PdfReaderSession previous = (PdfReaderSession) runner.a.readerSession;
          File cache = owner.getPrepared().getCache();
          int initialPage =
              Integer.parseInt(
                  runner.textState(() -> Integer.toString(previous.canvas.currentPage())));
          int targetPage = (initialPage + 1) % previous.engine.sizes().size();
          runner.report.append("PDF lifecycle pages: " + initialPage + " -> " + targetPage + "\n");
          runner.ui(
              () -> {
                previous.go(targetPage);
                runner.a.savePosition();
              });
          recreate(runner);
          runner.until(
              () ->
                  runner.state(
                      () -> runner.a.ready && runner.a.readerSession instanceof PdfReaderSession));
          runner.ui(
              () -> {
                PdfReaderSession next = (PdfReaderSession) runner.a.readerSession;
                runner.check(
                    previous != next && next.engine == previous.engine,
                    "new UI over the same native PDF engine");
                runner.check(
                    owner == runner.a.getLibraryState().getReading() && cache.isFile(),
                    "retained owner and input");
                runner.check(
                    next.canvas.currentPage() == targetPage && runner.a.canMoveInDocument(-1),
                    "page and internal back history");
                runner.a.moveInDocument(-1);
              });
          runner.until(
              () ->
                  runner.state(
                      () ->
                          ((PdfReaderSession) runner.a.readerSession).canvas.currentPage()
                              == initialPage));
        });
    runner.step(
        "Real EPUB container, chapter and navigation survive Activity recreation",
        () -> {
          runner.ui(() -> runner.a.prefs.edit()
              .putBoolean("book_scroll", false).putBoolean("book_paged", false).apply());
          runner.bookOpen("reader3.epub");
          BookReaderSession previous = (BookReaderSession) runner.a.readerSession;
          String first = previous.book.chapters.get(0);
          String chapter = previous.book.chapters.get(1);
          runner.ui(
              () -> {
                var start = runner.a.current.copy();
                start.clearProgress();
                start.chmPath = first;
                previous.load(start, false, false, "");
              });
          runner.until(() -> runner.state(() -> runner.a.ready && first.equals(runner.a.current.chmPath)));
          // Only a deliberate jump records a destination in the header history.
          runner.ui(() -> previous.open(new BookContent.Target(chapter, ""), ""));
          runner.until(
              () -> runner.state(() -> runner.a.ready && chapter.equals(runner.a.current.chmPath)
                  && runner.a.canMoveInDocument(-1)));
          runner.ui(() -> runner.a.savePosition());
          recreate(runner);
          runner.until(
              () ->
                  runner.state(
                      () -> runner.a.ready && runner.a.readerSession instanceof BookReaderSession));
          runner.ui(
              () -> {
                BookReaderSession next = (BookReaderSession) runner.a.readerSession;
                runner.check(
                    previous != next && previous.book == next.book && previous.view != next.view,
                    "new WebView over the same EPUB");
                runner.check(
                    chapter.equals(runner.a.current.chmPath) && runner.a.canMoveInDocument(-1),
                    "chapter and internal history");
                runner.a.moveInDocument(-1);
              });
          runner.until(
              () -> runner.state(() -> runner.a.ready && first.equals(runner.a.current.chmPath)));
        });
    for (String comic : new String[] {"solid5.cbr", "solid7.cbr", "mixed57.cbr", "fractional7.cbr"}) {
      runner.step(
          "Real solid CBR remains usable after Activity recreation: " + comic,
          () -> {
            File fixture = new File(runner.a.getFilesDir(), "fixtures/comics/" + comic);
            ReaderSession before = runner.a.readerSession;
            Uri source = Uri.fromFile(fixture);
            runner.ui(
                () -> {
                  runner.a.prefs.edit().putString("image_read_mode", "paged").apply();
                  runner.a.openUri(source, "application/vnd.comicbook-rar");
                });
            runner.until(
                () ->
                    runner.state(
                        () ->
                            runner.a.ready
                                && runner.a.readerSession != before
                                && runner.a.current.uri.equals(source.toString())
                                && runner.a.readerSession instanceof ImageReaderSession));
            ImageReaderSession previous = (ImageReaderSession) runner.a.readerSession;
            runner.ui(
                () -> {
                  previous.go(2);
                  runner.a.savePosition();
                });
            recreate(runner);
            runner.until(
                () ->
                    runner.state(
                        () ->
                            runner.a.ready
                                && runner.a.readerSession instanceof ImageReaderSession
                                && ((ImageReaderSession) runner.a.readerSession).poster(2) != null));
            runner.ui(
                () -> {
                  ImageReaderSession next = (ImageReaderSession) runner.a.readerSession;
                  runner.check(
                      previous != next && previous.comic == next.comic && !next.comic.canceled,
                      "retained live RAR archive");
                  runner.check(next.canvas.currentPage() == 2, "same comic page");
                });
          });
    }
    runner.step(
        "Real offline OCR continues after Activity recreation and publishes its result",
        () -> {
          File fixture = runner.pdfFixture("ocr-mixed.pdf");
          runner.ui(
              () -> {
                runner.a.prefs.edit().putString("ocr_profile", "fast").apply();
                runner.a.openUri(Uri.fromFile(fixture), "application/pdf");
              });
          runner.until(
              () ->
                  runner.state(
                      () ->
                          runner.a.ready
                              && runner.a.readerSession instanceof PdfReaderSession
                              && ((PdfReaderSession) runner.a.readerSession).engine
                                  instanceof OcrPdfEngine));
          PdfReaderSession previous = (PdfReaderSession) runner.a.readerSession;
          DocumentOcr ocr = runner.a.getLibraryState().getReading().getOcr();
          runner.ui(() -> previous.beginOcr(0, previous.engine.sizes().size() - 1, false));
          recreate(runner);
          runner.until(
              () ->
                  runner.state(
                      () -> runner.a.ready && runner.a.readerSession instanceof PdfReaderSession));
          runner.check(
              runner.state(
                  () ->
                      ocr == runner.a.getLibraryState().getReading().getOcr()
                          && ((PdfReaderSession) runner.a.readerSession).engine == previous.engine),
              "same OCR task and PDF engine");
          runner.until(
              () ->
                  !ocr.getChanges().getValue().getActive()
                      && ocr.getChanges().getValue().getOutcome() != null);
          OcrPdfEngine.Outcome outcome = ocr.getChanges().getValue().getOutcome();
          runner.check(
              !outcome.cancelled() && outcome.recognized() > 0 && outcome.failed() == 0,
              "OCR completed without lifecycle cancellation");
          runner.until(
              () ->
                  runner.state(
                      () ->
                          ((PdfReaderSession) runner.a.readerSession).getOcr().getVisible()
                              && ((PdfReaderSession) runner.a.readerSession).getOcr().getProgress()
                                  == null));
        });
  }
}
