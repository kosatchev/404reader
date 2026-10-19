package app.reader404;

import android.content.Context;
import android.graphics.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/**
 * Adds a selected, persistent OCR layer to PDFium while preserving native text when no OCR exists.
 */
final class OcrPdfEngine implements PdfEngine {
  record Outcome(int recognized, int skipped, int failed, boolean cancelled, String error) {}

  interface Listener {
    void progress(int completed, int total, int page, int percent);

    void finished(Outcome outcome);
  }

  private final PdfEngine nativePdf;
  private final OcrCache cache;
  private final String fingerprint;
  private final Function<OcrProfile, String> revision;
  private final OcrRecognizer.Factory recognizers;
  private final ExecutorService ocrWorker =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "reader404-ocr");
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
          });
  private volatile OcrProfile profile;
  private volatile Job currentJob;
  private volatile boolean closed;

  static PdfEngine open(Context context, File file, String password) throws Exception {
    PdfEngine pdf = new PdfiumEngine(file, password);
    try {
      OcrModels models = new OcrModels(context);
      return new OcrPdfEngine(
          pdf,
          new OcrCache(context),
          OcrModels.hash(file, () -> Thread.currentThread().isInterrupted()),
          OcrProfile.selected(context.getSharedPreferences("preferences", Context.MODE_PRIVATE)),
          models::revision,
          (profile, cancelled) -> new TesseractRecognizer(models, profile, cancelled));
    } catch (Exception | LinkageError e) {
      pdf.close();
      throw e;
    }
  }

  OcrPdfEngine(
      PdfEngine nativePdf,
      OcrCache cache,
      String fingerprint,
      OcrProfile profile,
      Function<OcrProfile, String> revision,
      OcrRecognizer.Factory recognizers) {
    this.nativePdf = nativePdf;
    this.cache = cache;
    this.fingerprint = fingerprint;
    this.profile = profile;
    this.revision = revision;
    this.recognizers = recognizers;
  }

  OcrProfile profile() {
    return profile;
  }

  void profile(OcrProfile next) {
    if (profile != next) {
      cancel();
      profile = next;
    }
  }

  OcrPage layer(int page) {
    if (closed) return null;
    try {
      OcrProfile selected = profile;
      return cache.get(fingerprint, selected, revision.apply(selected), page);
    } catch (android.database.sqlite.SQLiteException failure) {
      return null;
    }
  }

  @Override
  public List<PageSize> sizes() {
    return nativePdf.sizes();
  }

  @Override
  public String title() {
    return nativePdf.title();
  }

  @Override
  public List<Outline> outline() {
    return nativePdf.outline();
  }

  @Override
  public Bitmap render(int page, int width, int height, int x, int y, int w, int h) {
    return nativePdf.render(page, width, height, x, y, w, h);
  }

  @Override
  public List<Link> links(int page) {
    return nativePdf.links(page);
  }

  @Override
  public String text(int page) {
    OcrPage ocr = layer(page);
    return ocr != null && !ocr.text.isEmpty() ? ocr.text : nativePdf.text(page);
  }

  @Override
  public List<Match> search(int page, String query, BooleanSupplier cancelled) {
    OcrPage ocr = layer(page);
    return ocr != null && !ocr.text.isEmpty()
        ? ocr.search(page, query, cancelled)
        : nativePdf.search(page, query, cancelled);
  }

  @Override
  public List<RectF> bounds(Match match) {
    if (!match.ocr()) return nativePdf.bounds(match);
    OcrPage layer = layer(match.page());
    return layer == null ? Collections.emptyList() : layer.bounds(match.start(), match.count());
  }

  @Override
  public Selection select(int page, float x, float y, Integer anchor) {
    OcrPage ocr = layer(page);
    return ocr != null && !ocr.text.isEmpty()
        ? ocr.select(page, x, y, anchor)
        : nativePdf.select(page, x, y, anchor);
  }

  boolean busy() {
    Job job = currentJob;
    return job != null && !job.done;
  }

  synchronized void recognize(int first, int last, boolean skipReady, Listener listener) {
    if (closed) return;
    cancel();
    Job job = new Job(first, last, skipReady, profile, listener);
    currentJob = job;
    ocrWorker.execute(job);
  }

  void cancel() {
    Job job = currentJob;
    if (job != null) job.cancel();
  }

  static int[] rasterSize(PageSize page) {
    double scale =
        Math.min(
            300.0 / 72,
            Math.min(
                4000.0 / Math.max(page.width(), page.height()),
                Math.sqrt(8000000.0 / ((double) page.width() * page.height()))));
    return new int[] {
      Math.max(1, (int) Math.floor(page.width() * scale)),
      Math.max(1, (int) Math.floor(page.height() * scale))
    };
  }

  static String errorCode(Throwable error) {
    if (error instanceof OutOfMemoryError) return "memory";
    if (error instanceof LinkageError) return "engine";
    if (error instanceof IllegalArgumentException && "ocr_limit".equals(error.getMessage()))
      return "limit";
    if (error instanceof IOException) return "models";
    return "page";
  }

  final class Job implements Runnable {
    final int first, last;
    final boolean skipReady;
    final OcrProfile selected;
    final String modelRevision;
    final Listener listener;
    final long cacheEpoch = OcrCache.epoch();
    volatile boolean cancelled, done;
    volatile OcrRecognizer active;
    int recognized, skipped, failed;
    String lastError = "";

    Job(int first, int last, boolean skipReady, OcrProfile selected, Listener listener) {
      this.first = Math.max(0, first);
      this.last = Math.min(sizes().size() - 1, last);
      this.skipReady = skipReady;
      this.selected = selected;
      this.listener = listener;
      modelRevision = revision.apply(selected);
    }

    boolean cancelled() {
      return cancelled || closed || profile != selected || cacheEpoch != OcrCache.epoch();
    }

    void cancel() {
      cancelled = true;
      OcrRecognizer recognizer = active;
      if (recognizer != null) recognizer.cancel();
    }

    @Override
    public void run() {
      int total = Math.max(0, last - first + 1), completed = 0;
      try {
        for (int page = first; page <= last; page++) {
          OcrModels.check(this::cancelled);
          final int currentPage = page, finished = completed;
          listener.progress(completed, total, page, 0);
          boolean ready = cache.get(fingerprint, selected, modelRevision, page) != null;
          if (skipReady && !ready)
            try {
              ready = !nativePdf.text(page).trim().isEmpty();
            } catch (RuntimeException ignored) {
            }
          if (skipReady && ready) {
            skipped++;
            completed++;
            listener.progress(completed, total, page, 100);
            continue;
          }
          if (active == null) {
            try {
              active = recognizers.open(selected, this::cancelled);
              OcrModels.check(this::cancelled);
            } catch (CancellationException e) {
              throw e;
            } catch (Exception | LinkageError | OutOfMemoryError e) {
              failed++;
              lastError = errorCode(e);
              break;
            }
          }
          Bitmap bitmap = null;
          try {
            int[] size = rasterSize(sizes().get(page));
            bitmap = nativePdf.render(page, size[0], size[1], 0, 0, size[0], size[1]);
            OcrModels.check(this::cancelled);
            int[] previous = {-1};
            OcrPage text =
                active.recognize(
                    bitmap,
                    this::cancelled,
                    percent -> {
                      if (cancelled()) {
                        OcrRecognizer recognizer = active;
                        if (recognizer != null) recognizer.cancel();
                        return;
                      }
                      int step = Math.max(0, Math.min(100, percent));
                      if (step / 5 != previous[0] / 5) {
                        previous[0] = step;
                        listener.progress(finished, total, currentPage, step);
                      }
                    });
            OcrModels.check(this::cancelled);
            cache.put(fingerprint, selected, modelRevision, page, text, cacheEpoch);
            recognized++;
          } catch (CancellationException e) {
            throw e;
          } catch (Exception | LinkageError | OutOfMemoryError e) {
            failed++;
            lastError = errorCode(e);
          } finally {
            if (bitmap != null) bitmap.recycle();
          }
          completed++;
          listener.progress(completed, total, page, 100);
        }
      } catch (CancellationException e) {
        cancelled = true;
      } catch (RuntimeException | LinkageError | OutOfMemoryError e) {
        failed++;
        lastError = errorCode(e);
      } finally {
        OcrRecognizer recognizer = active;
        if (recognizer != null) {
          recognizer.close();
          active = null;
        }
        done = true;
        listener.finished(new Outcome(recognized, skipped, failed, cancelled(), lastError));
      }
    }
  }

  @Override
  public synchronized void close() {
    if (closed) return;
    closed = true;
    cancel();
    ocrWorker.execute(
        () -> {
          try {
            cache.close();
          } finally {
            nativePdf.close();
          }
        });
    ocrWorker.shutdown();
  }
}
