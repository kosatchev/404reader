package app.reader404

import android.graphics.Bitmap

internal object TiffNative {
    init {
        System.loadLibrary("reader_tiff")
    }

    @JvmStatic external fun info(fd: Int): IntArray?

    @JvmStatic external fun decode(fd: Int, width: Int, height: Int): Bitmap?
}
