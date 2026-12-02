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
    private val app
        get() = compose.activity

    private val prefs
        get() = PageZoom.preferences(app)

    private fun text(id: Int) = app.getString(id)

    @Before
    fun resetSettings() {
        compose.runOnIdle { prefs.edit().clear().commit() }
    }

    private fun openPages() {
        compose.runOnUiThread { ZoomSettingsUi.pages(app) }
    }

    @Test
    fun reorderingIsSavedInExactCycleOrder() {
        compose.runOnIdle { prefs.edit().putString(PageZoom.CYCLE, "width2,fit,width").commit() }
        openPages()
        compose.onNodeWithTag("up:width").performClick()
        compose.onNodeWithTag("down:width2").performClick()
        compose.runOnIdle { assertEquals("width2,fit,width", prefs.getString(PageZoom.CYCLE, "")) }
        compose.onNodeWithText(text(android.R.string.ok)).performClick()
        compose.runOnIdle {
            assertEquals(
                listOf(PageZoom.Mode.WIDTH, PageZoom.Mode.WIDTH_2, PageZoom.Mode.FIT),
                PageZoom.configured(prefs),
            )
            val metrics = PageZoom.Metrics(800f, 2400f, 400f, 700f, 3f, 480f, 300f, true)
            assertEquals(PageZoom.Mode.WIDTH_2, PageZoom.next(1f, prefs, metrics))
        }
    }

    @Test
    fun cancelAlsoCancelsDefaultsAndRemoval() {
        compose.runOnIdle { prefs.edit().putString(PageZoom.CYCLE, "height,width3,fit").commit() }
        openPages()
        compose.onNodeWithTag("remove:height").performClick()
        compose.onNodeWithText(text(R.string.zoom_defaults)).performClick()
        compose.onNodeWithText(text(R.string.zoom_page_settings)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        compose.runOnIdle { assertEquals("height,width3,fit", prefs.getString(PageZoom.CYCLE, "")) }
    }

    @Test
    fun lastStepIsKeptAndAdditionalStepsAreUnique() {
        compose.runOnIdle { prefs.edit().putString(PageZoom.CYCLE, "fit").commit() }
        openPages()
        compose.onNodeWithTag("remove:fit").assertIsNotEnabled()
        compose.onNodeWithTag("zoom-add").performClick()
        compose.onNodeWithText(text(R.string.pdf_fit)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.zoom_width)).performClick()
        compose.onNodeWithText(text(android.R.string.ok)).performClick()
        compose.runOnIdle {
            assertEquals(listOf(PageZoom.Mode.FIT, PageZoom.Mode.WIDTH), PageZoom.configured(prefs))
        }
    }

    @Test
    fun textSettingsAreTransactionalAndClampTheCycleToNewBounds() {
        compose.runOnIdle {
            prefs.edit().putString(ZoomSettings.TEXT_CYCLE, "100,125,200").commit()
        }
        repeat(2) { attempt ->
            compose.runOnUiThread { ZoomSettingsUi.text(app) }
            compose.onNodeWithTag("text-minimum").performClick()
            compose.onNodeWithTag("text-minimum:200").performClick()
            compose.onNodeWithTag("text-step:200").assertIsNotEnabled()
            compose.onNodeWithTag("text-step:250").performClick()
            compose
                .onNodeWithText(text(if (attempt == 0) R.string.cancel else android.R.string.ok))
                .performClick()
            compose.runOnIdle {
                if (attempt == 0) {
                    assertEquals(75, ZoomSettings.min(prefs))
                    assertEquals("100,125,200", prefs.getString(ZoomSettings.TEXT_CYCLE, ""))
                } else {
                    assertEquals(200, ZoomSettings.min(prefs))
                    assertEquals(250, ZoomSettings.max(prefs))
                    assertArrayEquals(intArrayOf(200, 250), ZoomSettings.textSteps(prefs))
                    assertEquals(200, ZoomSettings.textValue(prefs))
                }
            }
        }
    }
}
