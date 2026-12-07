package app.reader404.reader

import app.reader404.library.DocumentSnapshot
import app.reader404.storage.DocRef
import app.reader404.ui.PdfReaderTest

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class DocumentOpeningTest {
    private class Engine : PdfReaderTest.FakePdf() {
        val closes = AtomicInteger()

        override fun close() {
            closes.incrementAndGet()
            super.close()
        }
    }

    private fun request(name: String) =
        OpenRequest(DocumentSnapshot.capture(DocRef("file:///$name.pdf")), true, true, false)

    private fun prepared(request: OpenRequest, engine: Engine) =
        DocumentLoader.Prepared(request.document.restore(), false, false, false, null, engine, null)

    private suspend fun await(predicate: () -> Boolean) {
        withTimeout(5000) { while (!predicate()) delay(5) }
    }

    @Test
    fun movingAFileDuringPreparationDiscardsTheOldResultAndPublishesTheNewBase() = runBlocking {
        val locations = DocumentLocations()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stale = Engine()
        val current = Engine()
        val opening =
            DocumentOpening(
                this,
                { request, _ ->
                    if (request.document.restore().uri == "file:///old.pdf") {
                        started.countDown()
                        release.await(5, TimeUnit.SECONDS)
                        prepared(request, stale)
                    } else prepared(request, current)
                },
                locations = locations,
            )
        try {
            val token = opening.open(request("old"))
            await { started.count == 0L }
            locations.relocate("file:///old.pdf", request("new").document)
            release.countDown()
            await { opening.changes.value is OpeningState.Available }
            val claimed = requireNotNull(opening.claim(token))
            assertEquals("file:///new.pdf", claimed.prepared.ref.uri)
            assertEquals(1, stale.closes.get())
            claimed.prepared.discard()
            claimed.location.close()
        } finally {
            release.countDown()
            opening.close()
            opening.awaitClosed()
        }
    }

    @Test
    fun movingAnUnclaimedDocumentRestartsInsteadOfAttachingAnObsoleteBase() = runBlocking {
        val locations = DocumentLocations()
        val engines = java.util.concurrent.ConcurrentLinkedQueue<Engine>()
        val opening =
            DocumentOpening(
                this,
                { request, _ ->
                    prepared(request, Engine().also(engines::add))
                },
                locations = locations,
            )
        try {
            val token = opening.open(request("old"))
            await { opening.changes.value is OpeningState.Available }
            locations.relocate("file:///old.pdf", request("new").document)
            assertNull(opening.claim(token))
            await { opening.changes.value is OpeningState.Available }
            val ready = opening.changes.value as OpeningState.Available
            assertTrue(ready.token > token)
            val claimed = requireNotNull(opening.claim(ready.token))
            assertEquals("file:///new.pdf", claimed.prepared.ref.uri)
            claimed.prepared.discard()
            claimed.location.close()
        } finally {
            opening.close()
            opening.awaitClosed()
        }
        assertTrue(engines.all { it.closes.get() == 1 })
    }

    @Test
    fun staleUninterruptibleCompletionIsClosedAndNeverPublished() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stale = Engine()
        val current = Engine()
        val opening =
            DocumentOpening(
                this,
                { request, _ ->
                    if (request.document.restore().uri.endsWith("old.pdf")) {
                        started.countDown()
                        while (true) {
                            try {
                                if (release.await(5, TimeUnit.SECONDS)) break
                            } catch (_: InterruptedException) {}
                        }
                        prepared(request, stale)
                    } else prepared(request, current)
                },
            )
        try {
            opening.open(request("old"))
            await { started.count == 0L }
            val token = opening.open(request("new"))
            await { opening.changes.value is OpeningState.Available }
            release.countDown()
            await { stale.closes.get() == 1 }
            val claimed = requireNotNull(opening.claim(token))
            assertEquals("file:///new.pdf", claimed.prepared.ref.uri)
            assertNull(opening.claim(token))
            assertEquals(0, current.closes.get())
            opening.close()
            opening.awaitClosed()
            assertEquals(0, current.closes.get())
            claimed.prepared.discard()
            claimed.location.close()
            claimed.prepared.discard()
            claimed.location.close()
            assertEquals(1, current.closes.get())
        } finally {
            release.countDown()
            opening.close()
            opening.awaitClosed()
        }
    }

    @Test
    fun stoppingTheUiDoesNotLoseTheUnclaimedDocument() = runBlocking {
        val engine = Engine()
        val opening = DocumentOpening(this, { request, _ -> prepared(request, engine) })
        val token = opening.open(request("retained"))
        await { opening.changes.value is OpeningState.Available }
        // A new collector sees the same ready state; the old UI did not own or close it.
        val replay = opening.changes.value as OpeningState.Available
        assertEquals(token, replay.token)
        assertEquals(0, engine.closes.get())
        opening.close()
        opening.close()
        opening.awaitClosed()
        assertEquals(1, engine.closes.get())
        assertNull(opening.claim(token))
    }

    @Test
    fun obsoleteFailureCannotReplaceTheLatestDocumentAndTokensStayMonotonic() = runBlocking {
        val engine = Engine()
        val opening =
            DocumentOpening(
                this,
                { request, _ ->
                    if (request.document.restore().uri.endsWith("bad.pdf"))
                        throw java.io.IOException("pdf_invalid")
                    prepared(request, engine)
                },
            )
        val bad = opening.open(request("bad"), 100)
        await { opening.changes.value is OpeningState.Failed }
        assertEquals(101, bad)
        val token = opening.open(request("good"), 600)
        await { opening.changes.value is OpeningState.Available }
        assertEquals(601, token)
        assertNull(opening.claim(bad))
        opening.close()
        opening.awaitClosed()
        assertEquals(1, engine.closes.get())
    }

    @Test
    fun cancelledNativePreparationsStayBoundedAndTheLatestRequestStillOpens() = runBlocking {
        val release = CountDownLatch(1)
        val started = AtomicInteger()
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val engines = java.util.concurrent.ConcurrentLinkedQueue<Engine>()
        val opening =
            DocumentOpening(
                this,
                { request, _ ->
                    val number = started.incrementAndGet()
                    maximum.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                    try {
                        if (number <= 2) {
                            while (true) {
                                try {
                                    if (release.await(5, TimeUnit.SECONDS)) break
                                } catch (_: InterruptedException) {}
                            }
                        }
                        val engine = Engine().also(engines::add)
                        prepared(request, engine)
                    } finally {
                        active.decrementAndGet()
                    }
                },
            )
        try {
            opening.open(request("blocked-1"))
            await { started.get() == 1 }
            opening.open(request("blocked-2"))
            await { started.get() == 2 }
            var latest = 0
            repeat(30) {
                latest = opening.open(request("latest-$it"))
                yield()
            }
            assertEquals(2, started.get())
            assertEquals(2, maximum.get())
            release.countDown()
            await { (opening.changes.value as? OpeningState.Available)?.token == latest }
            assertEquals(3, started.get())
            assertEquals(2, maximum.get())
            opening.close()
            opening.awaitClosed()
            assertEquals(3, engines.size)
            assertTrue(engines.all { it.closes.get() == 1 })
        } finally {
            release.countDown()
            opening.close()
            opening.awaitClosed()
        }
    }

    @Test
    fun resettingAPendingOpenWaitsForTheResetAndRetiresItsUninterruptibleOldResult() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val stale = Engine()
        val fresh = Engine()
        val cleared = CompletableDeferred<Unit>()
        val opening = DocumentOpening(this, { request, _ ->
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                while (true) try {
                    if (release.await(5, TimeUnit.SECONDS)) break
                } catch (_: InterruptedException) {}
                prepared(request, stale)
            } else prepared(request, fresh)
        })
        try {
            val ref = DocRef("file:///reset.pdf").apply { pdfPage = 2; pdfZoom = 3f; pageZoomMode = "width2" }
            val first = opening.open(OpenRequest(DocumentSnapshot.capture(ref), false, true, true, "secret"))
            await { entered.count == 0L }
            opening.resetProgress(null, cleared)
            val replacement = opening.changes.value as OpeningState.Loading
            assertTrue(replacement.token > first)
            yield()
            assertEquals(1, calls.get())
            assertNull(opening.claim(first))
            cleared.complete(Unit)
            await { opening.changes.value is OpeningState.Available }
            val available = opening.changes.value as OpeningState.Available
            assertFalse(available.request.append)
            assertTrue(available.request.visit)
            assertTrue(available.request.restoring)
            assertEquals("secret", available.request.password)
            val result = requireNotNull(opening.claim(available.token))
            assertEquals(0, result.prepared.ref.pdfPage)
            assertEquals(3f, result.prepared.ref.pdfZoom, 0f)
            assertEquals("width2", result.prepared.ref.pageZoomMode)
            assertSame(fresh, result.prepared.pdf)
            release.countDown()
            await { stale.closes.get() == 1 }
            assertEquals(0, fresh.closes.get())
            result.prepared.discard(); result.location.close()
        } finally { release.countDown(); opening.close(); opening.awaitClosed() }
        assertEquals(1, fresh.closes.get())
    }

    @Test
    fun resettingAnAvailableResultInvalidatesItsTokenAndKeepsUnrelatedRequests() = runBlocking {
        val engines = java.util.concurrent.ConcurrentLinkedQueue<Engine>()
        val opening = DocumentOpening(this, { request, _ -> prepared(request, Engine().also(engines::add)) })
        try {
            val request = request("available").let {
                it.copy(document = DocumentSnapshot.capture(it.document.restore().apply { pdfPage = 3 }))
            }
            val old = opening.open(request)
            await { opening.changes.value is OpeningState.Available }
            val cleared = CompletableDeferred<Unit>()
            opening.resetProgress("file:///other.pdf", cleared)
            assertEquals(old, (opening.changes.value as OpeningState.Available).token)
            opening.resetProgress("file:///available.pdf", cleared)
            assertNull(opening.claim(old))
            await { engines.first().closes.get() == 1 }
            assertEquals(1, engines.size)
            cleared.complete(Unit)
            await { opening.changes.value is OpeningState.Available }
            val result = requireNotNull(opening.claim((opening.changes.value as OpeningState.Available).token))
            assertEquals(0, result.prepared.ref.pdfPage)
            result.prepared.discard(); result.location.close()
        } finally { opening.close(); opening.awaitClosed() }
        assertTrue(engines.all { it.closes.get() == 1 })
    }

    @Test
    fun clearingBooksSkipsMediaWithoutMetadataAndIncludesComicsAndDjvu() = runBlocking {
        val opening = DocumentOpening(this, { request, _ -> prepared(request, Engine()) })
        try {
            for (name in listOf("photo.jpg", "clip.mp4", "animation.gif", "comic.cbz", "scan.djvu")) {
                val ref = DocRef("file:///$name").apply { pdfPage = 2; videoPosition = 8000 }
                val old = opening.open(OpenRequest(DocumentSnapshot.capture(ref), true, true, false))
                await { opening.changes.value is OpeningState.Available }
                opening.resetProgress(null, CompletableDeferred(Unit))
                await { opening.changes.value is OpeningState.Available }
                val available = opening.changes.value as OpeningState.Available
                val book = name.endsWith("cbz") || name.endsWith("djvu")
                assertEquals(name, book, available.token > old)
                val result = requireNotNull(opening.claim(available.token))
                assertEquals(name, if (book) 0 else 2, result.prepared.ref.pdfPage)
                assertEquals(name, if (book) 0L else 8000L, result.prepared.ref.videoPosition)
                result.prepared.discard(); result.location.close()
            }
        } finally { opening.close(); opening.awaitClosed() }
    }

    @Test
    fun replacingContentDuringPreparationDiscardsTheOldEngineAndRetries() = runBlocking {
        val locations = DocumentLocations()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val stale = Engine()
        val fresh = Engine()
        val opening = DocumentOpening(this, { request, _ ->
            if (calls.incrementAndGet() == 1) {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                prepared(request, stale)
            } else prepared(request, fresh)
        }, locations = locations)
        try {
            val token = opening.open(request("edition"))
            await { started.count == 0L }
            locations.contentChanged("file:///edition.pdf")
            release.countDown()
            await { opening.changes.value is OpeningState.Available }
            val result = requireNotNull(opening.claim(token))
            assertSame(fresh, result.prepared.pdf)
            assertEquals(1L, result.contentVersion)
            assertEquals(1, stale.closes.get())
            assertEquals(2, calls.get())
            result.prepared.discard(); result.location.close()
        } finally { release.countDown(); opening.close(); opening.awaitClosed() }
        assertEquals(1, fresh.closes.get())
    }

    @Test
    fun replacingAvailableContentRestartsAndAReplacementAfterClaimStillInvalidatesTheOwner() = runBlocking {
        val locations = DocumentLocations()
        val engines = java.util.concurrent.ConcurrentLinkedQueue<Engine>()
        val opening = DocumentOpening(this, { request, _ -> prepared(request, Engine().also(engines::add)) }, locations = locations)
        try {
            val token = opening.open(request("edition"))
            await { opening.changes.value is OpeningState.Available }
            locations.contentChanged("file:///edition.pdf")
            assertNull(opening.claim(token))
            await { opening.changes.value is OpeningState.Available }
            val result = requireNotNull(opening.claim((opening.changes.value as OpeningState.Available).token))
            locations.contentChanged("file:///edition.pdf")
            val owner = ReadingDocument(result.prepared, this, result.location, contentVersion = result.contentVersion)
            assertTrue(owner.needsReload)
            owner.close(); owner.awaitClosed()
        } finally { opening.close(); opening.awaitClosed() }
        assertEquals(2, engines.size)
        assertTrue(engines.all { it.closes.get() == 1 })
    }
}
