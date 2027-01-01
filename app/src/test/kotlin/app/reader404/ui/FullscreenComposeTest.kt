package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.reader.DocumentLoader
import app.reader404.reader.ReadingHintOptions

import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.time.Duration
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 36], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class FullscreenComposeTest {
    init {
        // Android 11+ checks the primary directory for all-files access during Activity startup.
        ShadowEnvironment.addExternalDir("primary")
    }

    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun enterFullscreen() {
        val app = compose.activity
        compose.runOnIdle {
            app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> PdfReaderTest.FakePdf() }
            val file = File(app.filesDir, "compose-fullscreen.pdf").apply { writeText("%PDF-1.7 fixture") }
            app.openUri(Uri.fromFile(file), "application/pdf")
        }
        compose.waitUntil(15000) {
            var ready = false
            compose.runOnIdle { ready = app.ready && app.readerSession is PdfReaderSession }
            ready
        }
        compose.runOnIdle { app.display.set(true) }
    }

    @Test
    fun fullscreenCanvasReachesWindowEdgesWithProgressOverlay() {
        val app = compose.activity
        compose.runOnIdle {
            app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> PdfReaderTest.FakePdf() }
            val file = File(app.filesDir, "fullscreen-edges.pdf").apply { writeText("%PDF-1.7 fixture") }
            app.openUri(Uri.fromFile(file), "application/pdf")
        }
        compose.waitUntil(15000) {
            var ready = false
            compose.runOnIdle { ready = app.ready && app.readerSession is PdfReaderSession }
            ready
        }
        compose.runOnIdle {
            app.display.set(true)
        }
        fun assertEdges() {
            val window = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val canvas = compose.onNodeWithTag("reader-canvas").fetchSemanticsNode().boundsInRoot
            assertEquals(window.top, canvas.top, .5f)
            assertEquals(window.bottom, canvas.bottom, .5f)
            assertEquals(window.left, canvas.left, .5f)
            assertEquals(window.right, canvas.right, .5f)
            compose.onNodeWithTag("reader-document-progress").assertIsDisplayed()
        }
        assertEdges()
        compose.onNodeWithTag("reader-position-hint").assertDoesNotExist()
        compose.runOnIdle { (app.readerSession as PdfReaderSession).canvas.setZoom(2f, 100f, 100f) }
        assertEdges()
        compose.runOnIdle { app.display.set(false) }
        compose.onNodeWithTag("reader-next").assertIsDisplayed()
        val window = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val normal = compose.onNodeWithTag("reader-canvas").fetchSemanticsNode().boundsInRoot
        assertTrue(normal.top > window.top)
        assertTrue(normal.bottom < window.bottom)
    }

    @Test
    fun exitButtonReturnsToTheSameDocument() {
        enterFullscreen()
        val identity = compose.activity.current!!.uri
        compose.onNodeWithTag("reader-fullscreen-exit").assertIsDisplayed().performClick()
        compose.onNodeWithTag("reader-fullscreen-exit").assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(compose.activity.display.active())
            assertEquals(identity, compose.activity.current!!.uri)
        }
    }

    @Test
    fun fullscreenClosesPageTextAndRestoresOnlyTheOpeningButtonAfterExit() {
        enterFullscreen()
        val app = compose.activity
        compose.runOnIdle {
            app.display.set(false)
            app.toggleSource()
            assertTrue(app.sourceOpen)
        }
        compose.waitUntil(6000) {
            var loaded = false
            compose.runOnIdle { loaded = app.code != null }
            loaded
        }
        compose.onNodeWithTag("reader-source").assertIsDisplayed().assertIsOn()
        compose.runOnIdle {
            app.display.set(true)
            assertFalse(app.sourceOpen)
            assertFalse(app.expanded)
            assertNull(app.code)
            assertFalse(app.workspace.value.sourceVisible)
            app.toggleSource()
            assertFalse(app.sourceOpen)
            val pdf = app.readerSession as PdfReaderSession
            val page = pdf.canvas.currentPage()
            pdf.textDialog(2)
            assertEquals(page, pdf.canvas.currentPage())
            assertFalse(app.sourceOpen)
        }
        compose.onNodeWithTag("reader-source").assertDoesNotExist()
        compose.onNodeWithTag("reader-fullscreen-exit").performClick()
        compose.onNodeWithTag("reader-source").assertIsDisplayed().assertIsOff().performClick()
        compose.runOnIdle { assertTrue(app.sourceOpen) }
    }

    @Test
    fun exitPreferenceHidesTheButtonAndPositionHintExpires() {
        enterFullscreen()
        compose.runOnIdle {
            val app = compose.activity
            app.prefs.edit().putBoolean(ReaderDisplay.EXIT_FAB, false)
                .putBoolean(ReadingHintOptions.ENABLED, true).putString(ReadingHintOptions.FIELDS, "chapter")
                .putInt(ReadingHintOptions.DURATION, 750).apply()
            app.display.refresh()
            app.display.hint()
        }
        compose.onNodeWithTag("reader-fullscreen-exit").assertDoesNotExist()
        compose.onNodeWithText("First").assertIsDisplayed()
        compose.runOnIdle {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800))
        }
        compose.onNodeWithTag("reader-position-hint").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(compose.activity.display.active())
            compose.activity.onBackPressedDispatcher.onBackPressed()
            assertFalse(compose.activity.display.active())
        }
    }
}
