package app.reader404.storage

import app.reader404.library.DocumentSnapshot
import app.reader404.library.LibraryRepository
import app.reader404.library.LibraryStore

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class FileWorkflowTest {
    @Test
    fun repeatedlyClosingTheWorkflowWhileItsCleanupCompletesDoesNotCrashTheActivityOwner() =
        runBlocking {
            val context = RuntimeEnvironment.getApplication()
            context.deleteDatabase(LibraryStore.DATABASE)
            val library = LibraryRepository(LibraryStore(context))
            val tasks = FileTasks(this, library)
            val document = DocumentSnapshot.capture(DocRef("file:///workflow.txt"))
            try {
                repeat(300) {
                    val workflow =
                        FileWorkflow(
                            this,
                            context,
                            library,
                            SavedStateHandle(),
                            CompletableDeferred(Unit),
                            tasks,
                        )
                    workflow.menu(document)
                    workflow.dismiss()
                    workflow.menu(document)
                    workflow.close()
                    workflow.awaitClosed()
                    assertNull(workflow.changes.value)
                }
                assertEquals(0, library.count(true))
                assertFalse(tasks.busy)
            } finally {
                tasks.close()
                tasks.awaitClosed()
                library.close()
            }
        }
}
