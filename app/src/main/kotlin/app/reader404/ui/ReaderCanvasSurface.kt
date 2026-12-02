package app.reader404.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.pageDown
import androidx.compose.ui.semantics.pageUp
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.semantics

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ReaderCanvas(controller: ReaderCanvasController, modifier: Modifier = Modifier) {
    DisposableEffect(controller) {
        controller.attach()
        onDispose { controller.detach() }
    }
    Canvas(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .testTag("reader-canvas")
            .onSizeChanged { controller.resize(it.width, it.height) }
            .pointerInteropFilter { controller.touch(it) }
            .semantics {
                contentDescription = controller.contentDescription()
                pageUp { controller.accessibilityTurn(-1) }
                pageDown { controller.accessibilityTurn(1) }
                scrollBy { _, y -> controller.accessibilityTurn(if (y < 0) -1 else 1) }
            }
            .focusable()
    ) {
        drawIntoCanvas { controller.drawFrame(it.nativeCanvas) }
    }
}
