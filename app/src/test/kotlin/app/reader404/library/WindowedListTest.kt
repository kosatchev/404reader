package app.reader404.library

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

internal class WindowedListTest {
    private suspend fun await(condition: () -> Boolean) {
        withTimeout(3000) { while (!condition()) delay(2) }
    }

    @Test
    fun closeAfterParentCancellationWaitsForOutstandingReads() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val list = WindowedList(scope, object : WindowedSource<String> {
            override suspend fun count(query: String): Int {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        release.await()
                        events.add("read finished")
                    }
                }
            }

            override suspend fun window(query: String, start: Int, limit: Int) = emptyList<String>()
            override suspend fun close() { events.add("closed") }
        })
        try {
            list.select("books")
            withTimeout(3000) { started.await() }
            scope.cancel()
            list.close()
            list.close()
            val closing = async { list.awaitClosed() }
            yield()
            assertFalse(closing.isCompleted)
            assertTrue(events.isEmpty())
            release.complete(Unit)
            withTimeout(3000) { closing.await() }
            assertEquals(listOf("read finished", "closed"), events)
        } finally {
            release.complete(Unit)
            list.close()
            scope.cancel()
        }
    }

    private class Source : WindowedSource<String> {
        var closes = 0
        val requests = mutableListOf<Triple<String, Int, Int>>()
        var total = 1_000_000

        override suspend fun count(query: String): Int {
            delay(1)
            return if (query == "empty") 0 else total
        }

        override suspend fun window(query: String, start: Int, limit: Int): List<String> {
            requests.add(Triple(query, start, limit))
            delay(2)
            return (start until minOf(total, start + limit)).map { "$query:$it" }
        }

        override suspend fun close() {
            closes++
        }
    }

    @Test
    fun millionRowsKeepOnlyFourWindowsAndCanJumpToTheEnd() = runBlocking {
        val source = Source()
        val model = WindowedList(this, source)
        try {
            model.select("")
            await { !model.changes.value.loading }
            assertEquals(1_000_000, model.changes.value.count)
            assertEquals(256, model.changes.value.windows.values.sumOf { it.size })
            model.viewport(999_980, 999_999)
            await { model.changes.value.row(999_999) != null && !model.changes.value.loading }
            assertEquals(":999999", model.changes.value.row(999_999))
            assertTrue(model.changes.value.windows.size <= 4)
            assertTrue(model.changes.value.windows.values.sumOf { it.size } <= 256)
            assertTrue(source.requests.all { it.third == 64 })
        } finally {
            model.close()
            model.awaitClosed()
        }
        assertEquals(1, source.closes)
    }

    @Test
    fun fastQueryChangesNeverPublishRowsFromAnObsoleteFilter() = runBlocking {
        val source = Source()
        val model = WindowedList(this, source)
        try {
            repeat(100) { model.select("q$it") }
            await { !model.changes.value.loading }
            assertEquals("q99", model.changes.value.query)
            assertTrue(model.changes.value.windows.values.flatten().all { it.startsWith("q99:") })
            model.select("empty")
            await { !model.changes.value.loading }
            assertEquals(0, model.changes.value.count)
            assertTrue(model.changes.value.windows.isEmpty())
        } finally {
            model.close()
            model.awaitClosed()
        }
    }

    @Test
    fun refreshingKeepsTheCurrentRangeAndCloseWaitsForItsQueries() = runBlocking {
        val source = Source()
        val model = WindowedList(this, source)
        model.select("books")
        await { !model.changes.value.loading }
        model.viewport(7000, 7010)
        await { model.changes.value.row(7000) != null && !model.changes.value.loading }
        model.select("books", refresh = true)
        assertEquals(1_000_000, model.changes.value.count)
        assertEquals("books:7000", model.changes.value.row(7000))
        await { !model.changes.value.loading }
        assertEquals("books:7000", model.changes.value.row(7000))
        model.close()
        model.close()
        model.awaitClosed()
        assertEquals(1, source.closes)
        assertEquals(0, model.changes.value.count)
        assertTrue(model.changes.value.windows.isEmpty())
    }
}
