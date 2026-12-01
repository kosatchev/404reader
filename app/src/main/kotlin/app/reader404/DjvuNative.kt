package app.reader404

/** Loaded only by the isolated DjVu decoder process; static JNI ABI is retained. */
internal object DjvuNative {
    init {
        System.loadLibrary("reader_djvu")
    }

    @JvmStatic
    external fun run(
        operation: Int,
        handle: Long,
        inputFd: Int,
        outputFd: Int,
        args: IntArray,
    ): Long
}
