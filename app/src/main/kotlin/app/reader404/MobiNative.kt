package app.reader404

/** Loaded only by the isolated Kindle decoder process; static JNI ABI is retained. */
internal object MobiNative {
    init {
        System.loadLibrary("reader_mobi")
    }

    @JvmStatic external fun convert(inputFd: Int, outputFd: Int): Int
}
