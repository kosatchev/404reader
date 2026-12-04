package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.storage.DocRef
import android.content.Intent
import android.net.Uri
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [ActivityTest.Workers::class])
internal class DocumentToolsTest {
    @Test
    fun openWithGrantsReadAccessToTheSelectedFileThroughAContentUri() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val app = controller.get()
            val file = File(app.filesDir, "selected document.txt").apply { writeText("Selected text") }
            app.current = DocRef(Uri.fromFile(file).toString()).apply {
                name = file.name
                mime = "text/plain"
            }
            app.ready = true
            assertTrue(requireNotNull(ReaderToolEntry.find(app.documentTools(), R.string.document_file)).activate())
            val menu = app.libraryState.fileWorkflow.changes.value as app.reader404.storage.FileDialog.DocumentMenu
            DocumentTools.openWith(app, menu.document.restore())
            val chooser = Shadows.shadowOf(app).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val request = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            assertEquals(Intent.ACTION_VIEW, request.action)
            assertEquals("content", request.data?.scheme)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION,
                request.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            assertEquals("Selected text", app.contentResolver.openInputStream(requireNotNull(request.data))!!
                .bufferedReader().use { it.readText() })
        } finally { controller.pause().stop().destroy() }
    }
}
