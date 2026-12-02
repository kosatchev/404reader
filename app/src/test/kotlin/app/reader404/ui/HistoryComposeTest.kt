package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.storage.DocRef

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
internal class HistoryComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun await(condition: () -> Boolean) {
        compose.waitUntil(timeoutMillis = 15000) {
            var done = false
            compose.runOnIdle { done = condition() }
            done
        }
    }

    private fun loaded(count: Int) =
        compose.activity.historyList.data.let { !it.loading && it.count == count }

    @Test
    fun aFilteredRowOpensItsOwnDocument() {
        val app = compose.activity
        lateinit var first: DocRef
        compose.runOnIdle {
            val file = File(app.filesDir, "history-selected.html")
            file.writeText(
                "<title>The scale of the Solar System</title><p>Light travels from the Sun to Earth in about eight minutes.</p>"
            )
            first =
                DocRef(Uri.fromFile(file).toString()).apply {
                    name = file.name
                    title = "Selected entry"
                }
            app.store.visited(first)
            app.store.visited(
                DocRef("file:///another.html").apply {
                    name = "another.html"
                    title = "Another entry"
                }
            )
            app.showScreen("history")
        }
        compose.onNodeWithTag("list-filter-action").performClick()
        compose.onNodeWithTag("list-filter-input").performTextInput("Selected")
        await { loaded(1) }
        compose.onNodeWithText("Selected entry").performClick()
        await { app.current?.id() == first.id() }
        compose.runOnIdle {
            assertEquals("home", app.screen)
            assertEquals("history", app.returnScreen)
            assertEquals("Selected", app.listFilter.needle("history"))
        }
    }

    @Test
    fun removingTheFilteredRowKeepsOtherHistoryAndTheBookRecord() {
        val app = compose.activity
        val first =
            DocRef("file:///first.html").apply {
                name = "first.html"
                title = "First entry"
            }
        val second =
            DocRef("file:///second.html").apply {
                name = "second.html"
                title = "Second entry"
            }
        compose.runOnIdle {
            app.store.visited(first)
            app.store.visited(second)
            app.showScreen("history")
        }
        compose.onNodeWithTag("list-filter-action").performClick()
        compose.onNodeWithTag("list-filter-input").performTextInput("First")
        await { loaded(1) }
        compose.onNodeWithTag("remove-history:${first.id()}").performClick()
        compose.runOnIdle {
            ReaderTestDialogs.positive(compose.activity)
        }
        await { loaded(0) }
        compose.onNodeWithText(app.getString(R.string.no_list_results)).assertIsDisplayed()
        compose.runOnIdle {
            assertNotNull(app.store.get(first.id()))
            assertEquals(listOf(second.id()), app.store.documents(true).map { it.id() })
        }
    }

    @Test
    fun aLargeHistoryKeepsBoundedWindowsAndRestoresScrollAfterChangingTabs() {
        val app = compose.activity
        compose.runOnIdle {
            repeat(500) { n ->
                app.store.visited(
                    DocRef("file:///history-$n.txt").apply {
                        name = "history-$n.txt"
                        title = "History $n"
                    }
                )
            }
            app.showScreen("history")
        }
        await { loaded(500) }
        compose.onNodeWithTag("history-items").performScrollToIndex(400)
        await {
            loaded(500) &&
                app.historyList.data.row(400) != null &&
                app.libraryState.historyScroll.position("").index == 400
        }
        val title = requireNotNull(app.historyList.data.row(400)).title
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(app.historyList.data.windows.size <= 4)
            assertTrue(app.historyList.data.windows.values.sumOf { it.size } <= 256)
            app.showScreen("folders")
            app.showScreen("history")
        }
        await { loaded(500) && app.historyList.data.row(400) != null }
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(400, app.libraryState.historyScroll.position("").index)
            assertTrue(app.historyList.data.windows.values.sumOf { it.size } <= 256)
        }
    }
}
