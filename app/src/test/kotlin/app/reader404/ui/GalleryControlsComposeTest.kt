package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.reader.PageLayouts
import app.reader404.R
import app.reader404.formats.ComicTest
import app.reader404.formats.PdfReadMode
import app.reader404.media.ImageSettings

import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class GalleryControlsComposeTest {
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

    private fun comic(): ImageReaderSession {
        val file = java.io.File(app.filesDir, "reader.cbz")
        ComicTest.fixture(file.name).copyTo(file, overwrite = true)
        compose.runOnIdle {
            app.openUri(
                Uri.fromFile(file),
                "application/vnd.comicbook+zip",
            )
        }
        await { app.ready && app.readerSession is ImageReaderSession }
        return (app.readerSession as ImageReaderSession).also {
            compose.runOnIdle { it.active(false) }
        }
    }

    @Test
    fun comicPageThemeChangesWithoutReopeningTheArchiveAndSurvivesReopening() {
        val reader = comic()
        val archive = reader.comic
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.document_view}").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.reading_theme}").performClick()
        compose.onNodeWithText(app.getString(R.string.reading_theme_paper_blue)).performScrollTo().performClick()
        compose.onNodeWithTag("theme-images:MONOCHROME").performScrollTo().performClick()
        compose.onNodeWithTag("theme-save").performClick()
        compose.runOnIdle {
            assertSame(reader, app.readerSession)
            assertSame(archive, reader.comic)
            assertEquals(0xffFAF3E7.toInt(), reader.canvas.pageColors!!.background)
            app.open(app.current!!.copy(), false, false, false)
        }
        await { app.ready && app.readerSession is ImageReaderSession && app.readerSession !== reader }
        compose.runOnIdle { assertNotNull((app.readerSession as ImageReaderSession).canvas.pageColors) }
    }

    @Test
    fun comicUsesTheSharedFooterAndValidatesPageEntryWithoutLosingTheArchive() {
        val reader = comic()
        val archive = reader.comic
        compose.onNodeWithTag("reader-previous").assertIsNotEnabled()
        compose.onNodeWithTag("reader-next").performClick()
        await { reader.canvas.currentPage() == 1 }
        compose.runOnIdle { reader.pageDialog() }
        compose.onNodeWithTag("reader-page-number").performTextReplacement("0")
        compose.onNodeWithTag("reader-page-go").performClick()
        compose.onNodeWithText(app.getString(R.string.pdf_page_range, 3)).assertIsDisplayed()
        compose.onNodeWithTag("reader-page-number").performTextReplacement("3")
        compose.onNodeWithTag("reader-page-go").performClick()
        await { reader.canvas.currentPage() == 2 }
        compose.onNodeWithTag("reader-next").assertIsNotEnabled()
        compose.runOnIdle {
            assertSame(archive, reader.comic)
            assertEquals(3, reader.count)
        }
    }

    @Test
    fun galleryMenuChangesReadingAndPlaybackSettingsWithoutReplacingTheSession() {
        val reader = comic()
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.document_view}").performClick()
        compose.onNodeWithTag("reader-tool:1").performClick()
        compose.runOnIdle { assertEquals(PdfReadMode.PAGED, reader.canvas.mode) }
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.document_view}").performClick()
        compose.onNodeWithTag("reader-tool:3").performClick()
        compose.runOnIdle { assertTrue(reader.canvas.crop) }
        compose.runOnIdle { ZoomSettingsUi.layouts(app) }
        compose.onNodeWithTag("layout-step:grid3").performScrollTo().performClick()
        compose.onNodeWithTag("layout-step:grid5").performScrollTo().performClick()
        compose.onNodeWithText(app.getString(android.R.string.ok)).performClick()
        compose.runOnIdle {
            assertEquals(5, reader.canvas.columns)
            assertEquals(listOf(5), PageLayouts.columns(app.prefs))
        }
        compose.runOnIdle { app.openAux("settings") }
        compose.onNodeWithText(app.s(R.string.format_settings)).performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(app.s(R.string.video_autoplay)))
        compose.onNodeWithText(app.s(R.string.video_autoplay)).performClick()
        compose.runOnIdle { assertTrue(app.prefs.getBoolean(ImageSettings.AUTO_VIDEO, false)) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(app.s(R.string.animation_autoplay)))
        compose.onNodeWithText(app.s(R.string.animation_autoplay)).performClick()
        compose.runOnIdle {
            assertFalse(app.prefs.getBoolean(ImageSettings.AUTO_ANIMATION, true))
            assertSame(reader, app.readerSession)
        }
    }
}
