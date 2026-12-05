package app.reader404.reader

import org.junit.Assert.*
import org.junit.Test

class ThumbnailGridTest {
    @Test fun forecastsTheVisibleNeighborsAndBoundsWorkInAHugeCollection() {
        for (columns in 2..6) for (page in listOf(0, 1, 90000, 99999)) {
            val pages = ThumbnailGrid.window(page, 100000, columns, 1920f) { _, _ -> 450f }
            assertTrue(page in pages)
            assertTrue(pages.first >= 0 && pages.last < 100000)
            assertTrue(pages.count() <= ThumbnailGrid.PRELOAD_LIMIT)
            assertEquals(0, pages.first % columns)
        }
        val centered = ThumbnailGrid.window(50, 100000, 3, 1920f) { _, _ -> 450f }
        assertEquals(45, centered.first)
        assertTrue(60 in centered)
        val last = ThumbnailGrid.window(99999, 100000, 3, 1920f) { _, _ -> 450f }
        assertEquals(99999, last.last)
        val tiny = ThumbnailGrid.window(0, 1, 3, 1920f) { _, _ -> 450f }
        assertEquals(0..0, tiny)
        val dense = ThumbnailGrid.window(90000, 100000, 6, 100000f) { _, _ -> 1f }
        assertTrue(dense.count() <= ThumbnailGrid.PRELOAD_LIMIT)
    }

    @Test fun fillsTheViewportAtBothEndsWithoutChangingNaturalColumns() {
        for (columns in 2..6) for (page in listOf(0, 17, 99999)) {
            val position = ThumbnailGrid.position(page, 100000, columns, 1920f) { _, _ -> 450f }
            assertEquals(0, position.first % columns)
            val selectedTop = position.top + (page / columns - position.first / columns) * 450f
            assertTrue(selectedTop >= 0 && selectedTop + 450 <= 1920)
            if (page == 99999) {
                val visibleEnd = position.top + ((99999 / columns - position.first / columns) + 1) * 450f
                assertEquals(1920f, visibleEnd, .001f)
            } else assertEquals(0f, position.top, 0f)
        }
        val short = ThumbnailGrid.position(2, 3, 2, 1920f) { _, _ -> 450f }
        assertEquals(ThumbnailGrid.Position(0, 0f), short)
    }
}
