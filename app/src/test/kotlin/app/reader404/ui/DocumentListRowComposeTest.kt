package app.reader404.ui

import android.content.Context
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.reader404.library.*
import app.reader404.reader.AppPalette
import app.reader404.storage.DocRef
import app.reader404.storage.StorageAccess
import java.io.File
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class DocumentListRowComposeTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var repository: LibraryRepository
    @After fun close() = runBlocking { if (::repository.isInitialized) { repository.close(); repository.awaitClosed() } }

    @Test fun coversKeepTheFilenameAndCompactHeightWhileLargeRowsShowMetadata() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(LibraryStore.DATABASE)
        repository = LibraryRepository(LibraryStore(context))
        val source = File(context.filesDir, "Actual_filename.epub").apply { writeBytes(File("../testdata/books/reader3.epub").readBytes()) }
        val ref = DocRef(Uri.fromFile(source).toString()).apply { name = source.name }
        val previews = DocumentPreviews(context, StorageAccess(context), repository, CompletableDeferred(Unit))
        var mode by mutableStateOf(ListCoverMode.NONE)
        compose.setContent {
            ReaderTheme(AppPalette.forMode(false)) {
                DocumentListRow(DocumentSnapshot.capture(ref), ref.name, "file", mode, previews, 0L, "file", onClick = {})
            }
        }
        val row = compose.onNodeWithTag("file")
        compose.onNodeWithText(ref.name).assertIsDisplayed()
        val compactHeight = row.fetchSemanticsNode().boundsInRoot.height
        compose.runOnIdle { mode = ListCoverMode.SMALL }
        compose.onNodeWithText(ref.name).assertIsDisplayed()
        assertEquals(compactHeight, row.fetchSemanticsNode().boundsInRoot.height, .1f)
        compose.runOnIdle { mode = ListCoverMode.LARGE }
        compose.waitUntil(10000) { compose.onAllNodesWithText("EPUB Контроль").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(ref.name).assertIsDisplayed()
        compose.onNodeWithText("Иван Читатель").assertIsDisplayed()
        assertEquals(compactHeight * 2, row.fetchSemanticsNode().boundsInRoot.height, .1f)
        compose.onNodeWithTag("progress:file").assertDoesNotExist()
    }
}
