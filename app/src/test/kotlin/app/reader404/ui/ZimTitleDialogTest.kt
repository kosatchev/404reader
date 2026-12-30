package app.reader404.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import app.reader404.formats.ZimDocument
import app.reader404.formats.zim.ZimSnippet
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
internal class ZimTitleDialogTest {
    @get:Rule val compose = createComposeRule()

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun previewSpaceTracksFontScaleAndCollapsesOnlyForKnownMisses() {
        val hit = ZimDocument.Hit("Lunar orbit", "C/article")
        val search = ZimTitleSearch("orbit", true, listOf(hit), message = null)
        val scale = mutableStateOf(1f)
        val snippet = ZimSnippet.find("In orbit", "orbit", "eng") { false }.orElseThrow()
        val wrapped = ZimSnippet.find("Long description of the lunar orbit ".repeat(6), "orbit", "eng") {
            false
        }.orElseThrow()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale.value)) {
                MaterialTheme { ZimTitleResults(search, {}, { _, _ -> }) }
            }
        }
        fun height() = compose.onNodeWithText(hit.title).fetchSemanticsNode().boundsInRoot.height
        var previousHeight = 0f
        for (size in listOf(1f, 1.3f, 1.6f)) {
            compose.runOnIdle {
                scale.value = size
                search.snippets.clear()
            }
            val pending = height()
            assertTrue("Row grows at scale $size", pending > previousHeight)
            previousHeight = pending
            for (preview in listOf(snippet, wrapped)) {
                compose.runOnIdle { search.snippets[hit.key] = preview }
                compose.onNodeWithText(preview.text()).assertIsDisplayed()
                assertEquals("Loaded preview at scale $size", pending, height(), 0f)
            }
            compose.runOnIdle { search.snippets[hit.key] = null }
            compose.onNodeWithText(wrapped.text()).assertDoesNotExist()
            assertTrue(height() < pending)
        }
    }

    @Test fun onlyVisibleHitsRequestPreviewsAndHighlightedRowsRemainClickable() {
        val hits = List(32) { ZimDocument.Hit("Result $it", "C/$it") }
        val search = ZimTitleSearch("orbit", true, hits, message = null)
        val shown = mutableStateOf(true)
        var visible = emptyList<ZimDocument.Hit>()
        var chosen: ZimDocument.Hit? = null
        compose.setContent {
            MaterialTheme {
                if (shown.value) ZimTitleDialog(search, { _, _ -> }, { chosen = it }, { _, rows ->
                    visible = rows
                    rows.forEach { hit ->
                        search.snippets[hit.key] = ZimSnippet.find("In orbit for ${hit.title}", "orbit",
                            "eng") { false }.orElseThrow()
                    }
                }, { shown.value = false })
            }
        }
        compose.runOnIdle {
            assertTrue(visible.size in 1..8)
            assertEquals(hits.first(), visible.first())
            assertFalse(search.snippets.containsKey("C/31"))
        }
        val preview = compose.onNodeWithText("In orbit for Result 0", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.Text].single()
        val style = preview.spanStyles.single()
        assertEquals("orbit", preview.text.substring(style.start, style.end))
        assertEquals(FontWeight.Bold, style.item.fontWeight)
        compose.onNodeWithTag("zim-title-results").performScrollToIndex(31)
        compose.runOnIdle {
            assertEquals(hits.last(), visible.last())
            assertFalse(visible.contains(hits.first()))
            assertFalse(search.snippets.containsKey("C/16"))
        }
        compose.onNodeWithText("In orbit for Result 31").performClick()
        compose.runOnIdle {
            assertEquals(hits.last(), chosen)
            shown.value = false
        }
        compose.runOnIdle { assertTrue(visible.isEmpty()) }
    }
}
