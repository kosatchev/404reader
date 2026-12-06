package app.reader404.ui

import android.graphics.RectF
import app.reader404.reader.ThumbnailGrid
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ThumbnailReflowTest {
    private fun scene(columns: Int, count: Int, page: Int, centre: Float): ThumbnailReflow.Scene {
        val width = 480f / columns
        val height = width * 1.25f
        return ThumbnailReflow.Scene(columns, count, page, centre - height / 2, 800f, 0f, -8f,
            { p -> ThumbnailTransition.Cell(p, RectF(p % columns * width, 0f, (p % columns + 1) * width, height)) },
            { _, _ -> height + 8f })
    }

    @Test fun theWholeGridMovesWithThePinchAndCanReturnExactlyToItsStartingPositions() {
        val motion = ThumbnailReflow(44, 3, listOf(2, 3, 4, 5)) { scene(it, 1000, 44, 390f) }
        motion.update(0f)
        val original = motion.frames().associateBy { it.page }
        motion.update(.6f)
        val moved = motion.frames().associateBy { it.page }
        assertTrue(original.keys.count { moved[it]?.frame != original[it]!!.frame } > 3)
        assertTrue(moved.getValue(44).frame.width() < original.getValue(44).frame.width())
        assertEquals(390f, moved.getValue(44).frame.centerY(), .001f)
        motion.update(0f)
        assertEquals(original, motion.frames().associateBy { it.page })
        motion.update(-.6f)
        assertTrue(motion.frames().first { it.page == 44 }.frame.width() > original.getValue(44).frame.width())
    }

    @Test fun disabledColumnCountsAreSkippedWithoutIntroducingAnIntermediateLayout() {
        val created = mutableSetOf<Int>()
        val motion = ThumbnailReflow(44, 2, listOf(2, 5)) { created.add(it); scene(it, 1000, 44, 390f) }
        motion.update(0f)
        motion.move(3.5f)
        assertEquals(setOf(2, 5), created)
        assertEquals(5, motion.nearest())
        motion.move(5f)
        for (cell in motion.frames()) assertEquals((cell.page % 5 + .5f) * 96, cell.frame.centerX(), .001f)
    }

    @Test fun onePinchStaysBetweenTheStartingGridAndItsEnabledNeighbours() {
        for (enabled in listOf(listOf(2, 3, 4, 5), listOf(2, 4, 5), listOf(2, 5))) {
            for ((position, start) in enabled.withIndex()) {
                val motion = ThumbnailReflow(44, start, enabled) { scene(it, 1000, 44, 390f) }
                motion.update(100f)
                assertEquals(enabled[minOf(position + 1, enabled.lastIndex)], motion.nearest())
                motion.update(-100f)
                assertEquals(enabled[maxOf(0, position - 1)], motion.nearest())
                motion.update(0f)
                assertEquals(start, motion.nearest())
            }
        }
    }

    @Test fun neitherCollectionBoundaryIntroducesWholeEmptyRows() {
        for (columns in 2..5) for (page in listOf(0, 1, 133, 136)) {
            val scene = scene(columns, 137, page, 390f)
            assertTrue(scene.visible.isNotEmpty())
            if (page < 2) assertEquals(0f, scene.cell(0).frame.top, .001f)
            else if (page == 136) assertEquals(800f, scene.cell(136).frame.bottom, .001f)
            else assertTrue(scene.cell(136).frame.bottom >= 799.999f)
            val pages = scene.visible.map { it.page }
            assertEquals((pages.first()..pages.last()).toList(), pages)
            assertEquals(pages.distinct(), pages)
        }
        assertEquals(0f, scene(5, 1, 0, 390f).cell(0).frame.top, 0f)
    }

    @Test fun geometryAndDemandStayBoundedForTenMillionItemsAndRepeatedDirectionChanges() {
        var measured = 0
        val page = 5_000_003
        val motion = ThumbnailReflow(page, 3, listOf(2, 3, 4, 5)) {
            measured++
            val c = it; val width = 480f / c; val height = width * 1.25f
            ThumbnailReflow.Scene(c, 10_000_000, page, 390 - height / 2, 800f, 0f, -8f,
                { p -> measured++; ThumbnailTransition.Cell(p, RectF(p % c * width, 0f, (p % c + 1) * width, height)) },
                { _, _ -> measured++; height + 8 })
        }
        repeat(200) { i ->
            motion.move(2f + i % 31 / 10f)
            assertTrue(motion.pages().size <= ThumbnailGrid.PRELOAD_LIMIT * 2)
            assertEquals(motion.pages().distinct(), motion.pages())
            assertTrue(motion.pages().all { kotlin.math.abs(it - page) < 256 })
        }
        assertTrue("Measured $measured local cells/rows", measured < 2000)
    }

    @Test fun denserLayoutsThatFitTheEntireCollectionStayAtTheTopEvenWithALowAnchor() {
        for (columns in 2..5) for (count in 2..12) for (page in 0 until count) {
            val height = 480f / columns * 1.25f
            val total = ((count + columns - 1) / columns) * (height + 8) - 8
            if (total <= 800f) {
                val layout=scene(columns,count,page,20f)
                assertEquals("columns=$columns count=$count page=$page",0f,layout.cell(0).frame.top,.001f)
                assertEquals(count,layout.visible.size)
            }
        }
    }
}
