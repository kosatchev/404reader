package app.reader404.reader

import app.reader404.library.DocumentSnapshot
import app.reader404.storage.DocRef

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class DocumentLocationsTest {
    private fun snapshot(uri: String, page: Int = 0) =
        DocumentSnapshot.capture(
            DocRef(uri).apply {
                name = uri.substringAfterLast('/')
                pdfPage = page
                bookAnchor = "19"
                bookOffset = .4f
            }
        )

    @Test
    fun jumpHistoryIsBoundedAndReleasesDiscardedLocations() {
        val locations = DocumentLocations()
        val leases = mutableListOf<DocumentLocations.Lease>()
        val route = DocumentRoute {
            locations.attach(DocumentSnapshot.capture(it)).also(leases::add)
        }
        repeat(300) { route.accept(snapshot("file:///book.pdf", it).restore(), true) }
        assertEquals(128, route.entries.size)
        assertEquals(172, route.entries.first().pdfPage)
        assertEquals(299, route.entries.last().pdfPage)
        assertFalse(route.canMove(1))
        assertTrue(leases.take(172).all { it.released.get() })
        route.close()
        assertTrue(leases.all { it.released.get() })
    }

    @Test
    fun aRepeatedJumpKeepsForwardHistoryAndANewJumpReplacesItsBranch() {
        val locations = DocumentLocations()
        val route = DocumentRoute { locations.attach(DocumentSnapshot.capture(it)) }
        repeat(3) { route.accept(snapshot("file:///book.pdf", it).restore(), true) }
        route.index = 1
        route.accept(route.entries[1].copy(), true)
        assertEquals(3, route.entries.size)
        assertTrue(route.canMove(1))
        route.accept(snapshot("file:///book.pdf", 7).restore(), true)
        assertEquals(3, route.entries.size)
        assertEquals(7, route.entries.last().pdfPage)
        assertFalse(route.canMove(1))
        route.close()
    }

    @Test
    fun navigationFollowsMovesAndKeepsANewDocumentAtTheReusedPathIndependent() {
        val locations = DocumentLocations()
        val route = DocumentRoute { locations.attach(DocumentSnapshot.capture(it)) }
        route.accept(snapshot("file:///a.pdf", 7).restore(), true)
        locations.relocate("file:///a.pdf", snapshot("file:///b.pdf"))
        route.accept(snapshot("file:///a.pdf", 1).restore(), true)
        locations.relocate("file:///b.pdf", snapshot("file:///c.pdf"))
        assertEquals("file:///c.pdf", route.entries[0].uri)
        assertEquals(7, route.entries[0].pdfPage)
        assertEquals("file:///a.pdf", route.entries[1].uri)
        assertEquals(1, route.entries[1].pdfPage)
        val state = android.os.Bundle()
        route.save(state)
        assertEquals(
            "file:///c.pdf",
            org.json.JSONArray(state.getString("route")).getJSONObject(0).getString("uri"),
        )
        route.close()
    }

    @Test
    fun anAcceptedWriteKeepsTheIdentityAfterItsUiOwnerClosesAndUsesTheMovedLocation() {
        val locations = DocumentLocations()
        val position = snapshot("file:///old/book.epub", 3)
        val owner = locations.attach(position)
        val queuedWrite = owner.retain()
        owner.close()
        owner.close()
        locations.relocate("file:///old/book.epub", snapshot("file:///new/book.epub"))
        val moved = queuedWrite.apply(position).restore()
        assertEquals("file:///new/book.epub", moved.uri)
        assertEquals(3, moved.pdfPage)
        assertEquals("19", moved.bookAnchor)
        assertEquals(.4f, moved.bookOffset)
        queuedWrite.close()
        assertThrows(IllegalStateException::class.java) { queuedWrite.retain() }
    }

    @Test
    fun aNewFileAtTheOldPathDoesNotInheritThePreviousDocumentsIdentity() {
        val locations = DocumentLocations()
        val oldPosition = snapshot("file:///a.pdf", 4)
        val old = locations.attach(oldPosition)
        locations.relocate("file:///a.pdf", snapshot("file:///b.pdf"))
        val replacement = locations.attach(snapshot("file:///a.pdf", 0))
        locations.relocate("file:///b.pdf", snapshot("file:///c.pdf"))
        assertEquals("file:///c.pdf", old.apply(oldPosition).restore().uri)
        assertEquals("file:///a.pdf", replacement.apply(snapshot("file:///a.pdf")).restore().uri)
        old.close()
        replacement.close()
    }

    @Test
    fun allLiveReferencesFollowMovesBackToTheOriginalPathWithoutCreatingRedirectCycles() {
        val locations = DocumentLocations()
        val original = snapshot("file:///a.rtf")
        val reader = locations.attach(original)
        val history = locations.attach(original)
        locations.relocate("file:///a.rtf", snapshot("file:///b.rtf"))
        locations.relocate("file:///b.rtf", snapshot("file:///a.rtf"))
        assertEquals("file:///a.rtf", reader.apply(original).restore().uri)
        assertEquals("file:///a.rtf", history.apply(original).restore().uri)
        reader.close()
        history.close()
    }

    @Test
    fun anUnmovedIdentityPreservesMetadataResolvedByTheLoaderOrDatabase() {
        val locations = DocumentLocations()
        val minimal = DocumentSnapshot.capture(DocRef("content://docs/document/book"))
        val identity = locations.attach(minimal)
        val loaded =
            minimal.restore().apply {
                name = "Granted book.epub"
                tree = "content://docs/tree/root"
                path = "books/book.epub"
            }
        val snapshot = DocumentSnapshot.capture(loaded)
        assertSame(snapshot, identity.apply(snapshot))
        identity.close()
    }

    @Test
    fun contentChangesReachOnlyLiveLeasesAndFollowProviderReplacementIds() {
        val locations = DocumentLocations()
        val position = snapshot("content://docs/document/old", 7)
        val owner = locations.attach(position)
        val retained = owner.retain()
        val other = locations.attach(snapshot("file:///other.pdf"))
        locations.contentChanged("content://docs/document/old", "content://docs/document/new")
        assertEquals(1L, owner.contentVersion)
        assertEquals(1L, retained.contentVersion)
        assertEquals(0L, other.contentVersion)
        val next = owner.apply(position).restore()
        assertEquals("content://docs/document/new", next.uri)
        assertEquals(7, next.pdfPage)
        owner.close()
        locations.contentChanged(next.uri)
        assertEquals(2L, retained.contentVersion)
        retained.close(); other.close()
        locations.contentChanged(next.uri)
        // A newly attached reader starts a fresh read; there is no retained invalidation history.
        locations.attach(snapshot(next.uri)).use { assertEquals(0L, it.contentVersion) }
    }
}
