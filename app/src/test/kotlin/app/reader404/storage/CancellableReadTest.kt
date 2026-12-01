package app.reader404.storage

import android.content.Context
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class CancellableReadTest {
    @Test
    fun cancellationInterruptsARunningNativeSqliteQueryAndTheConnectionRemainsUsable() =
        runBlocking {
            val context = RuntimeEnvironment.getApplication()
            val db = context.openOrCreateDatabase("cancel-read.db", Context.MODE_PRIVATE, null)
            val started = CompletableDeferred<Unit>()
            val interrupted = CompletableDeferred<Unit>()
            val query =
                async(Dispatchers.Default) {
                    readWithCancellation { signal ->
                        try {
                            db.rawQuery(
                                    "WITH RECURSIVE numbers(n) AS (VALUES(0) UNION ALL SELECT n+1 FROM numbers WHERE n<100000000) SELECT sum(n) FROM numbers",
                                    null,
                                    signal,
                                )
                                .use {
                                    started.complete(Unit)
                                    it.moveToFirst()
                                    it.getLong(0)
                                }
                        } catch (failure: RuntimeException) {
                            if (signal.isCanceled) interrupted.complete(Unit)
                            throw failure
                        }
                    }
                }
            try {
                withTimeout(5000) { started.await() }
                delay(20)
                query.cancel()
                withTimeout(5000) {
                    query.join()
                    interrupted.await()
                }
                assertTrue(query.isCancelled)
                db.rawQuery("SELECT 7", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(7, it.getInt(0))
                }
            } finally {
                query.cancelAndJoin()
                db.close()
                context.deleteDatabase("cancel-read.db")
            }
        }

    @Test
    fun ordinaryIoFailuresAreReportedToTheCaller() = runBlocking {
        try {
            readWithCancellation<Unit> { throw IOException("test failure") }
            fail("The read must report its I/O failure")
        } catch (failure: IOException) {
            assertEquals("test failure", failure.message)
        }
    }
}
