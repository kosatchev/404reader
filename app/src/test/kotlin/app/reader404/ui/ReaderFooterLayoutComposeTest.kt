package app.reader404.ui

import app.reader404.R
import app.reader404.reader.AppPalette

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-w800dp-h900dp")
internal class ReaderFooterLayoutComposeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun longChapterNamesLeaveSeparateTouchTargetsAtNarrowAndWideWidths() {
        val width = mutableStateOf(280)
        var density = 1f
        compose.setContent {
            density = LocalDensity.current.density
            ReaderTheme(AppPalette.forMode(false)) {
                Box(Modifier.width(width.value.dp)) {
                    ReaderFooter(
                        ReaderFooterState(
                            title =
                                "A very long chapter title that cannot fit in the footer".repeat(3),
                            sourceLabel = R.string.show_source,
                        ),
                        ReaderFooterActions({}, {}, {}, {}, {}),
                    )
                }
            }
        }
        for (size in listOf(280, 320, 360, 600)) {
            compose.runOnIdle { width.value = size }
            val position =
                compose.onNodeWithTag("reader-position").fetchSemanticsNode().boundsInRoot
            val next = compose.onNodeWithTag("reader-next").fetchSemanticsNode().boundsInRoot
            val source = compose.onNodeWithTag("reader-source").fetchSemanticsNode().boundsInRoot
            val tools = compose.onNodeWithTag("reader-tools").fetchSemanticsNode().boundsInRoot
            assertTrue(position.width > 0)
            assertTrue(position.right <= next.left)
            assertTrue(next.right <= source.left)
            assertTrue(source.right <= tools.left)
            assertTrue(tools.right <= size * density + 1)
            assertTrue(
                "source=$source, density=$density, width=$size",
                source.width >= 48 * density - .5f,
            )
        }
    }
}
