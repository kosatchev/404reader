package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.storage.DocRef
import android.os.Looper
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.time.Duration
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class ScreenSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity
    private fun held() = app.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
    private fun reading() {
        app.current = DocRef("file:///screen-test.txt")
        app.ready = true
        app.screenControls.foreground(true)
        app.updateHeader()
    }

    @Test fun settingsOpenOnlyFromTheDocumentMenuAndPersistTheirChoices() {
        compose.runOnIdle {
            reading()
            app.screenControls.change(ReaderScreen.Options())
            for (screen in listOf("home", "folders", "bookmarks", "history", "settings")) {
                app.screen = screen
                assertFalse(app.tools().any { it.id == R.string.screen_controls || it.id == R.string.fullscreen })
            }
            app.screen = "home"
            val tools = app.documentTools()
            val instruments = tools.indexOfFirst { it.id == R.string.document_instruments }
            assertEquals(R.string.document_auxiliary, tools[instruments + 1].id)
            assertEquals(R.string.screen_controls, tools[instruments + 2].id)
            assertTrue(tools[instruments + 2].dividerBefore)
            assertEquals(R.string.fullscreen, tools[instruments + 3].id)
            requireNotNull(ReaderToolEntry.find(tools, R.string.screen_controls)).activate()
        }
        val brightness = compose.onNodeWithTag("screen-brightness")
        brightness.assertIsNotEnabled()
        compose.onNodeWithTag("screen-system").assertIsOn().performClick()
        brightness.assertIsEnabled().performSemanticsAction(SemanticsActions.SetProgress) { it(37f) }
        compose.runOnIdle { assertEquals(37, app.screenControls.options.percent) }
        compose.onNodeWithTag("screen-gesture").assertIsOff().performClick()
        compose.onNodeWithTag("screen-awake").performClick()
        compose.onNodeWithTag("screen-awake:10").performClick()
        compose.runOnIdle {
            assertFalse(app.screenControls.options.system)
            assertTrue(app.screenControls.options.gesture)
            assertEquals(10, app.prefs.getInt(ReaderScreen.AWAKE, 0))
        }
        compose.onNodeWithText("Close").performClick()
    }

    @Test fun windowOverridesApplyOnlyToTheForegroundDocumentAndCooperateWithVideo() {
        compose.runOnIdle {
            reading()
            app.screenControls.change(ReaderScreen.Options(false, 30, false, 0))
            assertEquals(.3f, app.window.attributes.screenBrightness, .0001f)
            assertFalse(held())
            app.keepReadingScreenOn(true)
            assertTrue(held())
            app.screenControls.foreground(false)
            assertFalse(held())
            assertEquals(-1f, app.window.attributes.screenBrightness, 0f)
            app.screenControls.foreground(true)
            assertFalse(held())
            assertEquals(.3f, app.window.attributes.screenBrightness, .0001f)
            app.showScreen("history")
            assertEquals(-1f, app.window.attributes.screenBrightness, 0f)
            assertFalse(held())
            app.showScreen("home")
            assertEquals(.3f, app.window.attributes.screenBrightness, .0001f)
        }
    }

    @Test fun oneExpiryFollowsTheLastInteractionAndCanBeRearmedWithoutPolling() {
        compose.runOnIdle {
            reading()
            app.screenControls.change(ReaderScreen.Options(awake = 5))
            assertTrue(held())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(3))
            app.screenControls.interaction()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2))
            assertTrue(held())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(3).plusMillis(1))
            assertFalse(held())
            app.screenControls.interaction()
            assertTrue(held())
            app.screenControls.change(app.screenControls.options.copy(awake = -1))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofHours(1))
            assertTrue(held())
            app.screenControls.foreground(false)
            assertFalse(held())
        }
    }

    @Test fun sliderPreviewDoesNotWritePreferencesAndCancelRestoresTheSavedLevel() {
        compose.runOnIdle {
            reading()
            val control = app.screenControls
            control.change(ReaderScreen.Options(false, 40))
            control.previewBrightness(80)
            assertEquals(.8f, app.window.attributes.screenBrightness, .0001f)
            assertEquals(40, app.prefs.getInt(ReaderScreen.PERCENT, 0))
            control.cancelPreview()
            assertEquals(.4f, app.window.attributes.screenBrightness, .0001f)
            control.previewBrightness(0)
            assertEquals(.01f, app.window.attributes.screenBrightness, .0001f)
            control.change(control.options.copy(system = true))
            assertEquals(-1f, app.window.attributes.screenBrightness, 0f)
        }
    }
}
