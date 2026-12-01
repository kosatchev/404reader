package app.reader404.storage

import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryRepository
import app.reader404.library.LibraryStore

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class FolderGrantTest {
    @Test
    fun acceptedFolderIsCommittedEvenWhenItsUiOwnerHasGone() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val library = LibraryRepository(LibraryStore(context))
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val grant =
            FolderGrant(StorageAccess(context), library) { _, _ ->
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                "Reader shelf" to null
            }
        try {
            grant.accept("file:///grant-close", null, null)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            grant.close()
            release.countDown()
            withTimeout(5000) { grant.awaitClosed() }
            assertEquals("Reader shelf", library.folderName("file:///grant-close"))
            assertNull(grant.changes.value)
        } finally {
            release.countDown()
            grant.close()
            grant.awaitClosed()
            library.close()
            library.awaitClosed()
        }
    }

    @Test
    fun completedResultWaitsForANewUiCollectorAndIsDeliveredOnce() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val library = LibraryRepository(LibraryStore(context))
        val grant =
            FolderGrant(StorageAccess(context), library) { _, document ->
                "Reader shelf" to document?.name
            }
        try {
            val document = DocRef("file:///shelf/book.epub").apply { name = "book.epub" }
            val snapshot = DocumentSnapshot.capture(document)
            val identity = library.locations.attach(snapshot)
            grant.accept("file:///shelf", snapshot, identity)
            identity.close()
            withTimeout(5000) { while (grant.changes.value == null) delay(10) }
            val replay = requireNotNull(grant.changes.value)
            assertEquals("Reader shelf", library.folderName(replay.uri))
            assertEquals("book.epub", replay.path)
            assertEquals(document.id(), replay.document!!.restore().id())
            grant.acknowledge(replay.token)
            assertNull(grant.changes.value)
        } finally {
            grant.close()
            grant.awaitClosed()
            library.close()
            library.awaitClosed()
        }
    }
}
