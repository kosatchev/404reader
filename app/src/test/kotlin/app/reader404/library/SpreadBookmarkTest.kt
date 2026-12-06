package app.reader404.library

import app.reader404.storage.DocRef
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class SpreadBookmarkTest {
    private lateinit var store: LibraryStore
    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        store = LibraryStore(context)
    }
    @After fun close() { store.close() }
    private fun ref(half: Int, page: Int = 3) = DocRef("content://books/spreads.pdf").apply {
        name = "spreads.pdf"; pdfPage = page; pageHalf = half; pageHalfOrder = if (half == 2) 1 else 0
    }
    @Test fun bookmarksOnBothHalvesAndTheOriginalWholePagePersistIndependently() {
        val whole = store.places.add(ref(0), "Whole", "page", "page", false, 0, 3)
        val left = store.places.add(ref(1), "Left", "page", "page", false, 0, 3)
        val right = store.places.add(ref(2), "Right", "page", "page", false, 0, 3)
        assertEquals(3, store.places.count(ref(0)))
        store.close()
        store = LibraryStore(RuntimeEnvironment.getApplication())
        assertEquals(whole.id, store.places.find(ref(0), "page", false, 0)!!.id)
        assertEquals(left.id, store.places.find(ref(1), "page", false, 0)!!.id)
        assertEquals(right.id, store.places.find(ref(2), "page", false, 0)!!.id)
        assertFalse(left.matches(ref(2), "page", false, 0))
        assertEquals(2, store.places.find(ref(2), "page", false, 0)!!.ref.pageHalf)
    }
    @Test fun textLineBookmarksAlsoDistinguishTheSourcePageAndHalf() {
        val first = store.places.add(ref(1), "Left text", "line", "code", true, 11, 3)
        val second = store.places.add(ref(2), "Right text", "line", "code", true, 11, 3)
        val next = store.places.add(ref(1, 4), "Next page", "line", "code", true, 11, 4)
        assertEquals(first.id, store.places.find(ref(1), "code", true, 11)!!.id)
        assertEquals(second.id, store.places.find(ref(2), "code", true, 11)!!.id)
        assertEquals(next.id, store.places.find(ref(1, 4), "code", true, 11)!!.id)
        assertFalse(first.matches(ref(1, 4), "code", true, 11))
    }
    @Test fun halfBookmarksFollowTheRecordedReadingDirection() {
        val left = ref(1).apply { pageHalfOrder = 1 }
        val right = ref(2).apply { pageHalfOrder = 0 }
        val leftMark = store.places.add(left, "Left", "page", "page", false, 0, 3)
        val rightMark = store.places.add(right, "Right", "page", "page", false, 0, 3)
        assertEquals(listOf(rightMark.id, leftMark.id), store.places.list(left).map { it.id })
    }
}
