package app.reader404.ui

import app.reader404.MainActivity

import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** Gives renderer/Activity tests the same frame clock and infinite-animation policy as UI tests. */
internal class ReaderUiRule : TestRule {
    private val compose = createEmptyComposeRule()

    fun idle() = compose.waitForIdle()

    fun scrollTo(tag: String, index: Int) = compose.onNodeWithTag(tag).performScrollToIndex(index)

    fun choose(label: String) = compose.onNodeWithText(label).performClick()

    fun awaitChapter(reader: BookReaderSession) =
        compose.waitUntil(timeoutMillis = 9000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            !reader.chapterPending
        }

    fun libraryBarrier(app: MainActivity) =
        kotlinx.coroutines.runBlocking { app.libraryState.library.barrier() }

    override fun apply(base: Statement, description: Description): Statement =
        compose.apply(base, description)
}
