package app.reader404.reader

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class PageSequenceTest {
    @Test fun projectionAndReverseLookupAgreeAcrossBlockBoundariesAndBothDirections() {
        val random = Random(404)
        for (count in listOf(0, 1, 63, 64, 65, 127, 128, 129, 519)) {
            for (mode in PageSequence.Mode.entries) {
                val whole = BooleanArray(count) { random.nextBoolean() }
                val sequence = PageSequence.create(count, mode) { whole[it] }
                val expected = (0 until count).flatMap { source ->
                    if (mode == PageSequence.Mode.OFF || whole[source]) listOf(PageSequence.Part(source, 0))
                    else (if (mode == PageSequence.Mode.LEFT_FIRST) listOf(1, 2) else listOf(2, 1)).map { PageSequence.Part(source, it) }
                }
                assertEquals(expected.size, sequence.size)
                for ((index, part) in expected.withIndex()) {
                    assertEquals(part, sequence.part(index))
                    assertEquals(index, sequence.index(part.source, part.half))
                }
            }
        }
    }
    @Test fun discoveringAnAnimationDoesNotMutateAnExistingProjectionOrLoseTheCurrentSource() {
        val original = PageSequence.create(130, PageSequence.Mode.RIGHT_FIRST)
        val current = original.part(163)
        val reduced = original.keepingWhole(63).keepingWhole(64)
        assertEquals(260, original.size)
        assertEquals(258, reduced.size)
        assertEquals(current, reduced.part(reduced.index(current.source, current.half)))
        assertEquals(PageSequence.Part(63, 0), reduced.part(reduced.index(63, 2)))
        assertEquals(259, original.keepingWhole(63).size)
    }
    @Test fun tenMillionFilesNeedLessThanTwoMiBAndNoExpandedPageList() {
        val sequence = PageSequence.build(10_000_000, PageSequence.Mode.LEFT_FIRST) {
            it.whole(0); it.whole(4_000_000); it.whole(9_999_999)
        }
        assertTrue(sequence.storageBytes < 2 * 1024 * 1024)
        assertEquals(19_999_997, sequence.size)
        val last = sequence.part(sequence.size - 1)
        assertEquals(PageSequence.Part(9_999_999, 0), last)
        assertEquals(sequence.size - 1, sequence.index(last.source))
    }
    @Test fun asymmetricCutsAndAutomaticWholeDefaultsPreserveCanonicalSides() {
        val empty = PageSequence.build(130, PageSequence.Mode.RIGHT_FIRST) { it.allWhole(); it.split(129) }
        assertEquals(131, empty.size)
        val next = empty.withCut(64, .56f)
        val right = next.part(next.index(64, 2))
        assertEquals(.56f, right.left, .00002f)
        assertEquals(.44f, right.width, .00002f)
        assertEquals(132, next.size)
        assertTrue(empty.isWhole(64))
        assertEquals(.5f, empty.cut(64), .00001f)
    }
    @Test fun sparseBuilderAndSinglePageOverridesPreserveTheReadingOrder() {
        val sequence = PageSequence.build(4, PageSequence.Mode.LEFT_FIRST) { it.whole(0); it.whole(3) }
        assertEquals(listOf(0, 1, 1, 2, 2, 3), (0 until sequence.size).map { sequence.part(it).source })
        val expanded = sequence.withWhole(0, false)
        assertEquals(7, expanded.size)
        assertEquals(PageSequence.Part(0, 2), expanded.part(1))
        assertEquals(6, sequence.size)
    }
}
