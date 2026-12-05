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
    fun rootGroupsBothThemesBeforeTheFormatsSubmenuAndHidesExplanationsBehindHelp() {
        var changed: SettingToggle? = null
        var enabled = false
        val state = snapshot()
        compose.setContent {
            ReaderTheme(AppPalette.forMode(false)) {
                SettingsContent(
                    state,
                    "404reader test",
                    {},
                    { toggle, value ->
                        changed = toggle
                        enabled = value
                    },
                    {},
                )
            }
        }
        compose.onNodeWithTag("setting-chevron:${R.string.format_settings}", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("setting-chevron:${R.string.theme}", useUnmergedTree = true).assertDoesNotExist()
        val theme = compose.onNodeWithTag("setting:${R.string.theme}").fetchSemanticsNode().boundsInRoot
        val pages = compose.onNodeWithTag("setting:${R.string.reading_theme}").fetchSemanticsNode().boundsInRoot
        val formats = compose.onNodeWithTag("setting:${R.string.format_settings}").fetchSemanticsNode().boundsInRoot
        assertTrue(theme.bottom <= pages.top && pages.bottom <= formats.top)
        compose.onNodeWithTag("setting-chevron:${R.string.reading_theme}", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.network)).assertDoesNotExist()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text(R.string.autohide)))
        compose.onNodeWithText(text(R.string.autohide_desc)).assertDoesNotExist()
        compose.onNodeWithTag("setting-help:${R.string.autohide_desc}").performClick()
        compose.onNodeWithText(text(R.string.autohide_desc)).assertIsDisplayed()
        compose.runOnIdle { assertNull(changed) }
        compose.onNodeWithText(context.getString(android.R.string.ok)).performClick()
        compose.onNodeWithText(text(R.string.autohide)).performClick()
        compose.runOnIdle {
            assertEquals("autohide", changed?.key)
            assertTrue(enabled)
            assertFalse(changed!!.reload)
        }
    }

    @Test
    fun formatsRowRequestsNavigationInsteadOfOpeningAChoiceDialog() {
        var selected: SettingsAction? = null
        val state = snapshot()
        compose.setContent {
            ReaderTheme(AppPalette.forMode(true)) {
                SettingsContent(state, "404reader test", {}, { _, _ -> }, { selected = it })
            }
        }
        compose.onNodeWithText(text(R.string.format_settings)).performClick()
        compose.runOnIdle { assertEquals(SettingsAction.FORMATS, selected) }
    }
}
