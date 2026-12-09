package app.reader404.storage

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class DirectorySourceTest {
    private lateinit var context: Context
    private lateinit var tree: String

    private class Files(context: Context, val gate: CountDownLatch? = null) :
        StorageAccess(context) {
        val scans = AtomicInteger()
        val started = CountDownLatch(1)

        override fun stream(
            tree: String,
            path: String,
            cancel: CancellationSignal,
            visitor: Visitor,
        ) {
            scans.incrementAndGet()
            started.countDown()
            while (gate != null && !gate.await(10, TimeUnit.MILLISECONDS)) cancel.throwIfCanceled()
            repeat(3) { n ->
                visitor.entry(
                    Entry(
                        "Folder $n",
                        "vnd.android.document/directory",
                        Uri.parse("$tree/folder$n"),
                        true,
                    )
                )
            }
            for (n in 1999 downTo 0) {
                cancel.throwIfCanceled()
                visitor.entry(
                    Entry("page$n.jpg", "image/jpeg", Uri.parse("$tree/page$n.jpg"), false)
                )
            }
        }

        override fun open(uri: Uri): java.io.InputStream =
            error("Listing a directory must not decode or open its media")
    }

    @Before
    fun start() {
        context = RuntimeEnvironment.getApplication()
        tree = "file:///directory-source-${UUID.randomUUID()}"
        DirectoryIndex.invalidate()
    }

    @After
    fun stop() {
        DirectoryIndex.invalidate()
    }

    private fun source(scope: CoroutineScope, files: Files, directoriesOnly: Boolean = false) =
        DirectorySource(scope, context, files, tree, "", CompletableDeferred(Unit), directoriesOnly)

    @Test
    fun foldersParticipateInSelectionAndItsCapabilityCounts() = runBlocking {
        val source = source(this, Files(context))
        try {
            assertEquals(2003, source.count(""))
            val folder = source.window("", 0, 3).first { it.row.directory }
            assertEquals(1, source.toggle(folder.row))
            assertEquals(1, source.progress.value.selectedFolders)
            assertTrue(source.window("", 0, 3).first { it.row.uri == folder.row.uri }.selected)
            assertEquals(2003, source.selectAll(""))
            assertEquals(3, source.progress.value.selectedFolders)
            assertEquals(1111, source.selectAll("page1"))
            assertEquals(0, source.progress.value.selectedFolders)
            source.clearSelection()
            assertEquals(0, source.progress.value.selected)
            assertEquals(0, source.progress.value.selectedFolders)
        } finally { source.close() }
    }

    @Test
    fun directoryRowsAreNaturalAndASelectionLeaseOutlivesTheList() = runBlocking {
        val files = Files(context)
        val source = source(this, files)
        var retained: DirectoryIndex? = null
        try {
            assertEquals(2003, source.count(""))
            val rows = source.window("", 3, 12)
            assertEquals((0..11).map { "page$it.jpg" }, rows.map { it.row.name })
            assertEquals(1, source.toggle(rows[2].row))
            assertTrue(source.window("", 3, 12)[2].selected)
            assertEquals(1111, source.selectAll("page1"))
            assertEquals(1111, source.count("page1"))
            source.clearSelection()
            assertEquals(0, source.progress.value.selected)
            retained = source.retainSelection()
            source.close()
            assertTrue(retained.db.isOpen)
            assertEquals(2003, retained.count)
            assertEquals(1, files.scans.get())
        } finally {
            source.close()
            retained?.close()
        }
    }

    @Test
    fun directoryOnlySnapshotsDoNotReplaceTheFullGalleryIndex() = runBlocking {
        val files = Files(context)
        val directories = source(this, files, true)
        val all = source(this, files)
        try {
            assertEquals(3, directories.count(""))
            assertTrue(directories.window("", 0, 64).all { it.row.directory })
            val cached = DirectoryIndex.cached(tree, "")
            try {
                assertNull(cached)
            } finally {
                cached?.close()
            }
            assertEquals(2003, all.count(""))
            assertEquals("page0.jpg", all.window("", 3, 1).single().row.name)
            assertEquals(2, files.scans.get())
        } finally {
            directories.close()
            all.close()
        }
    }

    @Test
    fun changingTheFilterWhileScanningDoesNotRestartEnumeration() = runBlocking {
        val gate = CountDownLatch(1)
        val files = Files(context, gate)
        val source = source(this, files)
        try {
            val obsolete = async { source.count("page1") }
            withTimeout(5000) { while (files.started.count != 0L) delay(1) }
            obsolete.cancelAndJoin()
            val current = async { source.count("page11") }
            gate.countDown()
            assertEquals(111, withTimeout(5000) { current.await() })
            assertEquals(1, files.scans.get())
            assertTrue(source.progress.value.indexed)
        } finally {
            gate.countDown()
            source.close()
        }
    }
}
