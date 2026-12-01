package app.reader404.library

import app.reader404.storage.DocRef

import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class BookmarkPagingTest {
    private lateinit var store: LibraryStore

    private fun book() =
        DocRef("file:///paging.epub").apply {
            name = "paging.epub"
            title = "Reading order"
        }

    @Before
    fun start() {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        store = LibraryStore(context)
    }

    @After
    fun stop() {
        store.close()
    }

    @Test
    fun boundedWindowsHaveNoGapsAndFollowTheChapterAndParagraphOrder() {
        val ref = book()
        repeat(520) { n ->
            val i = 519 - n
            ref.chmPath = "/chapter-${i / 130}.html"
            ref.bookAnchor = (i % 130 + 1).toString()
            ref.y = i * 32f
            store.places.add(ref, "Место $i", "Глава ${i / 130}", "text", false, 0, i / 130)
        }
        assertEquals(520, store.places.count(ref, ""))
        assertEquals(128, store.places.window(ref, "", 0, 100000).size)
        val all = (0 until 520 step 64).flatMap { store.places.window(ref, "", it, 64) }
        assertEquals((0 until 520).map { "Место $it" }, all.map { it.title })
        assertEquals(520, all.map { it.id }.toSet().size)
        assertEquals(130, store.places.count(ref, "ГЛАВА 3"))
        assertEquals(11, store.places.window(ref, "место 51", 0, 128).size)
        assertEquals(0, store.places.count(ref, "%_"))
        val mark = all[200]
        store.places.rename(mark.id, "100%_готово")
        assertEquals(listOf(mark.id), store.places.window(ref, "%_", 0, 64).map { it.id })
        val moved =
            ref.copy().apply {
                uri = "file:///moved.epub"
                name = "moved.epub"
            }
        store.relocate(ref.uri, moved)
        assertEquals(moved.id(), store.places.window(moved, "%_", 0, 64).single().ref.id())
        assertEquals(0, store.places.count(ref, ""))
    }

    @Test
    fun mixedKnownAndUnknownChapterNumbersHaveATransitiveOrder() {
        fun mark(id: String, chapter: String, sequence: Int) =
            ReadingBookmark(
                id,
                book().apply {
                    chmPath = chapter
                    bookAnchor = "1"
                },
                id,
                "",
                "text",
                false,
                0,
                sequence,
                0,
            )
        val first = mark("first", "/z.html", 0)
        val second = mark("second", "/a.html", 1)
        val unknown = mark("unknown", "/m.html", -1)
        assertTrue(BookmarkStore.compare(first, second) < 0)
        assertTrue(BookmarkStore.compare(second, unknown) < 0)
        assertTrue(BookmarkStore.compare(first, unknown) < 0)
        listOf(unknown, second, first).forEach { BookmarkStore.write(store.writableDatabase, it) }
        assertEquals(
            listOf("first", "second", "unknown"),
            store.places.window(book(), "", 0, 64).map { it.id },
        )
    }

    @Test
    fun indexedDeduplicationStillUsesLineAnchorAndTimestampTolerances() {
        val ref =
            book().apply {
                chmPath = "/chapter.html"
                bookAnchor = "1"
                codeY = 700f
            }
        val line = store.places.add(ref, "Line 11", "", "code", true, 11, 0)
        ref.codeY = 900f
        ref.bookAnchor = "99"
        assertEquals(line.id, store.places.add(ref, "same line", "", "code", true, 11, 0).id)
        assertNotEquals(line.id, store.places.add(ref, "Line 12", "", "code", true, 12, 0).id)
        ref.bookOffset = .3f
        val paragraph = store.places.add(ref, "Paragraph", "", "text", false, 0, 0)
        ref.bookOffset = .309f
        assertEquals(paragraph.id, store.places.find(ref, "text", false, 0)?.id)
        ref.bookOffset = .32f
        assertNull(store.places.find(ref, "text", false, 0))
        val video =
            DocRef("file:///clip.mp4").apply {
                name = "clip.mp4"
                videoPosition = 1000
            }
        val point = store.places.add(video, "First moment", "", "media", false, 0, 0)
        video.videoPosition = 1999
        assertEquals(point.id, store.places.find(video, "media", false, 0)?.id)
        video.videoPosition = 2000
        assertNull(store.places.find(video, "media", false, 0))
    }

    @Test
    fun indexedNeighboursAndRanksFollowTheSameOrderAsBoundedWindows() {
        val ref = book()
        repeat(520) { n ->
            ref.pdfPage = n
            store.places.add(ref, "Page $n", "", "page", false, 0, n)
        }
        val all = (0 until 520 step 64).flatMap { store.places.window(ref, "", it, 64) }
        for (i in listOf(0, 1, 63, 64, 129, 300, 518, 519)) {
            val current = all[i]
            val navigation = store.places.navigation(current)
            assertEquals(all.getOrNull(i - 1)?.id, navigation.previous?.id)
            assertEquals(all.getOrNull(i + 1)?.id, navigation.next?.id)
            assertEquals(current.id, navigation.current?.id)
            assertEquals(i + 1, navigation.rank)
            assertEquals(520, navigation.total)
        }
    }

    @Test
    fun neighboursSkipEqualPositionsWithoutInventingUuidOrderingForAnUnmarkedPosition() {
        val ref = book().apply { chmPath = "/chapter.html" }
        val first = store.places.add(ref.apply { bookAnchor = "2" }, "Two", "", "text", false, 0, 0)
        val last =
            store.places.add(ref.apply { bookAnchor = "11" }, "Eleven", "", "text", false, 0, 0)
        val between =
            ReadingBookmark(
                "",
                ref.copy().apply { bookAnchor = "7" },
                "",
                "",
                "text",
                false,
                0,
                0,
                0,
            )
        val navigation = store.places.navigation(between)
        assertEquals(first.id, navigation.previous?.id)
        assertEquals(last.id, navigation.next?.id)
        assertNull(navigation.current)
        assertEquals(0, navigation.rank)
        assertEquals(2, navigation.total)
    }

    @Test
    fun neighbourMatchingUsesSourceLinesAndMediaTimestampTolerance() {
        val ref = book().apply { chmPath = "/code.json" }
        val first = store.places.add(ref.apply { codeY = 100f }, "Line 2", "", "code", true, 2, 0)
        val last = store.places.add(ref.apply { codeY = 400f }, "Line 11", "", "code", true, 11, 0)
        val current = first.copy(ref = first.ref.copy().apply { codeY = 500f })
        assertEquals(last.id, store.places.navigation(current).next?.id)
        val media = DocRef("file:///video.mp4").apply { videoPosition = 5000 }
        val clip = store.places.add(media, "Five seconds", "", "media", false, 0, 0)
        val near = clip.copy(ref = clip.ref.copy().apply { videoPosition = 5500 })
        assertEquals(clip.id, store.places.navigation(near).current?.id)
        assertNull(store.places.navigation(near).next)
    }
}
