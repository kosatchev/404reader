package app.reader404.ui

import android.net.Uri
import app.reader404.MainActivity
import app.reader404.reader.WebAccess
import app.reader404.storage.DocRef
import app.reader404.library.ReaderDataLocation
import app.reader404.library.ListCoverMode
import app.reader404.R
import app.reader404.formats.OcrProfile
import app.reader404.media.ImageSettings
import app.reader404.reader.PageLayouts
import app.reader404.reader.ReadingTheme
import app.reader404.reader.HintAlignment
import app.reader404.reader.HintField
import app.reader404.reader.ReadingHintOptions

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class SettingsActivityComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun listCoverChoicesPersistAndStayInTheViewingGroup() {
        val app = compose.activity
        compose.runOnIdle { app.openAux("settings") }
        compose.onNodeWithTag("app-settings").performScrollToNode(hasText(app.s(R.string.list_covers)))
        compose.onNodeWithTag("setting:${R.string.list_covers}")
            .assertTextContains(app.s(R.string.list_covers_small)).performClick()
        compose.onNodeWithText(app.s(R.string.list_covers_large)).performClick()
        compose.runOnIdle { assertEquals(ListCoverMode.LARGE, ListCoverMode.selected(app.prefs)) }
        compose.onNodeWithTag("setting:${R.string.list_covers}")
            .assertTextContains(app.s(R.string.list_covers_large)).performClick()
        compose.onNodeWithText(app.s(R.string.list_covers_none)).performClick()
        compose.runOnIdle { assertEquals(ListCoverMode.NONE, ListCoverMode.selected(app.prefs)) }
    }

    @Test fun upperHintSettingsSaveContentTimingAndAppearanceAndCancelKeepsStoredValues() {
        val app = compose.activity
        compose.runOnIdle { app.openAux("settings") }
        compose.onNodeWithTag("app-settings").performScrollToNode(hasText(app.s(R.string.fullscreen_hint)))
        compose.onNodeWithTag("setting:${R.string.fullscreen_hint}").assertTextContains(app.s(R.string.hint_off))
            .performClick()
        compose.onNodeWithTag("hint-enabled").assertIsOff().performClick()
        compose.onNodeWithTag("hint-field:file").performScrollTo().performClick()
        compose.onNodeWithTag("hint-duration").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(2530f) }
        compose.onNodeWithTag("hint-text-size").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(20f) }
        compose.onNodeWithTag("hint-opacity").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(25f) }
        compose.onNodeWithTag("hint-alignment:right").performScrollTo().performClick()
        compose.onNodeWithTag("hint-preview-text").assertTextContains(app.s(R.string.hint_example_file), substring = true)
        compose.onNodeWithTag("hint-save").performClick()
        val expected = ReadingHintOptions(true, setOf(HintField.FILE, HintField.CHAPTER, HintField.PAGE),
            2500, 20, 25, HintAlignment.RIGHT)
        compose.runOnIdle { assertEquals(expected, ReadingHintOptions.read(app.prefs)) }
        compose.onNodeWithTag("setting:${R.string.fullscreen_hint}").assertTextContains(app.s(R.string.hint_on))
            .performClick()
        compose.onNodeWithTag("hint-enabled").assertIsOn().performClick()
        compose.onNodeWithText(app.s(R.string.cancel)).performClick()
        compose.runOnIdle { assertEquals(expected, ReadingHintOptions.read(app.prefs)) }
    }

    @Test fun dataStorageChoiceIsOnTheRootSettingsScreenAndPersists() {
        val app=compose.activity
        compose.runOnIdle {app.openAux("settings")}
        compose.onNodeWithTag("app-settings").performScrollToNode(hasText(app.s(R.string.reader_data_location)))
        compose.onNodeWithText(app.s(R.string.reader_data_location)).performClick()
        compose.onNodeWithText(app.s(R.string.reader_data_internal)).performClick()
        compose.waitUntil(10000) {ReaderDataLocation.selected(app.prefs)==ReaderDataLocation.INTERNAL}
        compose.onNodeWithTag("setting:${R.string.reader_data_location}").assertTextContains(app.s(R.string.reader_data_internal))
        compose.onNodeWithTag("setting-chevron:${R.string.reader_data_location}",useUnmergedTree=true).assertDoesNotExist()
    }


    private fun formats() {
        compose.onNodeWithTag("app-settings").performScrollToNode(hasText(compose.activity.s(R.string.format_settings)))
        compose.onNodeWithText(compose.activity.s(R.string.format_settings)).performClick()
        compose.onNodeWithTag("format-settings").assertExists()
    }

    private fun setting(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        compose.onNodeWithTag("format-settings").performScrollToNode(matcher)
        return compose.onNode(matcher)
    }

    @Test
    fun applyingFolderProfileUpdatesLiveScreenControlsAfterConfirmation() {
        val app=compose.activity
        val folder=java.io.File(app.cacheDir,"portable-profile-${System.nanoTime()}").apply {mkdirs()}
        val profile=org.json.JSONObject().put("application",org.json.JSONObject()
            .put(ReaderScreen.SYSTEM,false).put(ReaderScreen.PERCENT,37).put(ReaderScreen.GESTURE,true).put(ReaderScreen.AWAKE,10))
        java.io.File(folder,".404reader").writeText(org.json.JSONObject().put("format","404reader").put("version",1).put("profile",profile).toString())
        kotlinx.coroutines.runBlocking {app.libraryState.library.prepareFolder(android.net.Uri.fromFile(folder).toString(),"")}
        compose.runOnIdle {app.openAux("settings")}
        compose.onNodeWithTag("app-settings").performScrollToNode(hasText(app.s(R.string.portable_folder)))
        compose.onNodeWithText(app.s(R.string.portable_folder)).performClick()
        compose.waitUntil(10000) {compose.onAllNodesWithText(app.s(R.string.portable_apply_profile)).fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithText(app.s(R.string.portable_apply_profile)).performClick()
        compose.runOnIdle {assertTrue(app.screenControls.options.system)}
        compose.onNodeWithText(app.s(R.string.spread_apply)).performClick()
        compose.waitUntil(10000) {!app.screenControls.options.system}
        compose.runOnIdle {
            assertEquals(ReaderScreen.Options(false,37,true,10),app.screenControls.options)
            assertEquals(-1f,app.window.attributes.screenBrightness)
        }
    }

    @Test
    fun viewerPreferencesAreEditableWithoutOpeningADocument() {
        val app = compose.activity
        compose.runOnIdle { app.showScreen("settings") }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(app.s(R.string.zoom_pinch_settings)))
        compose.onNodeWithText(app.s(R.string.zoom_pinch_settings)).performClick()
        compose.onNodeWithTag("layout-step:grid4").performScrollTo().performClick()
        compose.onNodeWithText(app.getString(android.R.string.ok)).performClick()
        compose.runOnIdle { assertEquals(listOf(3, 4), PageLayouts.columns(app.prefs)) }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(app.s(R.string.fullscreen_exit_button)))
        compose.onNodeWithText(app.s(R.string.fullscreen_exit_button)).performClick()
        compose.runOnIdle { assertEquals(false, app.prefs.getBoolean(ReaderDisplay.EXIT_FAB, true)) }
        formats()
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
        formats()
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
        formats()
        compose
            .onNode(hasScrollAction())
            .performScrollToNode(hasText(app.getString(R.string.image_preload)))
        compose.onNodeWithText(app.getString(R.string.image_preload_screens, 2)).assertIsDisplayed()
    }

    @Test
    fun stillAndAnimationIntervalsAreIndependentAndPersistInSettings() {
        val app = compose.activity
        compose.runOnIdle { app.showScreen("settings") }
        formats()
        for ((label, seconds) in listOf(R.string.media_still_time to 2, R.string.media_animation_time to 3)) {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(app.s(label)))
            compose.onNodeWithText(app.s(label)).performClick()
            compose.onNodeWithText(app.getString(R.string.media_seconds, seconds.toString())).performClick()
        }
        compose.runOnIdle {
            assertEquals(2000L, ImageSettings.displayTime(app.prefs, false))
            assertEquals(3000L, ImageSettings.displayTime(app.prefs, true))
            app.showScreen("home")
            app.showScreen("settings")
        }
        formats()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(app.s(R.string.media_animation_time)))
        compose.onNodeWithText(app.getString(R.string.media_seconds, "3")).assertIsDisplayed()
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
        compose.onNodeWithTag("theme-save").performClick()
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
        formats()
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

    @Test
    fun nestedSettingsHaveTheirOwnTitleAndBothBackActionsPopOneLevel() {
        val app = compose.activity
        compose.runOnIdle { app.openAux("settings") }
        compose.onNodeWithTag("application-menu").assertDoesNotExist()
        formats()
        compose.onNodeWithTag("screen-title").assertTextEquals(app.s(R.string.format_settings))
        compose.onNodeWithTag("application-menu").assertDoesNotExist()
        compose.onNodeWithTag("up-folder").performClick()
        compose.onNodeWithTag("app-settings").assertExists()
        compose.onNodeWithTag("screen-title").assertTextEquals(app.s(R.string.settings))
        formats()
        compose.runOnIdle { app.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("app-settings").assertExists()
        compose.runOnIdle {
            assertFalse(app.formatSettings)
            app.onBackPressedDispatcher.onBackPressed()
            assertEquals("home", app.screen)
        }
    }

    @Test
    fun formatPreferencesWorkWithoutADocumentAndKeepPageFamiliesIndependent() {
        val app = compose.activity
        compose.runOnIdle { app.openAux("settings") }
        formats()
        compose.onNodeWithTag("setting:${R.string.reading_theme}").assertDoesNotExist()
        for ((group, key) in listOf(R.string.format_documents to "pdf_read_mode", R.string.format_images to "image_read_mode")) {
            val row = hasTestTag("setting:${R.string.book_read_mode}") and
                hasAnyAncestor(hasTestTag("settings-group:$group"))
            setting(row).performClick()
            compose.onNode(hasText(app.s(R.string.pdf_mode_paged)) and hasAnyAncestor(isDialog())).performScrollTo().performClick()
            compose.runOnIdle { assertEquals("paged", app.prefs.getString(key, "")) }
        }
        setting(hasTestTag("setting-toggle:pdf_crop_margins")).performClick()
        compose.runOnIdle {
            assertTrue(app.prefs.getBoolean("pdf_crop_margins", false))
            assertFalse(app.prefs.getBoolean("image_crop_margins", false))
        }
        setting(hasTestTag("setting-toggle:${ImageSettings.LOOP}")).performClick()
        setting(hasTestTag("setting-toggle:${ImageSettings.CONTINUE}")).performClick()
        compose.runOnIdle {
            assertTrue(app.prefs.getBoolean(ImageSettings.LOOP, false))
            assertTrue(app.prefs.getBoolean(ImageSettings.CONTINUE, false))
        }
        setting(hasTestTag("setting:${R.string.chm_layout}")).assertIsNotEnabled()
        setting(hasTestTag("setting:${R.string.chm_encoding}")).assertIsNotEnabled()
    }

    @Test fun localAndInternetSwitchesAreIndependentAndHaveSeparateHelp() {
        val app = compose.activity
        compose.runOnIdle { app.openFormatSettings() }
        val local = hasTestTag("setting-toggle:local_network")
        val internet = hasTestTag("setting-toggle:network")
        setting(local).assertIsOff().performClick()
        setting(internet).assertIsOff()
        compose.runOnIdle {
            assertEquals(WebAccess(local = true), app.webAccess)
            assertEquals(app.webAccess, app.server.access)
            assertTrue(app.settingsReload)
        }
        setting(internet).performClick()
        setting(local).assertIsOn().performClick()
        compose.runOnIdle { assertEquals(WebAccess(internet = true), app.webAccess) }
        setting(hasTestTag("setting-help:" + R.string.local_network_desc)).performClick()
        compose.onNodeWithText(app.s(R.string.local_network_desc)).assertExists()
    }

    @Test fun aBlockedLocalPageDoesNotResumeWhenOnlyInternetIsEnabled() {
        val app = compose.activity
        compose.runOnIdle {
            app.open(DocRef("http://nas.local/book"), false, false, false)
            assertEquals("http://nas.local/book", app.pendingRemote)
            assertEquals(app.s(R.string.local_network_off), (app.prompt as ReaderModal.Message).message)
            app.dismissPrompt()
            app.setBooleanPreference(WebAccess.INTERNET, true, true)
            app.applySettings()
            assertTrue(app.pendingRemote.isEmpty())
            assertFalse(app.pendingOpening())
            assertFalse(app.webAccess.allows(Uri.parse("http://nas.local/book")))
        }
    }

    @Test
    fun textZoomAndReloadFlagsShareTheValuesUsedByQuickSettings() {
        val app = compose.activity
        compose.runOnIdle { app.openAux("settings") }
        formats()
        compose.onNodeWithTag("setting:${R.string.chm_text_size}").performScrollTo().performClick()
        compose.onNodeWithText("150%").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(150, app.prefs.getInt("reader_text_zoom", 100)) }
        setting(hasTestTag("setting-toggle:${ImageSettings.AUTO_VIDEO}")).performClick()
        compose.runOnIdle { assertFalse(app.settingsReload) }
        setting(hasTestTag("setting-toggle:network")).performClick()
        compose.runOnIdle {
            assertTrue(app.prefs.getBoolean("network", false))
            assertTrue(app.settingsReload)
        }
    }

    @Test
    fun screenControlsPersistThroughSettingsAndHelpReturnsToSettings() {
        val app = compose.activity
        compose.runOnIdle { ScreenSettingsUi.show(app) }
        compose.onNodeWithTag("screen-system").performClick()
        compose.onNodeWithText(app.s(R.string.close)).performClick()
        val system = app.screenControls.options.system
        compose.runOnIdle { app.openAux("settings") }
        compose.onNodeWithTag("setting:${R.string.screen_controls}").assertDoesNotExist()
        compose.runOnIdle { app.leaveAux(); ScreenSettingsUi.show(app) }
        if (system) compose.onNodeWithTag("screen-system").assertIsOn()
        else compose.onNodeWithTag("screen-system").assertIsOff()
        compose.onNodeWithText(app.s(R.string.close)).performClick()
        compose.runOnIdle { app.openAux("settings") }
        compose.onNodeWithTag("app-settings").performScrollToNode(hasText(app.s(R.string.feedback)))
        for (id in listOf(R.string.rate_app, R.string.pdf_licenses, R.string.help, R.string.feedback))
            compose.onNodeWithText(app.s(id)).assertIsDisplayed()
        compose.onNodeWithText(app.s(R.string.help)).performClick()
        compose.runOnIdle {
            assertEquals("help", app.screen)
            app.leaveAux()
            assertEquals("settings", app.screen)
        }
    }

    @Test
    fun helpButtonsExplainAnOptionWithoutChangingItOrOpeningItsPicker() {
        val app = compose.activity
        compose.runOnIdle { app.openAux("settings") }
        compose.onNodeWithTag("app-settings").performScrollToNode(hasTestTag("setting-help:${R.string.setting_help_text_steps}"))
        compose.onNodeWithTag("setting-help:${R.string.setting_help_text_steps}").performClick()
        compose.onNodeWithText(app.s(R.string.setting_help_text_steps)).assertIsDisplayed()
        compose.runOnIdle {
            assertFalse(app.formatSettings)
            assertEquals(null, app.prefs.getString("text_zoom_cycle", null))
        }
        compose.onNodeWithText(app.getString(android.R.string.ok)).performClick()
        compose.runOnIdle { app.openFormatSettings() }
        setting(hasTestTag("setting-help:${R.string.ocr_quality_desc}")).performClick()
        compose.onNodeWithText(app.s(R.string.ocr_quality_desc)).assertIsDisplayed()
        compose.runOnIdle { assertEquals("fast", app.prefs.getString("ocr_profile", "fast")) }
        compose.onNodeWithText(app.getString(android.R.string.ok)).performClick()
        setting(hasTestTag("setting:${R.string.ocr_quality}")).assertIsDisplayed()
    }
}
