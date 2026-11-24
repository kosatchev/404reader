package app.reader404;

/** JNI is loaded only in the isolated DjVu service process. */
final class DjvuNative {
  static {
    System.loadLibrary("reader_djvu");
  }

  static native long run(int operation, long handle, int inputFd, int outputFd, int[] args);

  private DjvuNative() {}
}
