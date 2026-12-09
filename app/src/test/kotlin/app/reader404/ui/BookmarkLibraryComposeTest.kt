package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.library.ReadingBookmark
import app.reader404.storage.DocRef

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
internal class BookmarkLibraryComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun await(condition: () -> Boolean) {
        compose.waitUntil(timeoutMillis = 10000) {
            var done = false
            compose.runOnIdle { done = condition() }
            done
        }
    }

    private fun book(name: String, author: String) =
        DocRef("file:///$name.epub").apply {
            this.name = "$name.epub"
            title = name
            this.author = author
            chmPath = "/chapter.html"
        }

    private fun mark(ref: DocRef, paragraph: Int, title: String): ReadingBookmark {
        ref.bookAnchor = paragraph.toString()
        return compose.activity.store.places.add(
            ref,
            title,
            "Paragraph $paragraph",
            "text",
            false,
            0,
            0,
        )
    }

    @Test
    fun expandedBooksKeepTheSharedFilterAndAncestorsOfMatchingPlaces() {
        val app = compose.activity
        val orbit = book("Orbits", "Kepler")
        compose.runOnIdle {
            mark(orbit, 2, "Perihelion")
            mark(orbit, 11, "Orbital period")
            mark(book("Curves", "Newton"), 1, "Invisible place")
            app.showScreen("bookmarks")
        }
        await { !LibraryTreeTestAccess.bookmarks(app).loading && LibraryTreeTestAccess.bookmarks(app).count == 2 }
        compose.onNodeWithTag("list-filter-action").performClick()
        val field = compose.onNodeWithTag("list-filter-input")
        field.performTextInput("Invisible place")
        await { !LibraryTreeTestAccess.bookmarks(app).loading && LibraryTreeTestAccess.bookmarks(app).count == 0 }
        compose.onNodeWithText(app.getString(R.string.no_list_results)).assertIsDisplayed()
        field.performTextReplacement("Kepler")
        await { !LibraryTreeTestAccess.bookmarks(app).loading && LibraryTreeTestAccess.bookmarks(app).count == 1 }
        compose.onNodeWithText("Orbits.epub").performClick()
        await { !LibraryTreeTestAccess.expandedBooks(app).isEmpty() }
        compose.onNodeWithTag("list-filter-input").assertTextEquals("Kepler")
        field.performTextReplacement("period")
        await { !LibraryTreeTestAccess.bookmarks(app).loading && LibraryTreeTestAccess.bookmarks(app).count == 2 }
        compose.onNodeWithText("Orbits.epub").assertIsDisplayed()
        compose.onNodeWithText("Orbital period").assertIsDisplayed()
        compose.onNodeWithText("Perihelion").assertDoesNotExist()
        compose.runOnIdle { app.onBackPressedDispatcher.onBackPressed() }
        await { !LibraryTreeTestAccess.bookmarks(app).loading && LibraryTreeTestAccess.bookmarks(app).count == 4 }
        compose.onNodeWithText("Orbits.epub").performClick()
        await { LibraryTreeTestAccess.expandedBooks(app).isEmpty() && LibraryTreeTestAccess.bookmarks(app).count == 2 }

    }

    @Test
    fun deletingAPlaceKeepsTheOtherLocationsAndTheDocument() {
        val app = compose.activity
        val ref = book("Navigation", "Reader")
        lateinit var first: ReadingBookmark
        compose.runOnIdle {
            first = mark(ref, 2, "First place")
            mark(ref, 11, "Second place")
            app.showScreen("bookmarks")
        }
        await { !LibraryTreeTestAccess.bookmarks(app).loading && LibraryTreeTestAccess.bookmarks(app).count == 1 }
        compose.onNodeWithText("Navigation.epub").performClick()
        await { !LibraryTreeTestAccess.bookmarks(app).loading && LibraryTreeTestAccess.bookmarks(app).count == 3 }
        compose.onNodeWithTag("remove-bookmark:${first.id}").performClick()
        compose.runOnIdle {
            ReaderTestDialogs.positive(compose.activity)
        }
        await { !LibraryTreeTestAccess.bookmarks(app).loading && LibraryTreeTestAccess.bookmarks(app).count == 2 }
        compose.onNodeWithText("Second place").assertIsDisplayed()
        compose.onNodeWithText("First place").assertDoesNotExist()
        compose.runOnIdle {
            assertNotNull(app.store.get(ref.id()))
            assertEquals(1, app.store.places.count(ref))
        }
    }
}
