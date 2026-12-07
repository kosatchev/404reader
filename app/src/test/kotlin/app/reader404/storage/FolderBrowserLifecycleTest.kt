package app.reader404.storage

import app.reader404.library.LibraryRepository
import app.reader404.library.LibraryStore
import app.reader404.library.WindowedTree
import android.net.Uri
import android.os.CancellationSignal
import androidx.lifecycle.SavedStateHandle
import java.io.File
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
internal class FolderBrowserLifecycleTest {
    private suspend fun ready(tree: WindowedTree<FolderRow>, count: Int) {
        withTimeout(7000) {
            while (tree.rows.changes.value.let { it.loading || it.count != count || it.row(count - 1) == null }) delay(5)
        }
    }

    @Test fun rapidReopeningRetiresOldRowsAndClosesAllOfTheirDirectoryIndexes() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        val library = LibraryRepository(LibraryStore(context))
        val browser = FolderBrowser(this, context, library, SavedStateHandle(), CompletableDeferred(Unit), true)
        val storage = StorageAccess(context)
        val root = File(context.filesDir, "reopen-${System.nanoTime()}").apply { mkdirs() }
        File(root, "Child").mkdir()
        val indexes = mutableListOf<DirectoryIndex>()
        try {
            library.addFolder(Uri.fromFile(root).toString(), "Root")
            repeat(5) {
                val tree = browser.tree(storage, "")
                ready(tree, 1)
                val row = requireNotNull(tree.rows.changes.value.row(0))
                assertTrue(tree.toggle(row))
                ready(tree, 2)
                val directory = requireNotNull((tree.childSource(row.key) as FolderBrowser.TreeBranch).page.directory)
                val index = directory.retainSelection()
                indexes.add(index)
                index.close() // Release only this test's lease; the browser still owns its index.
                browser.close()
                assertNull(browser.current)
                assertEquals(0, browser.selectedCount.value)
                assertNull(tree.source(row))
            }
            browser.awaitClosed()
            assertEquals(5, indexes.size)
            assertTrue(indexes.all { !it.db.isOpen && it.owners.get() == 0 && !it.file.exists() })
        } finally {
            browser.close(); browser.awaitClosed(); library.close(); root.deleteRecursively()
        }
    }

    @Test fun reopeningDoesNotLoseTheCleanupOfAnOldUninterruptibleProviderScan() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        val library = LibraryRepository(LibraryStore(context))
        val browser = FolderBrowser(this, context, library, SavedStateHandle(), CompletableDeferred(Unit), true)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val storage = object : StorageAccess(context) {
            override fun stream(tree: String, path: String, cancel: CancellationSignal, visitor: Visitor) {
                started.countDown()
                while (true) try {
                    if (release.await(5, TimeUnit.SECONDS)) break
                } catch (_: InterruptedException) {}
                cancel.throwIfCanceled()
                visitor.entry(Entry("Child", android.provider.DocumentsContract.Document.MIME_TYPE_DIR,
                    Uri.parse("$tree/Child"), true))
            }
        }
        try {
            library.addFolder("content://retired-provider/tree/root", "Root")
            val old = browser.tree(storage, "")
            ready(old, 1)
            old.toggle(requireNotNull(old.rows.changes.value.row(0)))
            withTimeout(7000) { while (started.count != 0L) delay(5) }
            browser.close()
            val closing = async { browser.awaitClosed() }
            yield()
            assertFalse(closing.isCompleted)
            val next = browser.tree(storage, "")
            ready(next, 1)
            assertEquals("Root", next.rows.changes.value.row(0)!!.value.title)
            browser.close()
            release.countDown()
            withTimeout(7000) { closing.await(); browser.awaitClosed() }
            assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("directory-index-") })
        } finally {
            release.countDown(); browser.close(); browser.awaitClosed(); library.close()
        }
    }
}
