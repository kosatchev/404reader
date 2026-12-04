package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.DocumentLoader
import app.reader404.reader.SourceLoadState

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.result.ActivityResult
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
internal class WorkspaceComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app
        get() = compose.activity

    private fun await(condition: () -> Boolean) =
        compose.waitUntil(15000) {
            var ready = false
            compose.runOnIdle { ready = condition() }
            ready
        }

    private fun html() {
        compose.runOnIdle {
            val file =
                File(app.filesDir, "workspace.html").apply {
                    writeText("<h1>Workspace document</h1><p>Readable source</p>")
                }
            app.openUri(Uri.fromFile(file), "text/html")
        }
        await { app.page != null }
        compose.runOnIdle { app.page!!.let { it.webViewClient.onPageFinished(it, it.url) } }
    }

    private fun finishSource() {
        await { app.code != null }
        compose.runOnIdle {
            val view = app.code!!
            view.webViewClient.shouldInterceptRequest(
                view,
                ActivityTest.sourceRequest(SourceViewClient.DOCUMENT_URL),
            )
            view.webViewClient.onPageFinished(view, SourceViewClient.DOCUMENT_URL)
        }
        await { app.sourceReady }
    }

    @Test
    fun sourceExpansionAndTabSwitchesKeepBothWebViewsAndCopyTheOriginalSource() {
        html()
        val page = app.page
        repeat(3) { compose.runOnIdle { app.showScreen("home") } }
        compose.onNodeWithTag("reader-source").performClick()
        finishSource()
        val source = app.code
        compose.onNodeWithTag("source-title").assertTextEquals(app.s(R.string.source))
            .assertHasNoClickAction()
        compose.onNodeWithTag("source-position").assertDoesNotExist()
        compose.onNodeWithTag("source-wrap").assertIsDisplayed()
        compose.onNodeWithTag("source-expand").performClick()
        compose.runOnIdle {
            assertTrue(app.expanded)
            assertSame(page, app.page)
            assertSame(source, app.code)
        }
        compose.onNodeWithTag("source-expand").performClick()
        compose.onNodeWithTag("destination-history").performClick()
        compose.onNodeWithTag("destination-home").performClick()
        compose.onNodeWithTag("source-copy").performClick()
        compose.runOnIdle {
            assertSame(page, app.page)
            assertSame(source, app.code)
            val copied =
                (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .primaryClip!!
                    .getItemAt(0)
                    .text
                    .toString()
            assertEquals(app.sourceText, copied)
            assertTrue(copied.contains("Readable source"))
        }
    }

    @Test
    fun recreationRestoresTheSettingsReturnRouteAndFolderFilterWithTheSamePdfEngine() {
        val engine = PdfReaderTest.FakePdf()
        compose.runOnIdle {
            app.pdfFactory = DocumentLoader.PdfFactory { _, _ -> engine }
            val file = File(app.filesDir, "workspace.pdf").apply { writeText("%PDF-1.7 test") }
            app.openUri(Uri.fromFile(file), "application/pdf")
        }
        await { app.ready && app.readerSession is PdfReaderSession }
        val owner = app.libraryState.reading
        compose.runOnIdle {
            app.showScreen("folders")
            app.listFilter.open()
            app.listFilter.change("keep this filter")
            app.openAux("settings")
        }
        compose.activityRule.scenario.recreate()
        await { app.ready && app.screen == "settings" }
        compose.onNodeWithTag("screen-title").assertTextEquals(app.s(R.string.settings))
        compose.runOnIdle {
            assertSame(owner, app.libraryState.reading)
            assertSame(engine, (app.readerSession as PdfReaderSession).engine)
            app.onBackPressedDispatcher.onBackPressed()
        }
        compose.onNodeWithTag("list-filter-input").assertTextEquals("keep this filter")
        compose.runOnIdle {
            assertEquals("folders", app.screen)
            app.pickedFile(ActivityResult(android.app.Activity.RESULT_CANCELED, null))
            assertEquals("folders", app.screen)
            assertSame(owner, app.libraryState.reading)
        }
    }

    @Test
    fun theVisibleSearchFieldUpdatesTheFinderAndSurvivesRecreationWithTheSourcePayload() {
        html()
        compose.onNodeWithTag("reader-source").performClick()
        finishSource()
        compose.runOnIdle { app.startSearch(true) }
        compose.onNodeWithTag("document-search-input").performTextInput("Readable")
        val payload = (app.libraryState.source.changes.value as SourceLoadState.Available).payload
        compose.activityRule.scenario.recreate()
        finishSource()
        compose
            .onNodeWithTag("document-search-input")
            .assertTextEquals(app.s(R.string.search_hint), "Readable")
        compose.runOnIdle {
            assertTrue(app.finding && app.searchCode)
            assertEquals("Readable", app.query)
            assertSame(
                payload,
                (app.libraryState.source.changes.value as SourceLoadState.Available).payload,
            )
        }
    }
}
