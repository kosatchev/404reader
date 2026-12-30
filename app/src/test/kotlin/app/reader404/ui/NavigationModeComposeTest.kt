package app.reader404.ui

import app.reader404.MainActivity
import app.reader404.R
import app.reader404.reader.NavigationMode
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
internal class NavigationModeComposeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun choose(mode: NavigationMode) {
        val app = compose.activity
        compose.runOnIdle { app.openAux("settings") }
        compose.onNodeWithTag("setting:${R.string.navigation_mode}").performScrollTo().performClick()
        compose.onNode(hasText(app.s(mode.label)) and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithTag("setting:${R.string.navigation_mode}").assertTextContains(app.s(mode.label))
        compose.onNodeWithTag("setting-chevron:${R.string.navigation_mode}", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(mode, NavigationMode.selected(app.prefs))
            assertFalse(app.settingsReload)
            app.leaveAux()
        }
    }

    @Test fun compactNavigationUsesTheFirstFourMenuItemsWithoutReloadingTheDocument() {
        val app = compose.activity
        val epoch = app.loadEpoch
        choose(NavigationMode.COMPACT)
        compose.onNodeWithTag("main-navigation").assertDoesNotExist()
        compose.runOnIdle {
            val menu = app.tools()
            assertEquals(ReaderDestination.entries.map { app.s(it.label) }, menu.take(4).map { it.title })
            assertTrue(menu.take(4).all { !it.dividerBefore && it.children.isEmpty() })
            assertTrue(menu[4].dividerBefore)
        }
        for (destination in ReaderDestination.entries) {
            compose.onNodeWithTag("application-menu").performClick()
            val positions = ReaderDestination.entries.map {
                compose.onNodeWithTag("reader-tool:${it.label}").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            }
            assertEquals(positions.sorted(), positions)
            compose.onNodeWithTag("reader-tool:${destination.label}").performClick()
            compose.runOnIdle {
                assertEquals(destination.screen, app.screen)
                assertFalse(app.menuExpanded)
                assertEquals(epoch, app.loadEpoch)
            }
            compose.onNodeWithTag("main-navigation").assertDoesNotExist()
        }
    }

    @Test fun documentLoadingIndicatorBelongsOnlyToTheReader() {
        val app = compose.activity
        compose.runOnIdle { app.loading = true }
        compose.onNodeWithTag("document-loading").assertIsDisplayed()
        compose.runOnIdle { app.showScreen("history") }
        compose.onNodeWithTag("document-loading").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(app.loading)
            app.showScreen("home")
        }
        compose.onNodeWithTag("document-loading").assertIsDisplayed()
        compose.runOnIdle { app.loading = false }
        compose.onNodeWithTag("document-loading").assertDoesNotExist()
    }

    @Test fun labeledNavigationShowsAllNamesAndNormalModeRestoresIconOnlyButtons() {
        val app = compose.activity
        choose(NavigationMode.LABELS)
        for (destination in ReaderDestination.entries) {
            compose.onNode(hasText(app.s(destination.label)) and hasAnyAncestor(hasTestTag("main-navigation")))
                .assertIsDisplayed()
            compose.onNodeWithTag("destination-${destination.screen}").performClick().assertIsSelected()
            compose.runOnIdle { assertEquals(destination.screen, app.screen) }
        }
        choose(NavigationMode.NORMAL)
        compose.onNodeWithTag("main-navigation").assertIsDisplayed()
        for (destination in ReaderDestination.entries) {
            compose.onNodeWithTag("destination-${destination.screen}")
                .assertContentDescriptionEquals(app.s(destination.label))
            compose.onNode(hasText(app.s(destination.label)) and hasAnyAncestor(hasTestTag("main-navigation")))
                .assertDoesNotExist()
        }
        compose.runOnIdle {
            assertTrue(app.tools().none { entry -> ReaderDestination.entries.any { it.label == entry.id } })
        }
    }
}
