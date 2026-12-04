package app.reader404.ui

import app.reader404.R
import app.reader404.media.ImageSettings
import app.reader404.reader.AppPalette

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en")
class SettingsComposeTest {
    @get:Rule val compose = createComposeRule()
    private val context
        get() = RuntimeEnvironment.getApplication()

    private fun text(id: Int) = context.getString(id)

    private fun snapshot(): SettingsSnapshot {
        val prefs = context.getSharedPreferences("compose-settings-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        return SettingsSnapshot.read(prefs, false)
    }

    @Test
    fun selectingTheAppThemeEmitsOneChoiceAndClosesTheDialog() {
        var selected = -1
        var calls = 0
        val state = snapshot()
        compose.setContent {
            ReaderTheme(AppPalette.forMode(false)) {
                SettingsContent(
                    state,
                    "404reader test",
                    onTheme = {
                        selected = it
                        calls++
                    },
                    onPreload = {},
                    onToggle = { _, _ -> },
                    onAction = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text(R.string.theme)))
        compose.onNodeWithText(text(R.string.theme)).performClick()
        compose.onNodeWithText(text(R.string.dark)).performClick()
        compose.runOnIdle {
            assertEquals(2, selected)
            assertEquals(1, calls)
        }
        compose.onNodeWithText(text(R.string.cancel)).assertDoesNotExist()
    }

    @Test
    fun networkToggleRequestsReloadWhileVideoAutoplayDoesNot() {
        var changed: SettingToggle? = null
        var enabled = false
        val state = snapshot()
        compose.setContent {
            ReaderTheme(AppPalette.forMode(false)) {
                SettingsContent(
                    state,
                    "404reader test",
                    {},
                    {},
                    { toggle, value ->
                        changed = toggle
                        enabled = value
                    },
                    {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text(R.string.network)))
        compose.onNodeWithText(text(R.string.network)).performClick()
        compose.runOnIdle {
            assertEquals("network", changed?.key)
            assertTrue(enabled)
            assertTrue(changed!!.reload)
        }
        compose
            .onNode(hasScrollAction())
            .performScrollToNode(hasText(text(R.string.video_autoplay)))
        compose.onNodeWithText(text(R.string.video_autoplay)).performClick()
        compose.runOnIdle {
            assertEquals(ImageSettings.AUTO_VIDEO, changed?.key)
            assertTrue(enabled)
            assertFalse(changed!!.reload)
        }
    }

    @Test
    fun preloadChoicesPreserveTheZeroThroughThreeScreenRange() {
        var selected = -1
        val state = snapshot()
        compose.setContent {
            ReaderTheme(AppPalette.forMode(true)) {
                SettingsContent(state, "404reader test", {}, { selected = it }, { _, _ -> }, {})
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text(R.string.image_preload)))
        compose.onNodeWithText(text(R.string.image_preload)).performClick()
        compose.onNodeWithText(context.getString(R.string.image_preload_screens, 3)).performClick()
        compose.runOnIdle { assertEquals(3, selected) }
    }
}
