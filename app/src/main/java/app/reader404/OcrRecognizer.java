package app.reader404;

import android.graphics.Bitmap;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

interface OcrRecognizer extends AutoCloseable {
  interface Factory {
    OcrRecognizer open(OcrProfile profile, BooleanSupplier cancelled) throws Exception;
  }

  OcrPage recognize(Bitmap image, BooleanSupplier cancelled, IntConsumer progress);

  void cancel();

  @Override
  void close();
}
