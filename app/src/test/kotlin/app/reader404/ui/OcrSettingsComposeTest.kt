package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.OcrProfile
import app.reader404.formats.OcrTest
import app.reader404.reader.DocumentLoader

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
internal class OcrSettingsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun await(condition: () -> Boolean) {
        compose.waitUntil(timeoutMillis = 10000) {
            var done = false
            compose.runOnIdle { done = condition() }
            done
        }
    }

    @Test
    fun qualityPickerKeepsPdfOpenAndSwitchesSearchBetweenTheTwoIndependentOcrLayers() {
        val fixture = OcrTest().apply { context = RuntimeEnvironment.getApplication() }
        val harness = fixture.Harness("compose-ui-doc")
        val app = compose.activity
        lateinit var pdf: PdfReaderSession
        try {
            compose.runOnIdle {
                app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> harness.engine }
                val file = File(app.filesDir, "ocr-compose-ui.pdf")
                file.writeText("%PDF-1.7\nfixture")
                app.openUri(Uri.fromFile(file), "application/pdf")
            }
            await {
                app.ready && app.readerSession is PdfReaderSession
            }
            compose.runOnIdle {
                pdf = app.readerSession as PdfReaderSession
                pdf.beginOcr(0, 0, false)
            }
            await {
                !harness.engine.busy() && harness.engine.layer(0) != null
            }
            await { pdf.ocr.progress == null }
            compose.runOnIdle {
                app.startSearch(false)
                app.changeSearch("Москва")
            }
            await { !app.busySearch && app.searchTotal == 1 }
            compose.runOnIdle {
                app.openAux("settings")
                app.ocrQualityDialog()
            }
            compose
                .onNodeWithText(app.getString(R.string.ocr_best))
                .assertIsDisplayed()
                .performClick()
            compose.runOnIdle {
                assertEquals(OcrProfile.BEST, OcrProfile.selected(app.prefs))
                assertSame(pdf, app.readerSession)
                assertEquals("settings", app.screen)
                app.leaveAux()
                assertEquals("home", app.screen)
                assertEquals("Москва", app.query)
            }
            await { !app.busySearch && app.searchTotal == 0 }
            compose.runOnIdle {
                assertSame(pdf, app.readerSession)
                assertEquals(OcrProfile.BEST, harness.engine.profile())
                app.openAux("settings")
                app.ocrQualityDialog()
            }
            compose.onNodeWithText(app.getString(R.string.ocr_fast)).performClick()
            compose.runOnIdle {
                assertEquals(OcrProfile.FAST, OcrProfile.selected(app.prefs))
                assertSame(pdf, app.readerSession)
                assertEquals("settings", app.screen)
                app.leaveAux()
                assertEquals("home", app.screen)
                assertEquals("Москва", app.query)
            }
            await { !app.busySearch && app.searchTotal == 1 }
            compose.runOnIdle {
                assertSame(pdf, app.readerSession)
                assertEquals(1, harness.calls.get())
                assertEquals(OcrProfile.FAST, harness.engine.profile())
            }
        } finally {
            compose.runOnIdle {
                app.closeReader()
                harness.engine.close()
            }
        }
    }
}
