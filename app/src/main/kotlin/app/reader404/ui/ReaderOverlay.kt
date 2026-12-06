package app.reader404.ui

import app.reader404.R
import app.reader404.reader.AppPalette
import app.reader404.reader.HintAlignment
import app.reader404.reader.ReadingHintOptions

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
import androidx.compose.material3.LinearProgressIndicator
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
    val progress: DocumentProgress? = null,
    val captionOptions: ReadingHintOptions = ReadingHintOptions(),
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
        state.progress?.let { progress ->
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .testTag("reader-document-progress")) {
                Surface(color = Color(palette.surface), contentColor = Color(palette.foreground),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    shape = RoundedCornerShape(4.dp)) {
                    Text(progress.label, fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                }
                LinearProgressIndicator(progress = { progress.fraction },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = Color(palette.accent), trackColor = Color(palette.surface))
            }
        }
        AnimatedVisibility(
            visible = state.captionVisible,
            modifier =
                Modifier.align(when (state.captionOptions.alignment) {
                    HintAlignment.LEFT -> Alignment.TopStart
                    HintAlignment.CENTER -> Alignment.TopCenter
                    HintAlignment.RIGHT -> Alignment.TopEnd
                }).displayCutoutPadding()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            enter = fadeIn(tween(duration)),
            exit = fadeOut(tween(duration)),
        ) {
            ReaderHintBubble(state.caption, state.captionOptions, palette, "reader-position-hint")
        }
        AnimatedVisibility(
            visible = state.showExit,
            modifier = Modifier.align(Alignment.BottomEnd)
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                .padding(end = 20.dp, bottom = 32.dp),
            enter = fadeIn(tween(duration)),
            exit = fadeOut(tween(duration)),
        ) {
            ReaderTooltip(exitLabel) {
                FloatingActionButton(
                    onClick = onExit,
                    modifier = Modifier.semantics { contentDescription = exitLabel }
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
}

@Composable
internal fun ReaderHintBubble(text: String, options: ReadingHintOptions, palette: AppPalette, tag: String) {
    Surface(color = Color(palette.surface).copy(alpha = options.backgroundOpacity / 100f),
        contentColor = Color(palette.foreground), shape = RoundedCornerShape(18.dp)) {
        Text(text, Modifier.testTag(tag).padding(horizontal = 16.dp, vertical = 10.dp),
            fontSize = options.textSize.sp, maxLines = options.fields.size.coerceIn(2, 4),
            overflow = TextOverflow.Ellipsis)
    }
}
