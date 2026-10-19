package app.reader404;

import android.graphics.*;
import com.googlecode.tesseract.android.*;
import java.io.*;
import java.util.function.*;

final class TesseractRecognizer implements OcrRecognizer {
  private final Object lock = new Object();
  private TessBaseAPI api;
  private boolean recognizing;
  private volatile IntConsumer progress = percent -> {};

  TesseractRecognizer(OcrModels models, OcrProfile profile, BooleanSupplier cancelled)
      throws IOException {
    File root = models.install(profile, cancelled);
    OcrModels.check(cancelled);
    TessBaseAPI created = new TessBaseAPI(values -> progress.accept(values.getPercent()));
    try {
      if (!created.init(root.getAbsolutePath(), "rus+eng", TessBaseAPI.OEM_LSTM_ONLY))
        throw new IOException("ocr_init");
      created.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO);
      created.setVariable("user_defined_dpi", "300");
      api = created;
    } catch (Throwable t) {
      created.recycle();
      throw t;
    }
  }

  @Override
  public OcrPage recognize(Bitmap image, BooleanSupplier cancelled, IntConsumer progress) {
    this.progress = progress;
    OcrModels.check(cancelled);
    TessBaseAPI active = api;
    if (active == null) throw new IllegalStateException("closed");
    active.setImage(image);
    synchronized (lock) {
      recognizing = true;
    }
    try {
      // getHOCRText enables Tesseract's cancellable progress monitor. Results are read through the
      // iterator.
      OcrModels.check(cancelled);
      active.getHOCRText(0);
      OcrModels.check(cancelled);
      ResultIterator it = active.getResultIterator();
      OcrPage.Builder result = new OcrPage.Builder();
      if (it == null) return result.build();
      try {
        it.begin();
        do {
          OcrModels.check(cancelled);
          String word = it.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD);
          Rect r = it.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD);
          if (r.width() > 0 && r.height() > 0) {
            RectF box =
                new RectF(
                    Math.max(0, r.left) / (float) image.getWidth(),
                    Math.max(0, r.top) / (float) image.getHeight(),
                    Math.min(image.getWidth(), r.right) / (float) image.getWidth(),
                    Math.min(image.getHeight(), r.bottom) / (float) image.getHeight());
            if (box.width() > 0 && box.height() > 0)
              result.word(
                  word, box, it.isAtBeginningOf(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE));
          }
        } while (it.next(TessBaseAPI.PageIteratorLevel.RIL_WORD));
        return result.build();
      } finally {
        it.delete();
      }
    } finally {
      synchronized (lock) {
        recognizing = false;
        active.clear();
      }
      this.progress = percent -> {};
    }
  }

  @Override
  public void cancel() {
    synchronized (lock) {
      if (api != null && recognizing) api.stop();
    }
  }

  @Override
  public void close() {
    synchronized (lock) {
      if (api != null) {
        api.recycle();
        api = null;
      }
    }
  }
}
