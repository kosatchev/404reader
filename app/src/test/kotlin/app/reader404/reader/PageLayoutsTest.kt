package app.reader404.reader

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class PageLayoutsTest {
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("layout-test", 0)

    @Test fun defaultsKeepHalfWidthAndThreeColumnsOutsideDoubleTap() {
        prefs.edit().clear().commit()
        assertEquals(listOf(PageZoom.Mode.STRIP_50), PageLayouts.strips(prefs))
        assertEquals(listOf(3), PageLayouts.columns(prefs))
        assertFalse(PageZoom.configured(prefs).any { it in PageZoom.stripModes })
    }

    @Test fun enabledStripsAreVisitedInBothDirectionsAndPagedReadingIgnoresThem() {
        val strips = PageZoom.stripModes
        assertEquals(PageZoom.Mode.STRIP_70, PageZoom.pinchStop(.7f, 1f, 1f, true, strips))
        assertEquals(PageZoom.Mode.STRIP_50, PageZoom.pinchStop(.5f, 1f, .7f, true, strips))
        assertEquals(PageZoom.Mode.STRIP_30, PageZoom.pinchStop(.3f, 1f, .5f, true, strips))
        assertEquals(PageZoom.Mode.STRIP_50, PageZoom.pinchStop(.5f, 1f, .3f, true, strips))
        assertNull(PageZoom.thumbnailOrigin(1f, .5f, true, strips))
        assertEquals(.3f, PageZoom.thumbnailOrigin(1f, .3f, true, strips)!!, .0001f)
        assertEquals(1f, PageZoom.thumbnailOrigin(1f, 1f, false, strips)!!, .0001f)
        assertEquals(PageZoom.Mode.FIT, PageZoom.pinchStop(.5f, 1f, 1f, false, strips))
    }

    @Test fun thumbnailStepsSkipUncheckedColumnsAndNeverEnterTheDoubleTapCycle() {
        prefs.edit().clear().putString(PageLayouts.KEY, "grid5,grid2,grid4,unknown").commit()
        assertEquals(listOf(2, 4, 5), PageLayouts.columns(prefs))
        assertEquals(4, PageLayouts.adjacentColumns(prefs, 2, false))
        assertEquals(4, PageLayouts.adjacentColumns(prefs, 5, true))
        assertNull(PageLayouts.adjacentColumns(prefs, 2, true))
        assertTrue(PageLayouts.strips(prefs).isEmpty())
        assertEquals(listOf(PageZoom.Mode.FIT, PageZoom.Mode.WIDTH, PageZoom.Mode.WIDTH_2), PageZoom.configured(prefs))
    }

    @Test fun emptyLayoutSelectionIsRetainedWithoutReenablingDefaults() {
        prefs.edit().clear().putString(PageLayouts.KEY, "").commit()
        assertTrue(PageLayouts.selected(prefs).isEmpty())
        assertEquals(.5f, PageZoom.pinchFloor(1f, 1f, true, emptyList()), .0001f)
        assertEquals(1f, PageZoom.thumbnailOrigin(1f, 1f, true, emptyList())!!, .0001f)
    }
}
