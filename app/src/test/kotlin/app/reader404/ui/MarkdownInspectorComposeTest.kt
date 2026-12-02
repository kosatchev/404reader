package app.reader404.ui

import app.reader404.MainActivity

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class MarkdownInspectorComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun sourceAndCopyToolbarKeepBothDocumentsAndCloseReturnsToReadingPosition() {
        compose.runOnIdle {
            val file = File(compose.activity.filesDir, "inspector.md")
            file.writeText("# Reading\n\nA table follows.\n\n| A | B |\n|---|---|\n| 1 | 2 |")
            compose.activity.openUri(Uri.fromFile(file), "text/markdown")
        }
        compose.waitUntil(timeoutMillis = 6000) {
            compose.activity.readerSession is BookReaderSession
        }
        lateinit var reader: BookReaderSession
        lateinit var inspector: MarkdownInspectorDialog
        var chapter = ""
        var position = 0f
        compose.runOnIdle {
            reader = compose.activity.readerSession as BookReaderSession
            reader.view.webViewClient.onPageFinished(reader.view, reader.view.url)
            chapter = compose.activity.current!!.chmPath
            position = compose.activity.current!!.y
            MarkdownInspector.viewer(
                reader,
                " A\tB\n1\t2 ",
                "<table><tr><td>1</td><td>2</td></tr></table>",
            )
            inspector = reader.inspector as MarkdownInspectorDialog
        }
        val rendered = inspector.rendered
        val source = inspector.source
        compose.onNodeWithTag("md-inspector-source").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertTrue(inspector.showingSource)
            assertSame(rendered, inspector.rendered)
            assertSame(source, inspector.source)
            assertEquals(android.view.View.VISIBLE, source.visibility)
        }
        compose.onNodeWithTag("md-inspector-copy").performClick()
        compose.runOnIdle {
            val clipboard =
                compose.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            assertEquals(" A\tB\n1\t2 ", clipboard.primaryClip!!.getItemAt(0).text.toString())
        }
        compose.onNodeWithTag("md-inspector-source").performClick()
        compose.runOnIdle {
            assertFalse(inspector.showingSource)
            assertSame(rendered, inspector.rendered)
        }
        compose.onNodeWithTag("md-inspector-close").performClick()
        compose.runOnIdle {
            assertFalse(inspector.isShowing)
            assertSame(reader, compose.activity.readerSession)
            assertEquals(chapter, compose.activity.current!!.chmPath)
            assertEquals(position, compose.activity.current!!.y, 0f)
        }
    }
}
