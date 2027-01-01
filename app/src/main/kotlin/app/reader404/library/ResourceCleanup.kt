package app.reader404.library

import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Closing may begin after the UI job was cancelled. Keep its dispatcher and exception handler,
 * but give this one operation its own lifetime. The caller tracks the job or signals completion
 * to the resource owner from the block.
 */
internal fun CoroutineScope.launchCleanup(
    dispatcher: CoroutineDispatcher? = null,
    start: CoroutineStart = CoroutineStart.DEFAULT,
    block: suspend () -> Unit,
): Job {
    val owner = SupervisorJob()
    val cleanup = CoroutineScope(coroutineContext + owner)
    val task = cleanup.launch(dispatcher ?: EmptyCoroutineContext, start) { block() }
    task.invokeOnCompletion { owner.complete() }
    return task
}
