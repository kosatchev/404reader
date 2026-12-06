package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.SpreadPdfEngineTest
import app.reader404.library.ReadingBookmark
import app.reader404.reader.DocumentLoader
import app.reader404.reader.PageSequence
import app.reader404.reader.SpreadSettings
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
internal class SpreadReaderComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity
    private fun await(condition: () -> Boolean) {
        compose.waitUntil(15000) {
            var ready = false
            compose.runOnIdle { ready = condition() }
            ready
        }
    }
    private fun open(): PdfReaderSession {
        compose.runOnIdle {
            app.prefs.edit().putInt(SpreadSettings.DOCUMENTS, 1).apply()
            app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> SpreadPdfEngineTest.Source() }
            val file = File(app.filesDir, "spread-controls.pdf").apply { writeText("%PDF-1.7 test input") }
            app.openUri(Uri.fromFile(file), "application/pdf")
        }
        await { app.ready && app.readerSession is PdfReaderSession && (app.readerSession as PdfReaderSession).canvas.getWidth() > 0 }
        return app.readerSession as PdfReaderSession
    }
    private fun after(previous: PdfReaderSession): PdfReaderSession {
        await { app.ready && app.readerSession !== previous && app.readerSession is PdfReaderSession &&
            (app.readerSession as PdfReaderSession).canvas.getWidth() > 0 }
        return app.readerSession as PdfReaderSession
    }

    @Test fun canonicalSideSurvivesReopeningInTheOppositeDirectionAndDisablingTheSplit() {
        var pdf = open()
        compose.runOnIdle {
            assertEquals(4, pdf.pageEngine.sizes().size)
            pdf.go(1, false)
            app.savePosition()
            assertEquals(0, app.current!!.pdfPage)
            assertEquals(2, app.current!!.pageHalf)
            SpreadSettings.choose(app.prefs, app.current!!.id(), SpreadSettings.Configuration(SpreadSettings.Method.HALF, SpreadSettings.Order.RIGHT))
            app.open(app.current!!.copy(), false, false, false)
        }
        pdf = after(pdf)
        compose.runOnIdle {
            assertEquals(0, pdf.canvas.currentPage())
            assertEquals("RightTitle\nRightBody", pdf.pageEngine.text(0))
            app.savePosition()
            SpreadSettings.choose(app.prefs, app.current!!.id(), SpreadSettings.Configuration(SpreadSettings.Method.OFF, SpreadSettings.Order.RIGHT))
            app.open(app.current!!.copy(), false, false, false)
        }
        pdf = after(pdf)
        compose.runOnIdle {
            assertEquals(2, pdf.pageEngine.sizes().size)
            assertEquals(0, pdf.canvas.currentPage())
        }
    }

    @Test fun keepingACoverWholeRetainsTheOriginalBookmarkAndAllOtherHalves() {
        var pdf = open()
        lateinit var mark: ReadingBookmark
        compose.runOnIdle {
            pdf.go(1, false)
            app.savePosition()
            mark = ReadingBookmark("right", app.current!!.copy(), "Right", "Right", "page", false, 0, 0, 1)
            ReaderToolEntry.find(pdf.tools(), R.string.spread_page_rule)!!.activate()
        }
        compose.onNode(hasText(app.s(R.string.spread_keep_whole)) and hasAnyAncestor(isDialog())).performClick()
        pdf = after(pdf)
        compose.runOnIdle {
            assertEquals(3, pdf.pageEngine.sizes().size)
            assertEquals(0, pdf.sequence.part(0).half)
            assertTrue(pdf.openBookmark(mark))
            assertEquals(0, pdf.canvas.currentPage())
            pdf.go(2, false)
            app.savePosition()
            assertEquals(1, app.current!!.pdfPage)
            assertEquals(2, app.current!!.pageHalf)
        }
    }

    @Test fun directionIsRememberedIndependentlyWhenTheSplittingMethodIsDisabled() {
        open()
        compose.runOnIdle {
            SpreadSettings.saveDefaults(app.prefs, SpreadSettings.DOCUMENTS,
                SpreadSettings.Configuration(SpreadSettings.Method.AUTO, SpreadSettings.Order.RIGHT))
            SpreadUi.chooseDefault(app, false)
        }
        compose.onNodeWithText(app.s(R.string.spread_right_first)).assertIsEnabled()
        compose.onNodeWithText(app.s(R.string.spread_off)).performClick()
        compose.onNodeWithText(app.s(R.string.spread_right_first)).assertIsNotEnabled()
        compose.onNodeWithText(app.s(R.string.spread_apply)).performClick()
        compose.runOnIdle {
            val value = SpreadSettings.defaults(app.prefs, SpreadSettings.DOCUMENTS)
            assertEquals(SpreadSettings.Method.OFF, value.method)
            assertEquals(SpreadSettings.Order.RIGHT, value.order)
        }
    }
    @Test fun sharedModeLeavesControlsEditableAndChangesGlobalDefaults() {
        open()
        val id=app.current!!.id()
        compose.runOnIdle {SpreadUi.document(app,false,id)}
        compose.onNodeWithText(app.s(R.string.spread_use_defaults)).assertIsOn()
        compose.onNodeWithText(app.s(R.string.spread_auto)).assertIsEnabled().performClick()
        compose.onNodeWithText(app.s(R.string.spread_right_first)).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText(app.s(R.string.spread_right_first)).assertIsSelected()
        compose.onNodeWithText(app.s(R.string.spread_apply)).performClick()
        compose.runOnIdle {
            assertFalse(SpreadSettings.overridden(app.prefs,id))
            assertEquals(SpreadSettings.Method.AUTO,SpreadSettings.defaults(app.prefs,SpreadSettings.DOCUMENTS).method)
            assertEquals(SpreadSettings.Order.RIGHT,SpreadSettings.defaults(app.prefs,SpreadSettings.DOCUMENTS).order)
        }
    }
    @Test fun formatDefaultsDoNotOverwriteTheExplicitModeOfAnOpenDocument() {
        val pdf = open()
        compose.runOnIdle {
            SpreadSettings.choose(app.prefs, app.current!!.id(), SpreadSettings.Configuration(SpreadSettings.Method.HALF, SpreadSettings.Order.RIGHT))
            app.openAux("settings")
            app.openFormatSettings()
        }
        val row = hasTestTag("setting:${R.string.spread_pages}") and
            hasAnyAncestor(hasTestTag("settings-group:${R.string.format_documents}"))
        compose.onNodeWithTag("format-settings").performScrollToNode(row)
        compose.onNode(row).performClick()
        compose.onNode(hasText(app.s(R.string.spread_off)) and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText(app.s(R.string.spread_apply)).performClick()
        compose.runOnIdle {
            assertEquals(0, app.prefs.getInt(SpreadSettings.DOCUMENTS, -1))
            assertEquals(PageSequence.Mode.RIGHT_FIRST, SpreadSettings.mode(app.prefs, SpreadSettings.DOCUMENTS, app.current!!.id()))
            assertFalse(app.settingsReload)
            assertSame(pdf, app.readerSession)
        }
    }
}
