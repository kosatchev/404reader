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
internal class LibraryRelocationTest {
    private lateinit var store: LibraryStore

    @Before fun start() {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        store = LibraryStore(context)
    }

    @After fun stop() { store.close() }

    private fun book(uri: String = "content://docs/document/book") = DocRef(uri).apply {
        tree = "content://docs/tree/root"
        path = "books/before.epub"
        name = "before.epub"
        mime = "application/epub+zip"
        title = "Reading copy"
        author = "Author"
        cover = "cover.png"
        fragment = "p23"
        chmPath = "/two.xhtml"
        bookAnchor = "paragraph23"
        bookOffset = .4f
        bookProgress = .6f
        x = 8f
        y = 900f
        codeY = 33f
        pdfPage = 2
        pageHalf = 1
        pageHalfOrder = 0
        videoPosition = 1200
        pdfZoom = 2f
        pdfOffset = .3f
        pdfX = .25f
        pageZoomMode = "width2"
        progressUpdatedAt = 123456
    }

    private fun destination(ref: DocRef, name: String, uri: String = ref.uri) = DocRef(uri).apply {
        tree = ref.tree
        path = "books/$name"
        this.name = name
    }

    private fun assertPreserved(before: DocRef, after: DocRef) {
        val expected = before.json()
        val actual = after.json()
        for (key in listOf("uri", "tree", "path", "name")) {
            expected.remove(key)
            actual.remove(key)
        }
        assertEquals("Relocation changes location, not reading data or metadata", expected.toString(), actual.toString())
    }

    private fun seed(ref: DocRef): ReadingBookmark {
        store.save(ref.copy().apply { chmPath = "/one.xhtml"; bookAnchor = "p5"; y = 100f })
        store.visited(ref)
        return store.places.add(ref, "A paragraph", "Details", "text", false, 0, 20)
    }

    private fun assertRelated(ref: DocRef, mark: ReadingBookmark, visitTime: Long) {
        assertEquals(visitTime, store.historyTime(ref.id()))
        assertEquals(listOf(ref.id()), store.documents(true).map { it.id() })
        val retained = store.places.list(ref).single()
        assertEquals(mark.id, retained.id)
        assertEquals(mark.created, retained.created)
        assertEquals(mark.ref.bookAnchor, retained.ref.bookAnchor)
        assertEquals(ref.path, retained.ref.path)
        assertEquals(ref.name, retained.ref.name)
        assertEquals("p5", store.chapter(ref, "/one.xhtml")!!.bookAnchor)
        assertEquals(100f, store.chapter(ref, "/one.xhtml")!!.y, 0f)
        assertEquals("paragraph23", store.chapter(ref, "/two.xhtml")!!.bookAnchor)
    }

    @Test fun anUnchangedNamePreservesAllReadingDataAndRelatedRecords() {
        val original = book()
        val mark = seed(original)
        val time = store.historyTime(original.id())
        repeat(2) { store.relocate(original.uri, destination(original, original.name)) }
        val after = requireNotNull(store.get(original.id()))
        assertPreserved(original, after)
        assertRelated(after, mark, time)
    }

    @Test fun aStableProviderIdKeepsReadingDataWhileUpdatingTheNameAndPath() {
        val original = book()
        val mark = seed(original)
        val time = store.historyTime(original.id())
        val next = destination(original, "after.epub")
        store.relocate(original.uri, next)
        val after = requireNotNull(store.get(original.id()))
        assertEquals(next.uri, after.uri)
        assertEquals("after.epub", after.name)
        assertEquals("books/after.epub", after.path)
        assertPreserved(original, after)
        assertRelated(after, mark, time)
    }

    @Test fun changingTheUriStillTransfersAllReadingDataAndRelatedRecords() {
        val original = book("file:///books/before.epub")
        val mark = seed(original)
        val time = store.historyTime(original.id())
        val next = destination(original, "after.epub", "file:///books/after.epub")
        store.relocate(original.uri, next)
        assertNull(store.get(original.id()))
        val after = requireNotNull(store.get(next.id()))
        assertPreserved(original, after)
        assertRelated(after, mark, time)
        assertNull(store.chapter(original, "/one.xhtml"))
        assertTrue(store.places.list(original).isEmpty())
    }

    @Test fun anUnknownDocumentAtTheSameIdKeepsTheSuppliedState() {
        val supplied = book()
        store.relocate(supplied.uri, supplied)
        assertEquals(supplied.json().toString(), requireNotNull(store.get(supplied.id())).json().toString())
        assertEquals(0, store.historyTime(supplied.id()))
        assertTrue(store.places.list(supplied).isEmpty())
    }

    @Test fun aPreviouslyClearedPositionIsNotRestoredFromAnOldRenameSnapshot() {
        val original = book()
        seed(original)
        store.clearProgress(original.id())
        val cleared = requireNotNull(store.get(original.id()))
        store.relocate(original.uri, original.copy().apply { name = "after.epub"; path = "books/after.epub" })
        val after = requireNotNull(store.get(original.id()))
        assertPreserved(cleared, after)
        assertTrue(store.places.contains(after))
        assertNull(store.chapter(after, "/one.xhtml"))
    }
}
