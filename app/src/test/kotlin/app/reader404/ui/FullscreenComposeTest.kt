package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.storage.DocRef

import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.time.Duration
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class FullscreenComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun enterFullscreen() {
        compose.runOnIdle {
            val app = compose.activity
            app.current =
                DocRef("file:///compose-fullscreen.pdf").apply {
                    name = "Document.pdf"
                    mime = "application/pdf"
                }
            app.ready = true
            app.display.set(true)
        }
    }

    @Test
    fun exitButtonReturnsToTheSameDocument() {
        enterFullscreen()
        compose.onNodeWithTag("reader-fullscreen-exit").assertIsDisplayed().performClick()
        compose.onNodeWithTag("reader-fullscreen-exit").assertDoesNotExist()
        compose.runOnIdle {
            assertFalse(compose.activity.display.active())
            assertEquals("file:///compose-fullscreen.pdf", compose.activity.current!!.uri)
        }
    }

    @Test
    fun exitPreferenceHidesTheButtonAndPositionHintExpires() {
        enterFullscreen()
        compose.runOnIdle {
            val app = compose.activity
            app.prefs.edit().putBoolean(ReaderDisplay.EXIT_FAB, false).apply()
            app.display.refresh()
            app.display.hint("Chapter Two")
        }
        compose.onNodeWithTag("reader-fullscreen-exit").assertDoesNotExist()
        compose.onNodeWithText("Chapter Two").assertIsDisplayed()
        compose.runOnIdle {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1900))
        }
        compose.onNodeWithTag("reader-position-hint").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(compose.activity.display.active())
            compose.activity.onBackPressedDispatcher.onBackPressed()
            assertFalse(compose.activity.display.active())
        }
    }
}
