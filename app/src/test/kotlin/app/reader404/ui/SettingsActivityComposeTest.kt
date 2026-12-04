package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.formats.OcrProfile
import app.reader404.media.ImageSettings
import app.reader404.reader.ReadingTheme

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class SettingsActivityComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun viewerPreferencesAreEditableWithoutOpeningADocument() {
        val app = compose.activity
        compose.runOnIdle { app.showScreen("settings") }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(app.s(R.string.pdf_thumbnail_settings)))
        compose.onNodeWithText(app.s(R.string.pdf_thumbnail_settings)).performClick()
        compose.onNodeWithText("4").performClick()
        compose.runOnIdle { assertEquals(4, app.prefs.getInt("pdf_thumbnail_columns", 0)) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(app.s(R.string.image_thumbnail_settings)))
        compose.onNodeWithText(app.s(R.string.image_thumbnail_settings)).performClick()
        compose.onNodeWithText("6").performClick()
        compose.runOnIdle { assertEquals(6, app.prefs.getInt("image_thumbnail_columns", 0)) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(app.s(R.string.fullscreen_exit_button)))
        compose.onNodeWithText(app.s(R.string.fullscreen_exit_button)).performClick()
        compose.runOnIdle { assertEquals(false, app.prefs.getBoolean(ReaderDisplay.EXIT_FAB, true)) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(app.s(R.string.book_typography)))
        compose.onNodeWithText(app.s(R.string.book_typography)).performClick()
        compose.onNodeWithText(app.s(R.string.book_font)).performClick()
        compose.onNodeWithText(app.s(R.string.book_mono)).performClick()
        compose.runOnIdle { assertEquals(3, app.prefs.getInt("book_font", -1)) }
    }

    @Test
    fun preloadSelectionPersistsAfterLeavingAndReturningToSettings() {
        val app = compose.activity
        compose.runOnUiThread { app.showScreen("settings") }
        compose
            .onNode(hasScrollAction())
            .performScrollToNode(hasText(app.getString(R.string.image_preload)))
        compose.onNodeWithText(app.getString(R.string.image_preload)).performClick()
        compose.onNodeWithText(app.getString(R.string.image_preload_screens, 2)).performClick()
        compose.runOnIdle {
            assertEquals(2, ImageSettings.preload(app.prefs))
            app.showScreen("home")
            app.showScreen("settings")
        }
        compose
            .onNode(hasScrollAction())
            .performScrollToNode(hasText(app.getString(R.string.image_preload)))
        compose.onNodeWithText(app.getString(R.string.image_preload_screens, 2)).assertIsDisplayed()
    }

    @Test
    fun choosingANightPageThemeKeepsTheDayInterfaceAndUpdatesSettings() {
        val app = compose.activity
        compose.runOnUiThread {
            app.prefs.edit().putInt("theme", 1).apply()
            app.applyTheme()
            app.showScreen("settings")
        }
        compose
            .onNode(hasScrollAction())
            .performScrollToNode(hasText(app.getString(R.string.reading_theme)))
        compose.onNodeWithText(app.getString(R.string.reading_theme)).performClick()
        compose
            .onNodeWithText(app.getString(R.string.reading_theme_night_warm))
            .performScrollTo()
            .performClick()
        compose.runOnIdle {
            assertEquals(ReadingTheme.NIGHT_WARM, ReadingTheme.selected(app.prefs))
            assertEquals(false, app.dark)
            assertEquals(true, app.settingsReload)
        }
        compose
            .onNode(hasScrollAction())
            .performScrollToNode(hasText(app.getString(R.string.reading_theme)))
        compose.onNodeWithText(app.getString(R.string.reading_theme_night_warm)).assertIsDisplayed()
    }

    @Test
    fun ocrQualityChangesInPlaceAndCancelKeepsTheSelectedModel() {
        val app = compose.activity
        compose.runOnUiThread {
            app.prefs.edit().putString("ocr_profile", OcrProfile.FAST.id).apply()
            app.showScreen("settings")
        }
        compose
            .onNode(hasScrollAction())
            .performScrollToNode(hasText(app.getString(R.string.ocr_quality)))
        val screen = app.root
        compose.onNodeWithText(app.getString(R.string.ocr_quality)).performClick()
        compose.onNodeWithText(app.getString(R.string.ocr_best)).performClick()
        compose.runOnIdle {
            assertEquals(OcrProfile.BEST, OcrProfile.selected(app.prefs))
            org.junit.Assert.assertSame(screen, app.root)
        }
        compose.onNodeWithText(app.getString(R.string.ocr_best)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.ocr_quality)).performClick()
        compose.onNodeWithText(app.getString(R.string.cancel)).performClick()
        compose.runOnIdle { assertEquals(OcrProfile.BEST, OcrProfile.selected(app.prefs)) }
        compose.onNodeWithText(app.getString(R.string.ocr_quality)).performClick()
        compose.onNodeWithText(app.getString(R.string.ocr_fast)).performClick()
        compose.runOnIdle { assertEquals(OcrProfile.FAST, OcrProfile.selected(app.prefs)) }
    }
}
