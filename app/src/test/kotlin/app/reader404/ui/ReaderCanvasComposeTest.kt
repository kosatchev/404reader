package app.reader404.ui

import android.graphics.Canvas
import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderCanvasComposeTest {
    @get:Rule val compose = createComposeRule()

    private class Surface : ReaderCanvasController(RuntimeEnvironment.getApplication()) {
        var draws = 0
        var touches = 0
        var frames = 0
        var detachments = 0
        var direction = 0

        override fun resized(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {}

        override fun draw(canvas: Canvas) {
            draws++
        }

        override fun touch(event: MotionEvent): Boolean {
            touches++
            return true
        }

        override fun computeScroll() {
            frames++
        }

        override fun detached() {
            detachments++
        }

        override fun accessibilityTurn(direction: Int): Boolean {
            this.direction = direction
            return true
        }
    }

    @Test
    fun tileInvalidationDrawsWithoutRecomposingTheScreen() {
        val controller = Surface()
        var compositions = 0
        compose.setContent {
            SideEffect { compositions++ }
            ReaderCanvas(controller)
        }
        compose.onNodeWithTag("reader-canvas").captureToImage()
        var beforeDraws = 0
        var beforeCompositions = 0
        compose.runOnIdle {
            assertTrue(controller.getWidth() > 0)
            assertTrue(controller.getHeight() > 0)
            beforeDraws = controller.draws
            beforeCompositions = compositions
            repeat(10) { controller.invalidate() }
        }
        compose.onNodeWithTag("reader-canvas").captureToImage()
        compose.runOnIdle {
            assertTrue("Canvas did not redraw after invalidation", controller.draws > beforeDraws)
            assertEquals(beforeCompositions, compositions)
        }
    }

    @Test
    fun viewportSurvivesOtherUiChangesAndDisposalStopsItsFrames() {
        val controller = Surface()
        val caption = mutableStateOf("Before")
        val visible = mutableStateOf(true)
        compose.setContent {
            Column {
                Text(caption.value)
                if (visible.value) {
                    Box(Modifier.size(200.dp, 300.dp)) { ReaderCanvas(controller) }
                }
            }
        }
        var width = 0
        compose.runOnIdle {
            width = controller.getWidth()
            caption.value = "After"
        }
        compose.onNodeWithText("After").assertExists()
        compose.runOnIdle {
            assertEquals(0, controller.detachments)
            assertEquals(width, controller.getWidth())
            controller.postInvalidateOnAnimation()
            visible.value = false
        }
        compose.waitForIdle()
        var frames = 0
        compose.runOnIdle {
            frames = controller.frames
            assertEquals(1, controller.detachments)
        }
        compose.mainClock.advanceTimeBy(100)
        compose.runOnIdle { assertEquals(frames, controller.frames) }
    }

    @Test
    fun touchAndAccessiblePageActionsReachTheController() {
        val controller = Surface()
        controller.setContentDescription("Page 2 of 5")
        compose.setContent { ReaderCanvas(controller) }
        compose.onNodeWithContentDescription("Page 2 of 5").performTouchInput { click() }
        compose.onNodeWithTag("reader-canvas").performSemanticsAction(SemanticsActions.PageDown) {
            it()
        }
        compose.runOnIdle {
            assertTrue(controller.touches >= 2)
            assertEquals(1, controller.direction)
        }
        compose.onNodeWithTag("reader-canvas").performSemanticsAction(SemanticsActions.PageUp) {
            it()
        }
        compose.runOnIdle { assertEquals(-1, controller.direction) }
    }
}
