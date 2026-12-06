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
        assertTrue(PageLayouts.strips(prefs).isEmpty())
        assertTrue(PageLayouts.columns(prefs).isEmpty())
    }
}
