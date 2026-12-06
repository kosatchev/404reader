package app.reader404.storage

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import app.reader404.reader.SpreadAnalyzer
import app.reader404.reader.SpreadDetector
import app.reader404.reader.SpreadDetectorTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class SpreadAnalysisCacheTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    @Test fun bothSplitAndWholeResultsSurviveReopeningTheCache() {
        SpreadAnalysisCache(context).use {
            it.put("split", SpreadDetector.Result(.56f, .9f))
            it.put("whole", SpreadDetector.Result(null, 0f))
        }
        SpreadAnalysisCache(context).use {
            assertEquals(.56f, it.get("split")!!.cut!!, .00001f)
            assertNull(it.get("whole")!!.cut)
            assertNull(it.get("unknown"))
        }
    }
    @Test fun changingSourcePixelsInvalidatesThePreviousResult() {
        val image = Bitmap.createBitmap(SpreadDetectorTest.page(), 600, 400, Bitmap.Config.ARGB_8888)
        try {
            SpreadAnalyzer(context).use { assertNotNull(it.analyze(image).cut) }
            image.eraseColor(Color.WHITE)
            SpreadAnalyzer(context).use { assertNull(it.analyze(image).cut) }
        } finally { image.recycle() }
    }
}
