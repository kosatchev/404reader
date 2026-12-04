package app.reader404.ui

import android.R
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext

/** Compose applies the system duration scale; no second reader is kept for transitions. */
@Composable
internal fun readerFade(key: Any?): Modifier {
    val duration = LocalContext.current.resources.getInteger(R.integer.config_shortAnimTime)
    val opacity = remember { Animatable(1f) }
    LaunchedEffect(key) {
        opacity.snapTo(.65f)
        opacity.animateTo(1f, tween(duration))
    }
    return Modifier.graphicsLayer { alpha = opacity.value }
}

@Composable
internal fun MotionVisibility(visible: Boolean, content: @Composable () -> Unit) {
    val duration = LocalContext.current.resources.getInteger(R.integer.config_shortAnimTime)
    // Keep final layout dimensions throughout the fade: WebView/PDF must not reflow per frame.
    AnimatedVisibility(visible, enter = fadeIn(tween(duration)) + slideInVertically(tween(duration)) { -it / 6 },
        exit = fadeOut(tween(duration)) + slideOutVertically(tween(duration)) { -it / 6 }) { content() }
}
