package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.TextSearch
import app.reader404.storage.DocRef

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class ChromeComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun lastFilterEditSurvivesImmediateRecreation() {
        compose.runOnIdle { compose.activity.showScreen("history") }
        compose.onNodeWithTag("list-filter-action").performClick()
        compose.onNodeWithTag("list-filter-input").performTextInput("Новая книга")
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("list-filter-input").assertTextEquals("Новая книга")
        compose.runOnIdle { assertEquals("Новая книга", compose.activity.listFilter.query()) }
    }

    private fun awaitHistory(query: String, count: Int) {
        compose.waitUntil(timeoutMillis = 10000) {
            var done = false
            compose.runOnIdle {
                val data = compose.activity.historyList.data
                done = data.query == query && data.count == count && !data.loading
            }
            done
        }
    }

    @Test
    fun iconOnlyDestinationsAreAccessibleSelectedAndNavigate() {
        val destinations =
            listOf(
                "folders" to R.string.folders,
                "bookmarks" to R.string.bookmarks,
                "history" to R.string.history,
                "home" to R.string.home,
            )
        for ((screen, label) in destinations) {
            val name = compose.activity.getString(label)
            compose
                .onNodeWithTag("destination-$screen")
                .assertHasClickAction()
                .assertContentDescriptionEquals(name)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
                .assertIsSelected()
            compose
                .onNode(hasText(name) and hasAnyAncestor(hasTestTag("main-navigation")))
                .assertDoesNotExist()
            compose.runOnIdle { assertEquals(screen, compose.activity.screen) }
        }
        compose
            .onNodeWithTag("destination-home")
            .assertContentDescriptionEquals(compose.activity.getString(R.string.home))
    }

    @Test
    fun searchReplacesTheTitleAndRemainsBesideTheMenuOnEveryList() {
        for (screen in listOf("folders", "bookmarks", "history")) {
            compose.runOnIdle { compose.activity.showScreen(screen) }
            val search = compose.onNodeWithTag("list-filter-action").assertIsDisplayed()
            val menu = compose.onNodeWithTag("application-menu").assertIsDisplayed()
            assertTrue(
                search.fetchSemanticsNode().boundsInRoot.right <=
                    menu.fetchSemanticsNode().boundsInRoot.left
            )
            search.performClick()
            compose.onNodeWithTag("list-filter-input").assertIsDisplayed().assertIsFocused()
            compose.onNodeWithTag("screen-title").assertDoesNotExist()
            search.performClick()
            compose.onNodeWithTag("list-filter-input").assertDoesNotExist()
            compose.onNodeWithTag("screen-title").assertIsDisplayed()
        }
        compose.runOnIdle { compose.activity.showScreen("home") }
        compose.onNodeWithTag("list-filter-action").assertDoesNotExist()
    }

    @Test
    fun editingFiltersTheActualHistoryWithoutLosingSelectionOnRefresh() {
        compose.runOnIdle {
            val app = compose.activity
            app.store.visited(
                DocRef("file:///first.html").apply {
                    name = "first.html"
                    title = "Первая книга"
                    author = "Автор"
                }
            )
            app.showScreen("history")
        }
        compose.onNodeWithTag("list-filter-action").performClick()
        val field = compose.onNodeWithTag("list-filter-input")
        field.performTextInput("книга")
        field.performTextInputSelection(TextRange(2))
        compose.runOnIdle { compose.activity.updateHeader() }
        field.assertIsFocused().assertTextEquals("книга")
        assertEquals(
            TextRange(2),
            field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange],
        )
        awaitHistory("книга", 1)
        compose.onNodeWithText("Первая книга").assertIsDisplayed()
        compose.runOnIdle { compose.activity.listFilter.change("Первая") }
        field.assertTextEquals("Первая")
        field.performImeAction()
        field.assertIsNotFocused()
        field.performClick()
        val epoch = compose.activity.loadEpoch
        field.performTextReplacement("АВТОР")
        awaitHistory("АВТОР", 1)
        compose.runOnIdle {
            assertEquals(epoch, compose.activity.loadEpoch)
            assertEquals(1, compose.activity.historyList.data.count)
        }
        compose.onNodeWithTag("list-filter-action").performClick()
        field.assertDoesNotExist()
        awaitHistory("", 1)
        compose.onNodeWithTag("list-filter-action").performClick()
        compose.onNodeWithTag("list-filter-input").performTextReplacement("missing")
        awaitHistory("missing", 0)
        compose
            .onNodeWithText(compose.activity.getString(R.string.no_list_results))
            .assertIsDisplayed()
        compose.onNodeWithTag("list-filter-action").performClick()
        awaitHistory("", 1)
        field.assertDoesNotExist()
    }

    @Test
    fun fullscreenLivesInTheDocumentMenuAndSettingsAreSeparatedFromApplicationActions() {
        val app = compose.activity
        compose.onNodeWithTag("document-fullscreen").assertDoesNotExist()
        compose.runOnIdle {
            val initial = app.tools()
            assertNull(ReaderToolEntry.find(initial, R.string.fullscreen))
            assertFalse(ReaderToolEntry.find(app.documentTools(), R.string.fullscreen)!!.enabled)
            for (id in listOf(R.string.rate_app, R.string.feedback, R.string.pdf_licenses, 6))
                assertNull(ReaderToolEntry.find(initial, id))
            assertEquals(7, initial.last().id)
            assertTrue(initial.last().dividerBefore)
            app.current = DocRef("file:///document.pdf").apply { name = "Document.pdf" }
            app.ready = true
            app.updateHeader()
        }
        compose.runOnIdle { ReaderToolEntry.find(app.documentTools(), R.string.fullscreen)!!.activate() }
        compose.runOnIdle { assertTrue(app.display.active()) }
        compose.onNodeWithTag("application-menu").assertDoesNotExist()
        compose.runOnIdle { app.onBackPressedDispatcher.onBackPressed() }
        compose.runOnIdle { assertFalse(app.display.active()) }
    }

    @Test
    fun documentButtonsRespectTheCurrentSessionAndItsBoundaries() {
        val app = compose.activity
        var index = 0
        compose.runOnIdle {
            app.current = DocRef("file:///document.pdf").apply { name = "Document.pdf" }
            app.ready = true
            app.readerSession =
                object : ReaderSession {
                    override fun savePosition(ref: DocRef) {}

                    override fun canNavigate(direction: Int) = index + direction in 0..1

                    override fun navigate(direction: Int) {
                        index += direction
                        app.updateHeader()
                    }

                    override fun find(result: TextSearch.Result): TextSearch = error("unused")

                    override fun close() {}
                }
            app.updateHeader()
        }
        compose
            .onNodeWithTag("document-back")
            .assertIsNotEnabled()
            .assertContentDescriptionEquals(app.getString(R.string.document_back))
        compose
            .onNodeWithTag("document-forward")
            .assertIsEnabled()
            .performClick()
            .assertIsNotEnabled()
        compose.onNodeWithTag("document-back").assertIsEnabled().performClick().assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(0, index)
            app.ready = false
            app.updateHeader()
        }
        compose.onNodeWithTag("document-forward").assertIsNotEnabled()
    }
}
