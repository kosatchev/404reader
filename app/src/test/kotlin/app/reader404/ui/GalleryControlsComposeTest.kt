package app.reader404.ui

import app.reader404.MainActivity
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
        compose.runOnIdle {
            app.openUri(
                Uri.fromFile(ComicTest.fixture("reader.cbz")),
                "application/vnd.comicbook+zip",
            )
        }
        await { app.ready && app.readerSession is ImageReaderSession }
        return (app.readerSession as ImageReaderSession).also {
            compose.runOnIdle { it.active(false) }
        }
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
        compose.onNodeWithTag("reader-tool:1").performClick()
        compose.runOnIdle { assertEquals(PdfReadMode.PAGED, reader.canvas.mode) }
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:3").performClick()
        compose.runOnIdle { assertTrue(reader.canvas.crop) }
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:5").performScrollTo().performClick()
        compose.onNodeWithTag("reader-tool:106").performClick()
        compose.runOnIdle {
            assertEquals(6, reader.canvas.columns)
            assertEquals(6, app.prefs.getInt("image_thumbnail_columns", 0))
        }
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:7").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(app.prefs.getBoolean(ImageSettings.AUTO_VIDEO, false)) }
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:8").performScrollTo().performClick()
        compose.runOnIdle {
            assertFalse(app.prefs.getBoolean(ImageSettings.AUTO_ANIMATION, true))
            assertSame(reader, app.readerSession)
        }
    }
}
