package app.reader404.ui

import app.reader404.reader.PageThemeScope
import app.reader404.reader.ContentRotation

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.OcrTest
import app.reader404.formats.PdfEngine
import app.reader404.formats.PdfReadMode
import app.reader404.reader.DocumentLoader
import app.reader404.reader.ReadingTheme

import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class PdfControlsComposeTest {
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

    private fun open(engine: PdfEngine = PdfReaderTest.FakePdf()): PdfReaderSession {
        compose.runOnIdle {
            app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> engine }
            val file = File(app.filesDir, "controls.pdf").apply { writeText("%PDF-1.7 fixture") }
            app.openUri(Uri.fromFile(file), "application/pdf")
        }
        await { app.ready && app.readerSession is PdfReaderSession }
        return app.readerSession as PdfReaderSession
    }

    @Test
    fun sharedThemeDialogRefreshesTheExistingPdfAndKeepsChromeUnchanged() {
        val pdf = open()
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.document_view}").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.reading_theme}").performClick()
        compose.onNodeWithText(app.getString(R.string.reading_theme_night_blue)).performScrollTo().performClick()
        compose.onNodeWithTag("theme-documents:MONOCHROME").performScrollTo().performClick()
        compose.onNodeWithTag("theme-save").performClick()
        compose.runOnIdle {
            assertSame(pdf, app.readerSession)
            assertEquals(0xff142132.toInt(), pdf.canvas.pageColors!!.background)
            assertEquals(PageThemeScope.MONOCHROME, pdf.canvas.pageColors!!.scope)
            assertFalse(app.dark)
            assertEquals(PageThemeScope.OFF, PageThemeScope.selected(app.prefs, PageThemeScope.IMAGES))
        }
        compose.runOnIdle { ReadingThemeUi.choose(app) }
        compose.onNodeWithTag("theme-documents:OFF").performScrollTo().performClick()
        compose.onNodeWithTag("theme-save").performClick()
        compose.runOnIdle {
            assertNull(pdf.canvas.pageColors)
            pdf.themePages(PageThemeScope.ALL)
            app.openAux("settings")
            app.prefs.edit().putString(ReadingTheme.KEY, "paper_brown").apply()
            ReadingThemeUi.refresh(app)
            assertFalse(app.settingsReload)
            app.applySettings()
            assertSame(pdf, app.readerSession)
        }
    }

    @Test
    fun pageEntryKeepsInvalidInputOpenAndNavigatesOnlyWithinTheDocument() {
        val pdf = open()
        compose.onNodeWithTag("reader-previous").assertIsNotEnabled()
        compose.runOnIdle { pdf.pageDialog() }
        compose.onNodeWithTag("reader-page-number").performTextReplacement("999")
        compose.onNodeWithTag("reader-page-go").performClick()
        compose.onNodeWithText(app.getString(R.string.pdf_page_range, 4)).assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, pdf.canvas.currentPage()) }
        compose.onNodeWithTag("reader-page-number").performTextReplacement("3")
        compose.onNodeWithTag("reader-page-go").performClick()
        await { pdf.canvas.currentPage() == 2 }
        compose.onNodeWithTag("reader-page-number").assertDoesNotExist()
        compose.onNodeWithTag("reader-previous").assertIsEnabled().performClick()
        await { pdf.canvas.currentPage() == 1 }
    }

    @Test
    fun viewMenuChangesTheDocumentRotationSwitchInFormatSettings() {
        open()
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.document_view}").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.content_auto_rotate}").performScrollTo().performClick()
        compose.runOnIdle {
            val toggles = FormatSettingsSnapshot.read(app).toggles
            assertTrue(toggles.single { it.key == ContentRotation.DOCUMENTS }.enabled)
            assertFalse(toggles.single { it.key == ContentRotation.IMAGES }.enabled)
            assertFalse(toggles.single { it.key == ContentRotation.MEDIA }.enabled)
        }
    }

    @Test
    fun menuChangesCropColumnsAndReadingModeAndFullscreenRemovesTheFooter() {
        val pdf = open()
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.document_view}").performClick()
        compose.onNodeWithTag("reader-tool:13").performClick()
        compose.runOnIdle {
            assertTrue(pdf.canvas.cropEnabled)
            assertTrue(app.prefs.getBoolean("pdf_crop_margins", false))
        }
        compose.runOnIdle { ZoomSettingsUi.layouts(app) }
        compose.onNodeWithTag("layout-step:grid3").performScrollTo().performClick()
        compose.onNodeWithTag("layout-step:grid4").performScrollTo().performClick()
        compose.onNodeWithText(app.getString(android.R.string.ok)).performClick()
        compose.runOnIdle { assertEquals(4, pdf.canvas.thumbnailColumns) }
        compose.onNodeWithTag("reader-tools").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.document_view}").performClick()
        compose.onNodeWithTag("reader-tool:21").performClick()
        compose.runOnIdle {
            assertEquals(PdfReadMode.PAGED, pdf.canvas.readMode)
            app.display.set(true)
        }
        compose.onNodeWithTag("reader-tools").assertDoesNotExist()
        compose.runOnIdle { app.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("reader-tools").assertIsDisplayed()
    }

    @Test
    fun pageTextIsSelectableAndCopyUsesTheCompleteOriginalText() {
        val pdf = open()
        compose.runOnIdle { pdf.textDialog(0) }
        await { app.code != null }
        compose.runOnIdle {
            app.code!!.let {
                it.webViewClient.shouldInterceptRequest(it, ActivityTest.sourceRequest(SourceViewClient.DOCUMENT_URL))
                it.webViewClient.onPageFinished(it, SourceViewClient.DOCUMENT_URL)
            }
        }
        await { app.sourceReady }
        compose.onNodeWithTag("reader-source").assertIsOn()
        compose.runOnIdle { assertEquals("Поиск needle first", app.sourceText); app.copySource() }
        compose.runOnIdle {
            val clipboard =
                app.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
            assertEquals("Поиск needle first", clipboard.primaryClip!!.getItemAt(0).text.toString())
        }
    }

    @Test
    fun ocrDialogAndCancelButtonKeepTheCompletedPageAndShowTheSummary() {
        val fixture = OcrTest().apply { context = RuntimeEnvironment.getApplication() }
        val harness = fixture.Harness("compose-cancel-${System.nanoTime()}").apply { pauseCall = 2 }
        val pdf = open(harness.engine)
        compose.runOnIdle { pdf.startOcr(true) }
        compose.onNodeWithTag("ocr-skip").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithTag("ocr-start").performClick()
        await { harness.paused.count == 0L && pdf.ocr.progress == 25 }
        compose.onNodeWithTag("ocr-cancel").assertIsEnabled().performClick()
        await { !harness.engine.busy() && pdf.ocr.progress == null }
        compose
            .onNodeWithTag("ocr-status")
            .assertTextContains(app.getString(R.string.ocr_cancelled), substring = true)
        compose.runOnIdle {
            assertNotNull(harness.engine.layer(0))
            assertNull(harness.engine.layer(1))
        }
        compose.onNodeWithTag("ocr-cancel").performClick()
        compose.onNodeWithTag("ocr-status").assertDoesNotExist()
    }
}
