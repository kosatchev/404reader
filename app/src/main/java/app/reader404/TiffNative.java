package app.reader404;

import android.graphics.Bitmap;

/** Private JNI bridge to the bundled, bounded libtiff reader. */
final class TiffNative {
  static {
    System.loadLibrary("reader_tiff");
  }

  static native int[] info(int fd);

  static native Bitmap decode(int fd, int width, int height);

  private TiffNative() {}
}
