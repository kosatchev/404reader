package app.reader404.reader

import org.junit.Assert.*
import org.junit.Test

class LayoutPinchTest {
    private val strips = PageZoom.stripModes
    private val grids = listOf(2, 3, 4, 5)
    private fun pinch(start: Float = 1f, span: Float = 240f, viewport: Float = 360f,
        continuous: Boolean = true, columns: Int? = null, enabled: List<Int> = grids,
        fit: Float = 1f) = LayoutPinch(start, span, fit, viewport, continuous, strips, enabled, enabled.firstOrNull(), columns)

    @Test fun everyStripAndGridStepRequiresTheSameSixtyFourDpForDifferentStartingSpans() {
        for (span in listOf(160f, 240f, 600f)) for (viewport in listOf(320f, 800f)) {
            for ((start, next) in listOf(1f to PageZoom.Mode.STRIP_70, .7f to PageZoom.Mode.STRIP_50,
                .5f to PageZoom.Mode.STRIP_30, .3f to null)) {
                val p = pinch(start, span, viewport)
                p.update(start * (span - 63) / span)
                assertNull(p.finish(0f))
                p.update(start * (span - 64) / span)
                assertEquals(next?.let { LayoutPinch.Target.Scale(it) } ?: LayoutPinch.Target.Grid(2), p.finish(0f))
                p.update(start)
                assertNull(p.finish(0f)); assertEquals(0f, p.thumbnailProgress, .0001f)
            }
            for (columns in grids) {
                val start = 1f / columns
                val p = pinch(start, span, viewport, columns = columns)
                p.update(start * (span - 63) / span); assertNull(p.finish(0f))
                p.update(start * (span - 64) / span)
                assertEquals(grids.firstOrNull { it > columns }?.let { LayoutPinch.Target.Grid(it) }, p.finish(0f))
                p.update(start * (span + 64) / span)
                assertEquals(grids.lastOrNull { it < columns }?.let { LayoutPinch.Target.Grid(it) }
                    ?: LayoutPinch.Target.Scale(PageZoom.Mode.STRIP_30), p.finish(0f))
            }
        }
    }

    @Test fun pageToGridAndBackUseTheSameDistanceAndHalfRevealIsReversible() {
        val p = pinch(continuous = false)
        p.update(1f - 32f / 240)
        assertEquals(.25f, p.thumbnailProgress, .0001f)
        p.update(.01f)
        assertEquals(.5f, p.thumbnailProgress, 0f)
        assertEquals(LayoutPinch.Target.Grid(2), p.finish(0f))
        p.update(1f - 8f / 240)
        assertEquals(.0625f, p.thumbnailProgress, .0001f)
        assertNull(p.finish(0f))
        p.update(1f)
        assertEquals(0f, p.thumbnailProgress, 0f)
        val exit = pinch(1f / 2, continuous = false, columns = 2)
        exit.update(.5f * (1f + 64f / 240))
        assertEquals(LayoutPinch.Target.Scale(PageZoom.Mode.FIT), exit.finish(0f))
    }

    @Test fun momentumIsBoundedCancelledOrReversedPinchesCannotCommitAndUncheckedStepsAreSkipped() {
        val p = pinch(start = .5f, columns = 2, enabled = listOf(2, 5))
        p.update(.5f * (1f - 48f / 240))
        assertNull(p.finish(0f))
        assertEquals(LayoutPinch.Target.Grid(5), p.finish(1000f))
        assertNull(p.finish(-1000f)); assertNull(p.finish(1000f, cancelled = true))
        p.update(.5f * (1f - 8f / 240)); assertNull(p.finish(10000f))
        p.update(.001f); assertEquals(LayoutPinch.Target.Grid(5), p.finish(0f))
    }

    @Test fun smallWindowsAndSmallSpansRemainReachableWithoutScalingWithLargeDisplays() {
        assertEquals(64f, pinch(viewport = 1600f).threshold, 0f)
        assertEquals(24f, pinch(span = 48f).threshold, 0f)
        assertEquals(25f, pinch(viewport = 100f).threshold, 0f)
        val small = pinch(span = 48f)
        small.update(.5f)
        assertNotNull(small.finish(0f))
    }

    @Test fun entryRemembersAnEnabledGridAndResolvesAColumnCountDisabledSinceTheLastGesture() {
        fun entry(columns: List<Int>, remembered: Int): LayoutPinch.Target? {
            val p = LayoutPinch(1f, 240f, 1f, 360f, false, strips, columns, remembered)
            p.update(.5f)
            return p.finish(0f)
        }
        assertEquals(LayoutPinch.Target.Grid(4), entry(grids, 4))
        assertEquals(LayoutPinch.Target.Grid(2), entry(listOf(2, 5), 3))
        assertNull(entry(emptyList(), 3))
    }

    @Test fun freeZoomStaysProportionalUntilItReachesTheLayoutBoundary() {
        val p = pinch(start = 2f, span = 480f, continuous = false, fit = .8f)
        assertEquals(1.5f, p.update(1.5f), .0001f)
        assertNull(p.finish(0f))
        assertEquals(0f, p.thumbnailProgress, 0f)
        p.update(.8f)
        assertEquals(0f, p.thumbnailProgress, .0001f)
        p.update(.8f - 2f * 64 / 480)
        assertEquals(LayoutPinch.Target.Grid(2), p.finish(0f))
        assertEquals(2.5f, p.update(2.5f), .0001f)
        assertNull(p.finish(0f))
    }
}
