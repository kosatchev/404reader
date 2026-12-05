package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.DocumentLoader

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class ModalComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app
        get() = compose.activity

    private fun await(condition: () -> Boolean) =
        compose.waitUntil(15000) {
            var ready = false
            compose.runOnIdle { ready = condition() }
            ready
        }

    @Test
    fun passwordCanBeRetriedThroughTheActualDialogAndIsNeverSaved() {
        compose.runOnIdle {
            app.pdfFactory = DocumentLoader.PdfFactory { _, password ->
                if (password != "secret") throw IOException("pdf_password")
                PdfReaderTest.FakePdf()
            }
            val file = File(app.filesDir, "locked.pdf").apply { writeText("%PDF-1.7 test") }
            app.openUri(Uri.fromFile(file), "application/pdf")
        }
        await { app.prompt is ReaderModal.Password }
        compose.onNodeWithTag("pdf-password").performTextInput("wrong")
        compose.onNodeWithTag("pdf-password-open").performClick()
        await { app.prompt is ReaderModal.Password }
        compose.onNodeWithText(app.s(R.string.pdf_password_wrong)).assertIsDisplayed()
        compose.onNodeWithTag("pdf-password").assertTextEquals(app.s(R.string.pdf_password), "")
        compose.onNodeWithTag("pdf-password").performTextInput("secret")
        compose.onNodeWithTag("pdf-password-open").performClick()
        await { app.ready && app.readerSession is PdfReaderSession }
        compose.onNodeWithTag("pdf-password").assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(app.current!!.json().toString().contains("secret"))
            assertFalse(app.prefs.all.toString().contains("secret"))
        }
    }

    @Test
    fun engineErrorDetailsAreSelectableAndCopiedThroughCompose() {
        compose.runOnIdle {
            app.pdfFactory = DocumentLoader.PdfFactory { _, _ ->
                throw IOException("pdf_engine", UnsatisfiedLinkError("missing test engine"))
            }
            val file = File(app.filesDir, "engine.pdf").apply { writeText("%PDF-1.7 test") }
            app.openUri(Uri.fromFile(file), "application/pdf")
        }
        await { app.prompt is ReaderModal.Message }
        compose.onNodeWithText(app.s(R.string.pdf_engine_error)).assertIsDisplayed()
        compose.onNodeWithText(app.s(R.string.error_details)).performClick()
        compose.onNodeWithTag("reader-page-text").assertIsDisplayed()
        compose.onNodeWithTag("reader-copy-text").performClick()
        compose.runOnIdle {
            assertNull(app.prompt)
            val text =
                (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .primaryClip!!
                    .getItemAt(0)
                    .text
                    .toString()
            assertTrue(text.contains("missing test engine"))
            assertTrue(text.contains("API 29"))
        }
    }

    @Test
    fun menuNavigatesToHelpAndConfirmationCancelsOrCommitsExactlyOnce() {
        compose.onNodeWithTag("application-menu").performClick()
        compose.onNodeWithTag("reader-tool:7").performClick()
        compose.onNodeWithTag("app-settings").performScrollToNode(hasText(app.s(R.string.help)))
        compose.onNodeWithText(app.s(R.string.help)).performClick()
        compose.onNodeWithTag("screen-title").assertTextEquals(app.s(R.string.help))
        var commits = 0
        compose.runOnIdle {
            app.confirm("Confirm test", "Accepted command", R.string.delete) { commits++ }
        }
        compose.onNodeWithText(app.s(R.string.cancel)).performClick()
        compose.runOnIdle {
            assertEquals(0, commits)
            app.confirm("Confirm test", "Accepted command", R.string.delete) { commits++ }
        }
        compose.onNodeWithText(app.s(R.string.delete)).performClick()
        compose.runOnIdle {
            assertEquals(1, commits)
            assertNull(app.prompt)
        }
    }

    @Test
    fun licensesDialogShowsApplicationLicenseAndKeepsComponentNotices() {
        compose.runOnIdle { app.showLicenses() }
        await { app.prompt is ReaderModal.Text }
        compose.onNodeWithTag("reader-page-text").assertIsDisplayed()
        compose.onNodeWithText(app.s(R.string.pdf_licenses)).assertIsDisplayed()
        compose.runOnIdle {
            val notice = (app.prompt as ReaderModal.Text).text
            assertTrue(notice.startsWith("404reader\nCopyright 2026 404reader contributors"))
            assertTrue(notice.contains("TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION"))
            assertTrue(notice.contains("PdfiumAndroidKt 2.0.3"))
            assertTrue(notice.contains("GNU LESSER GENERAL PUBLIC LICENSE"))
        }
    }

}
