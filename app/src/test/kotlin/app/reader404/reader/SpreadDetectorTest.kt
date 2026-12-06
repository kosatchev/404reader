package app.reader404.reader

import org.junit.Assert.*
import org.junit.Test

class SpreadDetectorTest {
    companion object {
        fun page(cut: Float = .56f, fold: Boolean = false): IntArray {
            val w = 600; val h = 400
            val pixels = IntArray(w * h) { -1 }
            fun rect(l: Int, t: Int, r: Int, b: Int) {
                for (y in t until b) for (x in l until r) pixels[y * w + x] = -16777216
            }
            for (y in 40 until 360 step 16) {
                rect(35, y, (w * (cut - .05f)).toInt(), y + 4)
                rect((w * (cut + .05f)).toInt(), y, 565, y + 4)
            }
            if (fold) rect((w * cut).toInt() - 2, 10, (w * cut).toInt() + 2, 390)
            return pixels
        }
    }
    @Test fun detectsAnOffCentreGutterAndPreservesItsLocation() {
        val result = SpreadDetector.detect(page(), 600, 400)
        assertNotNull(result.cut)
        assertEquals(.56f, result.cut!!, .01f)
        assertTrue(result.confidence >= .8f)
    }
    @Test fun detectsADarkFoldWithClearInnerMargins() {
        val result = SpreadDetector.detect(page(.47f, true), 600, 400)
        assertNotNull(result.cut)
        assertEquals(.47f, result.cut!!, .01f)
    }
    @Test fun aSharedHeadingAndNarrowColumnGapStayWhole() {
        val heading = page()
        for (y in 10..30) for (x in 35..565) heading[y * 600 + x] = -16777216
        assertNull(SpreadDetector.detect(heading, 600, 400).cut)
        val columns = IntArray(600 * 400) { -1 }
        for (y in 40 until 360 step 16) {
            for (yy in y until y + 4) for (x in 35..565)
                if (x < 295 || x > 305) columns[yy * 600 + x] = -16777216
        }
        assertNull(SpreadDetector.detect(columns, 600, 400).cut)
    }
    @Test fun portraitBlankAndFullBleedIllustrationAreNotSpreads() {
        assertNull(SpreadDetector.detect(IntArray(300 * 400) { -1 }, 300, 400).cut)
        assertNull(SpreadDetector.detect(IntArray(600 * 400) { -1 }, 600, 400).cut)
        assertNull(SpreadDetector.detect(IntArray(600 * 400) { -12000000 }, 600, 400).cut)
    }
    @Test(expected = IllegalArgumentException::class) fun workIsBoundedToASmallPreview() {
        SpreadDetector.detect(IntArray(641 * 400), 641, 400)
    }
}
