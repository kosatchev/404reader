package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.DocumentButtons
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class DocumentButtonsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity
    private fun await(condition: () -> Boolean) = compose.waitUntil(15000) {
        var ready = false
        compose.runOnIdle { ready = condition() }
        ready
    }
    private fun openPdf() {
        compose.runOnIdle {
            app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> PdfReaderTest.FakePdf() }
            val file = File(app.filesDir, "panel.pdf").apply { writeText("%PDF-1.7 fixture") }
            app.openUri(Uri.fromFile(file), "application/pdf")
        }
        await { app.ready && app.readerSession is PdfReaderSession }
    }

    @Test fun choicesHaveCheckboxIconAndTextAndCollapsedGroupsRememberTheirState() {
        compose.runOnIdle { app.openFormatSettings() }
        val group = DocumentButtons.Group.TEXT
        val action = compose.onNode(hasTestTag("setting:${R.string.document_panel_buttons}") and
            hasAnyAncestor(hasTestTag("settings-group:${group.label}")))
        action.performScrollTo().performClick()
        compose.onNodeWithTag("panel-choice:BOOKMARK").assertIsOn()
        compose.onNodeWithTag("panel-choice:SOURCE").assertIsOff().performScrollTo().performClick()
        for (choice in group.actions) {
            compose.onNodeWithTag("panel-choice-icon:${choice.name}", useUnmergedTree = true).assertExists()
            compose.onNode(hasText(app.s(choice.label(group))) and hasAnyAncestor(isDialog())).assertExists()
        }
        compose.onNodeWithTag("panel-choice:BOOKMARK").performScrollTo().performClick()
        compose.onNodeWithText(app.s(R.string.document_panel_done)).performClick()
        compose.runOnIdle { assertEquals(DocumentButtons.Action.SOURCE.bit, DocumentButtons.read(app.prefs, group)) }
        val header = compose.onNodeWithTag("format-group-toggle:${group.label}")
        header.performScrollTo().performClick()
        action.assertDoesNotExist()
        compose.runOnIdle { app.leaveAux(); app.openFormatSettings() }
        action.assertDoesNotExist()
        compose.onNodeWithTag("format-group-toggle:${group.label}").performClick()
        action.assertExists()
        compose.runOnIdle {
            assertFalse(app.prefs.getBoolean(group.collapsedKey, true))
            assertEquals(DocumentButtons.Action.SOURCE.bit, DocumentButtons.read(app.prefs, DocumentButtons.Group.DOCUMENTS))
        }
    }

    @Test fun emptyPanelUsesTheAgreedMenuOrderAndSourceRemainsAccessible() {
        openPdf()
        compose.onNodeWithTag("reader-source").assertIsDisplayed()
        compose.runOnIdle { app.prefs.edit().putInt(DocumentButtons.Group.DOCUMENTS.key, 0).apply() }
        compose.onNodeWithTag("reader-source").assertDoesNotExist()
        compose.onNodeWithTag("reader-position").assertIsDisplayed()
        compose.onNodeWithTag("reader-tools").performClick()
        var bottom = -1f
        for (entry in app.documentTools()) {
            val bounds = compose.onNodeWithTag("reader-tool:${entry.id}").getUnclippedBoundsInRoot()
            assertTrue(bounds.top.value >= bottom)
            bottom = bounds.bottom.value
        }
        assertEquals(DocumentButtons.Action.entries.toList(), app.documentTools().map { it.documentAction })
        compose.onNodeWithTag("reader-tool:${R.string.document_auxiliary}").performScrollTo().performClick()
        await { app.sourceOpen && app.code != null }
        compose.onNodeWithTag("source-wrap").assertIsDisplayed()
        compose.onNodeWithTag("reader-source").assertDoesNotExist()
    }

    @Test fun selectedGroupsOpenTheirSubmenusAndEveryButtonFitsOnANarrowScreen() {
        openPdf()
        compose.runOnIdle { app.prefs.edit().putInt(DocumentButtons.Group.DOCUMENTS.key,
            DocumentButtons.Group.DOCUMENTS.supportedMask).apply() }
        compose.onNodeWithTag("reader-tools").assertDoesNotExist()
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        for (action in DocumentButtons.Action.entries) {
            val tag = if (action == DocumentButtons.Action.SOURCE) "reader-source" else "reader-button:${action.name}"
            val bounds = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(bounds.left >= root.left && bounds.right <= root.right)
        }
        compose.onNodeWithTag("reader-button:VIEW").performClick()
        compose.onNodeWithTag("reader-tool:13").performClick()
        compose.runOnIdle { assertTrue(app.prefs.getBoolean("pdf_crop_margins", false)) }
        compose.onNodeWithTag("reader-button:TOOLS").performClick()
        compose.onNodeWithTag("reader-tool:${R.string.reset_document_progress}").assertIsDisplayed()
    }
}
