package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.EbookTest
import app.reader404.reader.DocumentKind
import app.reader404.reader.DocumentButtons

import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.time.Duration
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class BookControlsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app
        get() = compose.activity

    private fun await(condition: () -> Boolean) {
        compose.waitUntil(15000) {
            var result = false
            compose.runOnIdle { result = condition() }
            result
        }
    }

    private fun finish(reader: BookReaderSession) {
        compose.runOnIdle { reader.view.webViewClient.onPageFinished(reader.view, reader.view.url) }
        await { app.ready }
    }

    private fun open(name: String = "reader3.epub"): BookReaderSession {
        // Each test owns its book and portable sidecar; the shared source fixture
        // must not resume a chapter saved by a different test/Application.
        val file = java.io.File(app.filesDir, name)
        EbookTest.fixture(name).copyTo(file, overwrite = true)
        compose.runOnIdle {
            app.openUri(Uri.fromFile(file), DocumentKind.mime(name))
        }
        await { app.readerSession is BookReaderSession }
        return (app.readerSession as BookReaderSession).also { reader ->
            await { !reader.chapterPending && reader.view.url?.startsWith("https://" + reader.book.host) == true }
            compose.runOnIdle { assertEquals(200, reader.intercept(Uri.parse(reader.view.url))?.statusCode) }
            finish(reader)
        }
    }

    @Test
    fun applicationMenuAndDocumentMenuKeepTheirOwnCommands() {
        open()
        compose.onNodeWithTag("application-menu")
            .assertContentDescriptionEquals(app.s(R.string.application_menu)).performClick()
        compose.onNodeWithTag("reader-tool:7").assertTextEquals(app.s(R.string.settings))
        compose.onNodeWithTag("reader-tool:4").assertDoesNotExist()
        compose.runOnIdle { app.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.document_view}").assertIsDisplayed()
        compose.onNodeWithTag("reader-tool:4").assertDoesNotExist()
        compose.onNodeWithTag("reader-tool:7").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(app.tools().any { it.id == R.string.open_with })
            assertTrue(app.tools().any { it.id == R.string.share_document })
            assertFalse(app.documentTools().any { it.id == R.string.document_file })
            assertFalse(app.tools().any { it.title == app.s(R.string.reading_theme) })
        }

    }

    @Test
    fun sourceAndFullscreenKeepTheDocumentWebViewAndUseTheSharedFooter() {
        compose.runOnIdle { app.prefs.edit().putInt(DocumentButtons.Group.TEXT.key, DocumentButtons.Action.SOURCE.bit).apply() }
        val reader = open()
        val web = reader.view
        compose.onNodeWithTag("reader-source").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertTrue("Source button must open the source panel", app.sourceOpen) }
        await { app.sourceOpen && app.code != null }
        compose.runOnIdle {
            assertSame(web, app.page)
            app.closeSource()
            app.display.set(true)
        }
        compose.onNodeWithTag("reader-source").assertDoesNotExist()
        compose.runOnIdle { app.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("reader-source").assertIsDisplayed()
        compose.runOnIdle {
            assertSame(web, reader.view)
            assertSame(reader, app.readerSession)
        }
    }

    @Test
    @Config(shadows = [ActivityTest.Workers::class, HeadlessBookSearch.Browser::class])
    fun searchFindsAndOpensTheChapterThroughComposeAndCancelsOnDismissal() {
        val reader = open()
        compose.onNodeWithTag("document-search").performClick()
        compose.runOnIdle { HeadlessBookSearch.prepare(reader) }
        compose.onNodeWithTag("document-search-input").performTextInput("ORCHID505")
        compose.runOnIdle { HeadlessBookSearch.advanceQuery() }
        await { !app.busySearch && app.searchTotal == 2 }
        compose.runOnIdle {
            assertTrue(app.finding && app.searchWholeDocument)
            assertEquals("ORCHID505", app.query)
        }
        compose.onNodeWithTag("document-search").performClick()
        compose.onNodeWithTag("document-search-input").assertDoesNotExist()
        compose.runOnIdle { assertFalse(app.finding); assertFalse(reader.indexing) }

    }

    @Test
    fun typographyChoiceReloadsTheSameWebViewAndKeepsTheStoredParagraph() {
        val reader = open()
        val web = reader.view
        compose.runOnIdle {
            app.current!!.bookAnchor = "3"
            app.current!!.bookOffset = .4f
            ViewerSettingsUi.typography(app)
        }
        compose.onNodeWithText(app.s(R.string.book_font)).performClick()
        compose.onNodeWithText(app.s(R.string.book_mono)).performClick()
        compose.runOnIdle {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        }
        finish(reader)
        compose.runOnIdle {
            assertEquals(3, app.prefs.getInt("book_font", -1))
            assertTrue(reader.book.readerCss.contains("font-family:monospace"))
            assertEquals("3", app.current!!.bookAnchor)
            assertEquals(.4f, app.current!!.bookOffset, .001f)
            assertSame(web, reader.view)
        }
    }

    @Test
    fun footnoteUsesSelectableComposeTextAndLeavesTheReadingChapterOpen() {
        val reader = open()
        val chapter = app.current!!.chmPath
        compose.runOnIdle {
            val target = requireNotNull(reader.book.target("глава%201.xhtml#note", chapter))
            assertTrue("The displayed chapter registered its footnote", reader.book.isNote(target))
            reader.open(target, "")
        }
        await { reader.dialog is BookDialog.Text }
        compose.onNodeWithTag("reader-page-text").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.close)).performClick()
        compose.runOnIdle {
            assertNull(reader.dialog)
            assertEquals(chapter, app.current!!.chmPath)
            assertSame(reader, app.readerSession)
        }
    }
}
