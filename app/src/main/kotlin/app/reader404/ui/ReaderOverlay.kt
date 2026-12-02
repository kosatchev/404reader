package app.reader404.ui

import app.reader404.R
import app.reader404.reader.AppPalette

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.integerResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class ReaderOverlayState(
    val showExit: Boolean = false,
    val caption: String = "",
    val captionVisible: Boolean = false,
)

@Composable
internal fun ReaderOverlay(
    state: ReaderOverlayState,
    palette: AppPalette,
    onExit: () -> Unit,
) {
    val duration = integerResource(android.R.integer.config_shortAnimTime)
    val exitLabel = stringResource(R.string.exit_fullscreen)
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = state.captionVisible,
            modifier =
                Modifier.align(Alignment.TopCenter).padding(horizontal = 24.dp, vertical = 16.dp),
            enter = fadeIn(tween(duration)),
            exit = fadeOut(tween(duration)),
        ) {
            Surface(
                color = Color(palette.surface),
                contentColor = Color(palette.foreground),
                shape = RoundedCornerShape(18.dp),
            ) {
                Text(
                    state.caption,
                    Modifier.testTag("reader-position-hint")
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        AnimatedVisibility(
            visible = state.showExit,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 20.dp),
            enter = fadeIn(tween(duration)),
            exit = fadeOut(tween(duration)),
        ) {
            FloatingActionButton(
                onClick = onExit,
                modifier =
                    Modifier.semantics { contentDescription = exitLabel }
                        .testTag("reader-fullscreen-exit"),
                shape = CircleShape,
                containerColor = Color(palette.accentContainer),
                contentColor = Color(palette.accent),
            ) {
                ReaderGlyph("fullscreen-exit")
            }
        }
    }
}
