package app.reader404.reader

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.ui.ActivityTest
import app.reader404.ui.ZoomSettingsUi
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en", shadows = [ActivityTest.Workers::class])
internal class ZoomOrderTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.activity
    private val prefs get() = app.prefs
    @Before fun reset() { compose.runOnIdle { prefs.edit().clear().commit() } }
    private fun save() = compose.onNodeWithText(app.getString(android.R.string.ok)).performClick()

    @Test fun pageScalesAreCheckboxesAndNeverIncludeLayouts() {
        compose.runOnUiThread { ZoomSettingsUi.pages(app) }
        compose.onNodeWithTag("zoom-step:fit").assertIsOn()
        compose.onNodeWithTag("zoom-step:width").assertIsOn()
        compose.onNodeWithTag("zoom-step:width2").assertIsOn()
        compose.onNodeWithTag("zoom-step:strip50").assertDoesNotExist()
        compose.onNodeWithTag("zoom-step:height").performClick()
        save()
        compose.runOnIdle {
            assertEquals(listOf(PageZoom.Mode.FIT, PageZoom.Mode.WIDTH, PageZoom.Mode.HEIGHT, PageZoom.Mode.WIDTH_2), PageZoom.configured(prefs))
        }
    }

    @Test fun cancellingDefaultsAndChangesDoesNotWritePreferences() {
        compose.runOnIdle { prefs.edit().putString(PageZoom.CYCLE, "fit,width3").commit() }
        compose.runOnUiThread { ZoomSettingsUi.pages(app) }
        compose.onNodeWithTag("zoom-step:fit").performClick()
        compose.onNodeWithTag("zoom-step:width3").assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.zoom_defaults)).performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.cancel)).performClick()
        compose.runOnIdle { assertEquals("fit,width3", prefs.getString(PageZoom.CYCLE, "")) }
    }

    @Test fun textShowsEverySupportedSizeWithoutMinimumOrMaximumSelectors() {
        compose.runOnUiThread { ZoomSettingsUi.text(app) }
        compose.onNodeWithTag("text-minimum").assertDoesNotExist()
        compose.onNodeWithTag("text-maximum").assertDoesNotExist()
        compose.onNodeWithTag("text-step:50").assertIsOff().performClick()
        compose.onNodeWithTag("text-step:400").performScrollTo().assertIsOff().performClick()
        save()
        compose.runOnIdle {
            assertArrayEquals(intArrayOf(50, 100, 125, 150, 200, 400), ZoomSettings.textSteps(prefs))
        }
    }

    @Test fun pinchLayoutsHaveIndependentDefaultsAndCanAllBeDisabled() {
        val original = PageZoom.configured(prefs)
        compose.runOnUiThread { ZoomSettingsUi.layouts(app) }
        compose.onNodeWithTag("layout-step:strip50").assertIsOn().performClick()
        compose.onNodeWithTag("layout-step:grid3").performScrollTo().assertIsOn().performClick()
        compose.onNodeWithTag("layout-step:grid5").performScrollTo().assertIsOff()
        save()
        compose.runOnIdle {
            assertTrue(PageLayouts.selected(prefs).isEmpty())
            assertEquals(original, PageZoom.configured(prefs))
        }
    }
}
