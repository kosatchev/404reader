package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.EbookTest
import app.reader404.reader.DocumentKind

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
        compose.runOnIdle {
            app.openUri(Uri.fromFile(EbookTest.fixture(name)), DocumentKind.mime(name))
        }
        await { app.readerSession is BookReaderSession }
        return (app.readerSession as BookReaderSession).also { reader ->
            compose.runOnIdle { reader.intercept(Uri.parse(reader.view.url)) }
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
        compose.onNodeWithTag("reader-tool:${R.string.search}").performClick()
        compose.onNodeWithTag("reader-tool:4").assertTextEquals(app.s(R.string.chm_search_book))
        compose.onNodeWithTag("reader-tool:7").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(app.documentTools().any { it.id == R.string.document_file })
            assertFalse(app.documentTools().any { it.id == R.string.fullscreen })
            assertFalse(app.tools().any { it.title == app.s(R.string.reading_theme) })
        }
    }

    @Test
    fun sourceAndFullscreenKeepTheDocumentWebViewAndUseTheSharedFooter() {
        val reader = open()
        val web = reader.view
        compose.onNodeWithTag("reader-source").assertIsDisplayed().performClick()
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
    fun searchFindsAndOpensTheChapterThroughComposeAndCancelsOnDismissal() {
        val reader = open()
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.search}").performClick()
        compose.onNodeWithTag("reader-tool:4").performClick()
        compose.onNodeWithTag("book-search-query").performTextInput("ORCHID505")
        compose.runOnIdle {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        }
        await { !reader.indexing && reader.results.size == 2 }
        val result = reader.results[1]
        compose.onNodeWithTag("book-search-result:${result.path}").performScrollTo().performClick()
        finish(reader)
        compose.onNodeWithTag("book-search-query").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(result.path, app.current!!.chmPath)
            assertTrue(app.finding)
            assertEquals("ORCHID505", app.query)
        }
        compose.runOnIdle { reader.searchDialog() }
        compose.onNodeWithText(app.getString(R.string.close)).performClick()
        compose.runOnIdle {
            assertFalse(reader.searchVisible)
            assertFalse(reader.indexing)
        }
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
            reader.open(requireNotNull(reader.book.target("глава%201.xhtml#note", chapter)), "")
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
