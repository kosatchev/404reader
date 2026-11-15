package app.reader404;

/** Loaded only in the isolated Kindle decoder process. No DRM module is compiled. */
final class MobiNative {
  static {
    System.loadLibrary("reader_mobi");
  }

  static native int convert(int inputFd, int outputFd);

  private MobiNative() {}
}
