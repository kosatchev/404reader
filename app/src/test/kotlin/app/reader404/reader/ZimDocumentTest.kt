package app.reader404.reader

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryStore
import app.reader404.storage.DocRef
import app.reader404.storage.StorageAccess
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.ClosedChannelException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class ZimDocumentTest {
    private val context = RuntimeEnvironment.getApplication()
    private val store = LibraryStore(context)
    private val file = File.createTempFile("reader-", ".zim", context.cacheDir)
    private val uri = Uri.parse("content://reader404.test.zim/document/archive")
    private val ref = DocRef(uri.toString()).apply { name = "sample.zim" }
    private val descriptors = mutableListOf<FileDescriptor>()
    private val html = "<p>Привет</p>"

    @After
    fun cleanup() {
        store.close()
        file.delete()
        assertTrue("Source descriptor leaked", descriptors.none { it.valid() })
    }

    private fun loader(storage: StorageAccess = StorageAccess(context)) =
        DocumentLoader(context, storage, store, { _, _ -> error("Unexpected PDF") })

    private fun asset(start: Long = 0, length: Long = AssetFileDescriptor.UNKNOWN_LENGTH): AssetFileDescriptor {
        val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        descriptors.add(fd.fileDescriptor)
        return AssetFileDescriptor(fd, start, length)
    }

    private open inner class Source : StorageAccess(context) {
        @Volatile var granted = true
        override fun hasReadGrant(uri: Uri) = granted
        override fun openAsset(uri: Uri, cancel: CancellationSignal) = asset()
        override fun open(uri: Uri): Nothing = error("Unexpected stream copy")
    }

    // Opaque document IDs, reverse listing, unequal ranges in the same backing file.
    private open inner class Split : Source() {
        private val folder = "content://reader404.test.zim/tree/folder"
        private val cuts = listOf(0L, 3L, 76L, 134L, 151L, 520L, file.length() - 9, file.length())
        val parts = cuts.zipWithNext().indices.map { i ->
            Entry("Atlas.zima${'a' + i}", "", Uri.parse("$folder/document/id-${97 - i}"), false)
        }
        val first = DocRef(parts.first().uri.toString()).apply {
            tree = folder
            name = parts.first().name
            path = "books/$name"
            remember(tree, path, parts.first().uri)
        }
        var omit: Int? = null
        var changed = false
        var visits = 0

        override fun stream(tree: String, path: String, cancel: CancellationSignal, visitor: Visitor) {
            assertEquals(folder, tree)
            assertEquals("books", path)
            visits++
            visitor.entry(Entry("other.zimab", "", uri, false))
            visitor.entry(Entry("Atlas.zimah", "", uri, true))
            for (i in parts.indices.reversed()) if (i != omit) visitor.entry(parts[i])
        }

        override fun openAsset(uri: Uri, cancel: CancellationSignal): AssetFileDescriptor {
            val i = parts.indexOfFirst { it.uri == uri }
            check(i >= 0)
            val shift = if (changed && i == 0) 1L else 0L
            assertTrue(descriptors.count { it.valid() } < 4)
            return asset(cuts[i] + shift, cuts[i + 1] - cuts[i])
        }
    }

    @Test
    fun splitTreeReadsAcrossAssetOffsetsAndReleasesEvictedDescriptors() = runBlocking {
        fixture()
        val storage = Split()
        val prepared = loader(storage).prepare(storage.first, 1, null)
        try {
            val zim = requireNotNull(prepared.zim)
            assertEquals(storage.first.id(), prepared.ref.id())
            assertEquals("C/main.html", prepared.ref.chmPath)
            assertEquals(file.length(), zim.version.length)
            assertNull(prepared.cache)
            assertTrue(zim.verifyChecksum())
            (0..5).map { async(Dispatchers.IO) {
                repeat(6) {
                    requireNotNull(zim.resource('C', "alias", 128)).use {
                        assertEquals(html, it.readBytes().decodeToString())
                    }
                }
            } }.awaitAll()
            assertEquals(1, storage.visits)
            assertTrue(descriptors.size > storage.parts.size)
        } finally {
            prepared.discard()
        }
        assertTrue(descriptors.none { it.valid() })
    }

    @Test
    fun splitArchiveRequiresFolderAndEverySiblingInSequence() {
        fixture()
        val storage = Split()
        val loader = loader(storage)
        fun reject(ref: DocRef, reason: String) {
            assertEquals(reason, assertThrows(IOException::class.java) {
                loader.prepare(ref, 1, null)
            }.message)
            assertTrue(descriptors.none { it.valid() })
        }
        reject(storage.first.copy().apply { tree = ""; path = "" }, "zim_folder")
        reject(storage.first.copy().apply { name = "Atlas.zimab"; mime = "application/x-zim" }, "zim_first")
        assertEquals(0, storage.visits)
        for (i in listOf(0, 3, storage.parts.lastIndex)) {
            storage.omit = i
            reject(storage.first, "zim_parts")
        }
    }

    @Test
    fun splitSourceRejectsAReopenedAssetAtADifferentOffset() = runBlocking {
        fixture()
        val storage = Split()
        val zim = requireNotNull(loader(storage).prepareZim(storage.first).zim)
        storage.changed = true
        val failure = runCatching { zim.verifyChecksum() }.exceptionOrNull()
        assertEquals("zim_changed", failure?.message)
        assertThrows(ClosedChannelException::class.java) { zim.mainPage() }
        assertTrue(descriptors.none { it.valid() })
    }

    @Test
    fun revokingTheTreeReleasesAllOpenPartsAndStreams() = runBlocking {
        fixture()
        val storage = Split()
        val zim = requireNotNull(loader(storage).prepareZim(storage.first).zim)
        val held = requireNotNull(zim.resource('C', "alias", 128))
        storage.granted = false
        assertThrows(SecurityException::class.java) { held.read() }
        assertThrows(ClosedChannelException::class.java) { zim.mainPage() }
        assertTrue(descriptors.none { it.valid() })
    }

    @Test
    fun cancelDuringFifthPartClosesProbesAndLateProviderResult() = runBlocking {
        fixture()
        val entered = CountDownLatch(1)
        val canceled = CountDownLatch(1)
        val storage = object : Split() {
            override fun openAsset(uri: Uri, cancel: CancellationSignal): AssetFileDescriptor {
                if (descriptors.size == 4) {
                    cancel.setOnCancelListener { canceled.countDown() }
                    entered.countDown()
                    check(canceled.await(5, TimeUnit.SECONDS))
                }
                return super.openAsset(uri, cancel)
            }
        }
        val opening = launch(Dispatchers.IO) { loader(storage).prepareZim(storage.first) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        opening.cancelAndJoin()
        assertEquals(5, descriptors.size)
        assertTrue(descriptors.none { it.valid() })
    }

    @Test
    fun splitFileOpensLocallyAndRejectsAnUnrelatedContinuation() {
        fixture(compressed = false)
        val bytes = file.readBytes()
        val first = File(file.path + "aa")
        val last = File(file.path + "ab")
        val loader = loader()
        val selected = DocRef(Uri.fromFile(first).toString())
        try {
            first.writeBytes(bytes.copyOfRange(0, 143))
            last.writeBytes(bytes.copyOfRange(143, bytes.size))
            val prepared = loader.prepare(selected, 1, null)
            try {
                val zim = requireNotNull(prepared.zim)
                requireNotNull(zim.resource('C', "alias", 128)).use {
                    assertEquals(html, it.readBytes().decodeToString())
                }
            } finally {
                prepared.discard()
            }
            assertEquals("zim_first", assertThrows(IOException::class.java) {
                loader.prepare(DocRef(Uri.fromFile(last).toString()), 1, null)
            }.message)
            last.delete()
            assertEquals("zim_parts", assertThrows(IOException::class.java) {
                loader.prepare(selected, 1, null)
            }.message)
        } finally {
            first.delete()
            last.delete()
        }
    }

    // Two entries, one redirect. The directory can be moved beyond the 32-bit boundary.
    private fun fixture(
        text: String = html,
        compressed: Boolean = true,
        sparse: Boolean = false,
        largeCluster: Boolean = false,
    ) {
        fun buffer(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        val directory = if (sparse) (1L shl 32) + 512 else 512L
        val body = text.toByteArray()
        val cluster = buffer(8 + body.size).putInt(8).putInt(8 + body.size).put(body).array()
        val header = buffer(128)
        header.putInt(0x044d495a).putShort(6).putShort(3).putLong(1).putLong(2)
            .putInt(2).putInt(1).putLong(directory + 96).putLong(-1).putLong(directory + 112)
            .putLong(80).putInt(1).putInt(-1).putLong(directory + 120)
            .put("text/html\u0000\u0000".toByteArray())
        val index = buffer(120)
        index.putShort(-1).put(0).put(67).putInt(0).putInt(1).put("alias\u0000\u0000".toByteArray())
        val article = directory + index.position()
        index.putShort(0).put(0).put(67).putInt(0).putInt(0).putInt(0)
            .put("main.html\u0000Title\u0000".toByteArray())
        index.position(96)
        index.putLong(directory).putLong(article).putLong(128)
        RandomAccessFile(file, "rw").use { out ->
            out.write(header.array())
            if (largeCluster) {
                // A 2 MiB decoded cluster. Only its offset table is stored verbatim.
                val size = 2 * 1024 * 1024
                val frame = buffer(21 + 4 * 16).put(5).putInt(0xfd2fb528.toInt()).put(0xa0.toByte())
                    .putInt(size).put(64).putShort(0).putInt(8).putInt(size)
                repeat(16) {
                    val last = it == 15
                    val length = 131072 - if (last) 8 else 0
                    val block = (length shl 3) or 2 or (if (last) 1 else 0)
                    frame.putInt(block or ('a'.code shl 24))
                }
                out.write(frame.array())
            } else if (compressed) {
                // Single Zstandard frame containing one raw block.
                out.write(buffer(10).put(5).putInt(0xfd2fb528.toInt()).put(0x20)
                    .put(cluster.size.toByte()).putShort((cluster.size * 8 + 1).toShort()).put(0).array())
            } else out.write(1)
            if (!largeCluster) out.write(cluster)
            out.seek(directory)
            out.write(index.array())
            if (sparse) out.write(ByteArray(16)) else {
                val data = ByteArray(out.filePointer.toInt())
                out.seek(0)
                out.readFully(data)
                out.write(MessageDigest.getInstance("MD5").digest(data))
            }
        }
    }

    @Test
    fun resolverAssetUsesDeclaredOffsetAndLengthAndOutlivesRetiredDocument() = runBlocking {
        fixture()
        val archive = file.readBytes()
        file.writeBytes(ByteArray(53) + archive + ByteArray(108))
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/x-zim"
            override fun openAssetFile(uri: Uri, mode: String) = asset(53, archive.size.toLong())
            override fun query(uri: Uri, columns: Array<out String>?, where: String?,
                args: Array<out String>?, order: String?): Cursor? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri = error("read only")
            override fun update(uri: Uri, values: ContentValues?, where: String?,
                args: Array<out String>?): Int = error("read only")
            override fun delete(uri: Uri, where: String?, args: Array<out String>?): Int = error("read only")
        }
        provider.attachInfo(context, ProviderInfo().apply { authority = uri.authority })
        ShadowContentResolver.registerProviderInternal(uri.authority, provider)
        val prepared = loader().prepareZim(ref)
        val zim = requireNotNull(prepared.zim)
        val document = ReadingDocument(prepared, this, DocumentLocations().attach(DocumentSnapshot.capture(prepared.ref)))
        val lease = document.attach()
        document.close()
        try {
            assertNull(prepared.cache)
            assertEquals(53L, zim.version.start)
            assertEquals(archive.size.toLong(), zim.version.length)
            assertTrue(descriptors.single().valid())
            assertTrue(zim.verifyChecksum())
            assertEquals("main.html", zim.mainPage()?.path())
            assertNull(zim.resource('C', "missing", 100))
            requireNotNull(zim.resource('C', "alias", 100)).use {
                assertEquals("text/html", it.entry.mimeType())
                assertEquals(html.toByteArray().size.toLong(), it.length)
                assertEquals(html, it.readBytes().decodeToString())
            }
            assertTrue(zim.cachedBytes > 0)
        } finally {
            lease.close()
            document.awaitClosed()
        }
        assertFalse(descriptors.single().valid())
        assertEquals(0, zim.cachedBytes)
    }

    @Test
    fun sparseLocalTreeWithoutCopyAllowsCancelingOnlyTheFullScan() = runBlocking {
        fixture(compressed = false, sparse = true)
        val treeRef = DocRef("").apply {
            tree = Uri.fromFile(file.parentFile).toString()
            path = file.name
        }
        val prepared = loader().prepareZim(treeRef)
        val zim = requireNotNull(prepared.zim)
        try {
            assertEquals(file.name, prepared.ref.name)
            assertEquals("", treeRef.uri)
            assertNull(prepared.cache)
            assertTrue(zim.version.length > 1L shl 32)
            assertTrue(zim.bytesRead <= 512L)
            assertEquals(0, zim.cachedBytes)
            val scan = launch(Dispatchers.IO) { zim.verifyChecksum() }
            withTimeout(5000) { while (zim.bytesRead < 65536) yield() }
            scan.cancelAndJoin()
            assertTrue(scan.isCancelled)
            assertTrue(zim.bytesRead < zim.version.length)
            requireNotNull(zim.resource('C', "main.html", 128)).use {
                assertEquals(html, it.readBytes().decodeToString())
            }
        } finally {
            prepared.discard()
        }
    }

    @Test
    fun sequentialInputBadRangesAndInvalidHeadersReleaseDescriptors() = runBlocking {
        suspend fun reject(expected: String, open: () -> AssetFileDescriptor) {
            val storage = object : Source() {
                override fun openAsset(uri: Uri, cancel: CancellationSignal) = open()
            }
            val error = runCatching { loader(storage).prepareZim(ref) }.exceptionOrNull()
            assertTrue(error.toString(), error is IOException)
            assertEquals(expected, error?.message)
            assertFalse(descriptors.last().valid())
        }
        val (read, write) = ParcelFileDescriptor.createPipe()
        write.use {
            reject("zim_seek") {
                descriptors.add(read.fileDescriptor)
                AssetFileDescriptor(read, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
            }
        }
        fixture()
        reject("zim_range") { asset(1, file.length()) }
        reject("zim_range") { asset(1, Long.MAX_VALUE) }
        reject("zim_invalid") { asset(0, file.length() - 1) }
        RandomAccessFile(file, "rw").use { it.seek(4); it.write(7) }
        reject("zim_unsupported") { asset() }
        RandomAccessFile(file, "rw").use { it.write(0) }
        reject("zim_invalid") { asset() }
    }

    @Test
    fun cancelDuringProviderOpenClosesEvenALateDescriptor() = runBlocking {
        fixture()
        val entered = CountDownLatch(1)
        val canceled = CountDownLatch(1)
        val storage = object : Source() {
            override fun openAsset(uri: Uri, cancel: CancellationSignal): AssetFileDescriptor {
                cancel.setOnCancelListener { canceled.countDown() }
                entered.countDown()
                check(canceled.await(5, TimeUnit.SECONDS))
                return asset()
            }
        }
        val opening = launch(Dispatchers.IO) { loader(storage).prepareZim(ref) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        opening.cancelAndJoin()
        assertEquals(0L, canceled.count)
        assertFalse(descriptors.single().valid())
    }

    @Test
    fun revocationClosesAllStreamsAndReopeningStartsWithAnEmptyCache() = runBlocking {
        fixture()
        val storage = Source()
        val loader = loader(storage)
        val first = requireNotNull(loader.prepareZim(ref).zim)
        val held = requireNotNull(first.resource('C', "alias", 128))
        assertTrue(first.cachedBytes > 0)
        storage.granted = false
        assertThrows(SecurityException::class.java) { held.read() }
        assertThrows(ClosedChannelException::class.java) { first.mainPage() }
        assertEquals(0, first.cachedBytes)
        assertFalse(descriptors.single().valid())
        held.close()
        first.close()
        storage.granted = true
        requireNotNull(loader.prepareZim(ref).zim).use { next ->
            assertEquals(first.version, next.version)
            assertEquals(0, next.cachedBytes)
            assertEquals(1L, next.mainPage()?.index())
        }
    }

    @Test
    fun revocationInterruptsVerificationOfLargeProviderAsset() = runBlocking {
        fixture(sparse = true)
        val storage = object : Source() {
            var remaining = Int.MAX_VALUE
            override fun hasReadGrant(uri: Uri) = remaining-- > 0
        }
        val zim = requireNotNull(loader(storage).prepareZim(ref).zim)
        assertTrue(zim.version.length > 1L shl 32)
        assertEquals(352L, zim.bytesRead)
        storage.remaining = 1
        val failure = runCatching { zim.verifyChecksum() }.exceptionOrNull()
        assertTrue(failure is SecurityException)
        assertTrue(zim.bytesRead in 65536..(2L shl 20))
        assertFalse(descriptors.single().valid())
    }

    @Test
    fun retainedBufferBudgetAlsoAppliesToViewsOfTheSameCachedCluster() = runBlocking {
        fixture(largeCluster = true)
        requireNotNull(loader(Source()).prepareZim(ref).zim).use { zim ->
            fun open() = requireNotNull(zim.resource('C', "alias", 2L shl 20))
            val streams = List(16) { open() }
            assertEquals(2 shl 20, zim.cachedBytes)
            val failure = assertThrows(IOException::class.java) { open() }
            assertEquals("zim_limit", failure.message)
            streams.first().close()
            open().use { assertEquals('a'.code, it.read()) }
        }
    }

    @Test
    fun sameUriAndSizeWithDifferentTrailerCannotReuseOldCluster() = runBlocking {
        fixture()
        val loader = loader(Source())
        val before = requireNotNull(loader.prepareZim(ref).zim)
        requireNotNull(before.resource('C', "alias", 128)).close()
        assertTrue(before.cachedBytes > 0)
        val updated = "<p>Замена</p>"
        fixture(updated)
        assertEquals(before.version.length, file.length())
        val failure = assertThrows(IOException::class.java) { before.resource('C', "alias", 128) }
        assertEquals("zim_changed", failure.message)
        assertEquals(0, before.cachedBytes)
        assertFalse(descriptors.single().valid())
        requireNotNull(loader.prepareZim(ref).zim).use { after ->
            assertNotEquals(before.version, after.version)
            requireNotNull(after.resource('C', "alias", 128)).use {
                assertEquals(updated, it.readBytes().decodeToString())
            }
        }
    }

    @Test
    fun concurrentResourceRequestsHaveIndependentCursorsAndABoundedLifetime() = runBlocking {
        fixture()
        val zim = requireNotNull(loader(Source()).prepareZim(ref).zim)
        try {
            (0 until 12).map { task ->
                async(Dispatchers.IO) {
                    repeat(10) {
                        val path = if (task % 2 == 0) "alias" else "main.html"
                        requireNotNull(zim.resource('C', path, 128)).use { stream ->
                            assertEquals('<'.code, stream.read())
                            yield()
                            assertEquals(html.substring(1), stream.readBytes().decodeToString())
                        }
                    }
                }
            }.awaitAll()
            val streams = List(32) { requireNotNull(zim.resource('C', "alias", 128)) }
            val error = assertThrows(IOException::class.java) { zim.resource('C', "alias", 128) }
            assertEquals("zim_limit", error.message)
            streams.first().close()
            assertThrows(IOException::class.java) { streams.first().read() }
            requireNotNull(zim.resource('C', "alias", 128)).close()
            zim.close()
            assertThrows(ClosedChannelException::class.java) { streams.last().read() }
            assertEquals(0, zim.cachedBytes)
        } finally {
            zim.close()
        }
    }

    @Test
    fun closingWaitsForAcceptedReadThenInvalidatesIdleStreams() = runBlocking {
        fixture(compressed = false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val storage = object : Source() {
            @Volatile var pause = false
            override fun hasReadGrant(uri: Uri): Boolean {
                if (pause) {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
                return true
            }
        }
        val zim = requireNotNull(loader(storage).prepareZim(ref).zim)
        val stream = requireNotNull(zim.resource('C', "alias", 100))
        storage.pause = true
        val reading = async(Dispatchers.IO) { stream.read() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val started = CountDownLatch(1)
        val closing = async(Dispatchers.IO) {
            started.countDown()
            zim.close()
        }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertFalse(closing.isCompleted)
            assertTrue(descriptors.single().valid())
        } finally {
            release.countDown()
        }
        assertEquals('<'.code, reading.await())
        closing.await()
        assertFalse(descriptors.single().valid())
        assertThrows(ClosedChannelException::class.java) { stream.read() }
        stream.close()
    }
}
