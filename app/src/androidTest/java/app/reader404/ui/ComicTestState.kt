package app.reader404.ui

import app.reader404.AcceptanceRunner
import app.reader404.library.DocumentSnapshot
import app.reader404.storage.DocRef
import kotlinx.coroutines.runBlocking

/** Wait for the same accepted repository write used by document settings before reopening. */
internal object ComicTestState {
    @JvmStatic fun persist(runner: AcceptanceRunner, ref: DocRef) = runBlocking {
        runner.a.libraryState.library.save(DocumentSnapshot.capture(ref))
    }
}
