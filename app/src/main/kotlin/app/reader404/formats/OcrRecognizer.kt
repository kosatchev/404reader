package app.reader404.formats

import android.graphics.Bitmap
import java.util.function.BooleanSupplier
import java.util.function.IntConsumer

internal interface OcrRecognizer : AutoCloseable {
    fun interface Factory {
        @Throws(Exception::class)
        fun open(profile: OcrProfile, cancelled: BooleanSupplier): OcrRecognizer
    }

    fun recognize(image: Bitmap, cancelled: BooleanSupplier, progress: IntConsumer): OcrPage

    fun cancel()

    override fun close()
}
