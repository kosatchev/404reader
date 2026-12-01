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
}
