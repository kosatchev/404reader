package app.reader404.storage

import android.os.CancellationSignal
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Connect coroutine cancellation to SQLite and document-provider queries, including native work.
 */
internal suspend fun <T> readWithCancellation(
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    operation: (CancellationSignal) -> T,
): T =
    withContext(dispatcher) {
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            if (continuation.isActive) {
                try {
                    val result = operation(signal)
                    if (continuation.isActive) continuation.resume(result)
                } catch (failure: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
            }
        }
    }
