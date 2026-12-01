package app.reader404.formats

import android.graphics.Bitmap
import android.graphics.RectF
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.IOException
import java.util.function.BooleanSupplier
import java.util.function.IntConsumer
import kotlin.math.max
import kotlin.math.min

internal class TesseractRecognizer
@Throws(IOException::class)
constructor(
    models: OcrModels,
    profile: OcrProfile,
    cancelled: BooleanSupplier,
) : OcrRecognizer {
    private val lock = Any()
    private var api: TessBaseAPI? = null
    private var recognizing = false
    @Volatile private var progress = IntConsumer {}

    init {
        val root = models.install(profile, cancelled)
        OcrModels.check(cancelled)
        val created = TessBaseAPI { values -> progress.accept(values.percent) }
        try {
            if (!created.init(root.absolutePath, "rus+eng", TessBaseAPI.OEM_LSTM_ONLY))
                throw IOException("ocr_init")
            created.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
            created.setVariable("user_defined_dpi", "300")
            api = created
        } catch (failure: Throwable) {
            created.recycle()
            throw failure
        }
    }

    override fun recognize(
        image: Bitmap,
        cancelled: BooleanSupplier,
        progress: IntConsumer,
    ): OcrPage {
        this.progress = progress
        OcrModels.check(cancelled)
        val active = api ?: error("closed")
        active.setImage(image)
        synchronized(lock) { recognizing = true }
        try {
            OcrModels.check(cancelled)
            active.getHOCRText(0)
            OcrModels.check(cancelled)
            val iterator = active.resultIterator
            val result = OcrPage.Builder()
            if (iterator == null) return result.build()
            try {
                iterator.begin()
                do {
                    OcrModels.check(cancelled)
                    val word = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                    val rect = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                    if (rect.width() > 0 && rect.height() > 0) {
                        val box =
                            RectF(
                                max(0, rect.left) / image.width.toFloat(),
                                max(0, rect.top) / image.height.toFloat(),
                                min(image.width, rect.right) / image.width.toFloat(),
                                min(image.height, rect.bottom) / image.height.toFloat(),
                            )
                        if (box.width() > 0 && box.height() > 0)
                            result.word(
                                word,
                                box,
                                iterator.isAtBeginningOf(
                                    TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
                                ),
                            )
                    }
                } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
                return result.build()
            } finally {
                iterator.delete()
            }
        } finally {
            synchronized(lock) {
                recognizing = false
                active.clear()
            }
            this.progress = IntConsumer {}
        }
    }

    override fun cancel() {
        synchronized(lock) { if (recognizing) api?.stop() }
    }

    override fun close() {
        synchronized(lock) {
            api?.recycle()
            api = null
        }
    }
}
