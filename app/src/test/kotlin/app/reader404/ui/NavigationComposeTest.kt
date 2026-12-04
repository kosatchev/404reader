package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.DocumentLoader

import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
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
internal class NavigationComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun await(condition: () -> Boolean) {
        compose.waitUntil(15000) {
            var result = false
            compose.runOnIdle { result = condition() }
            result
        }
    }

    private fun open(): PdfReaderSession {
        val app = compose.activity
        compose.runOnIdle {
            app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> PdfReaderTest.FakePdf() }
            val file = File(app.filesDir, "navigation.pdf").apply { writeText("%PDF-1.7 fixture") }
            app.openUri(Uri.fromFile(file), "application/pdf")
        }
        await { app.ready && app.readerSession is PdfReaderSession }
        return app.readerSession as PdfReaderSession
    }

    private fun loaded(count: Int) =
        compose.activity.bookmarks.dialog?.data?.let {
            !it.loading && it.count == count && (count == 0 || it.windows.isNotEmpty())
        } == true

    @Test
    fun horizontalSwipesSwitchTheChapterAndBookmarkTabs() {
        open()
        compose.runOnIdle { compose.activity.bookmarks.show(false) }
        compose.onNodeWithTag("navigation-items").performTouchInput { swipeLeft() }
        await { compose.activity.bookmarks.dialog?.bookmarks == true }
        compose.onNodeWithTag("navigation-bookmarks-tab").assertIsSelected()
        compose.onNodeWithTag("navigation-items").performTouchInput { swipeRight() }
        await { compose.activity.bookmarks.dialog?.bookmarks == false }
        compose.onNodeWithTag("navigation-chapters-tab").assertIsSelected()
    }

    @Test
    fun tabsSelectTheNavigationModeAndBookmarkRowsOpenTheirOwnPage() {
        val pdf = open()
        val app = compose.activity
        compose.runOnIdle {
            app.store.places.addPage(requireNotNull(app.current), 0)
            app.store.places.addPage(requireNotNull(app.current), 2)
            app.bookmarks.show(false)
        }
        compose.onNodeWithTag("navigation-chapters-tab").assertIsSelected()
        compose.onNodeWithText("First").assertIsDisplayed()
        compose.onNodeWithTag("navigation-bookmarks-tab").performClick().assertIsSelected()
        await { loaded(2) }
        compose.runOnIdle { assertTrue(app.bookmarks.mode()) }
        val mark = requireNotNull(app.bookmarks.dialog).data.row(1)!!
        compose.onNodeWithTag("navigation-bookmark:${mark.id}").performClick()
        await { pdf.canvas.currentPage() == 2 }
        compose.onNodeWithTag("navigation-items").assertDoesNotExist()
        compose.runOnIdle { assertNull(app.bookmarks.dialog) }
    }

    @Test
    fun anEmptyBookmarkTabCanCaptureTheCurrentPage() {
        open()
        val app = compose.activity
        compose.runOnIdle { app.bookmarks.show(true) }
        await { loaded(0) }
        compose.onNodeWithText(app.getString(R.string.empty_bookmarks)).assertIsDisplayed()
        compose.onNodeWithTag("navigation-add").assertIsDisplayed().performClick()
        await { loaded(1) }
        compose.runOnIdle {
            assertEquals(
                0,
                requireNotNull(app.bookmarks.dialog).data.row(0)!!.document.restore().pdfPage,
            )
            assertTrue(app.bookmarks.mode())
        }
    }

    @Test
    fun bookmarkRenameAndFilteringPreserveTheChapterQuerySeparately() {
        open()
        val app = compose.activity
        compose.runOnIdle {
            app.store.places.addPage(requireNotNull(app.current), 0)
            app.store.places.addPage(requireNotNull(app.current), 2)
            app.bookmarks.show(false)
        }
        compose.onNodeWithTag("navigation-filter").performTextInput("First")
        compose.onNodeWithText("Second").assertDoesNotExist()
        compose.onNodeWithTag("navigation-bookmarks-tab").performClick()
        await { loaded(2) }
        assertEquals(
            "",
            compose
                .onNodeWithTag("navigation-filter")
                .fetchSemanticsNode()
                .config[SemanticsProperties.EditableText]
                .text,
        )
        val mark = requireNotNull(app.bookmarks.dialog).data.row(0)!!
        compose.onNodeWithTag("navigation-more:${mark.id}").performClick()
        compose.onNodeWithText(app.getString(R.string.file_rename)).performClick()
        compose.onNodeWithTag("bookmark-name").performTextReplacement("100%_Готово")
        compose.onNodeWithTag("bookmark-name-save").performClick()
        await { app.bookmarks.dialog?.data?.row(0)?.title == "100%_Готово" }
        compose.onNodeWithTag("navigation-filter").performTextInput("%_ГОТОВО")
        await { loaded(1) }
        compose.onNodeWithText("100%_Готово").assertIsDisplayed()
        compose.onNodeWithTag("navigation-chapters-tab").performClick()
        compose.onNodeWithTag("navigation-filter").assertTextContains("First")
        compose.onNodeWithText("Second").assertDoesNotExist()
        compose.onNodeWithTag("navigation-bookmarks-tab").performClick()
        compose.onNodeWithTag("navigation-filter").assertTextContains("%_ГОТОВО")
        await { loaded(1) }
    }
}
