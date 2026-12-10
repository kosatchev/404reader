package app.reader404.ui

import app.reader404.R

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun GalleryVideoSurface(video: GalleryVideo, modifier: Modifier = Modifier) {
    val state = video.viewState
    Box(modifier.fillMaxSize().clipToBounds().testTag("video-overlay")) {
        if (state.visible) {
            Layout(
                content = {
                    AndroidView(
                        factory = {
                            video.texture.also { texture ->
                                (texture.parent as? android.view.ViewGroup)?.removeView(texture)
                            }
                        },
                        modifier = Modifier.testTag("video-texture"),
                    )
                },
                modifier =
                    Modifier.fillMaxSize()
                        .graphicsLayer { alpha = if (video.host.canvas.pageMotionActive) 0f else 1f }
                        .pointerInteropFilter { video.host.canvas.touch(it) },
            ) { children, constraints ->
                val texture =
                    children
                        .single()
                        .measure(Constraints.fixed(state.renderWidth, state.renderHeight))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    texture.placeWithLayer(0, 0) {
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = (if (state.rotated) state.bounds.height else state.bounds.width) / state.renderWidth
                        scaleY = (if (state.rotated) state.bounds.width else state.bounds.height) / state.renderHeight
                        rotationZ = if (state.rotated) 90f else 0f
                        translationX = if (state.rotated) state.bounds.right else state.bounds.left
                        translationY = state.bounds.top
                    }
                }
            }
            if (state.controls && !video.host.canvas.pageMotionActive) {
                DisposableEffect(video) { onDispose { video.cancelSeek() } }
                val density = LocalDensity.current
                val visible = state.visibleBounds
                val radius = with(density) { 28.dp.toPx() }
                val left = (visible.left + visible.right) / 2 - radius
                val top = (visible.top + visible.bottom) / 2 - radius
                val label =
                    stringResource(if (state.playing) R.string.video_pause else R.string.video_play)
                Box(
                    Modifier.offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(Color(0x66000000))
                        .testTag("video-play")
                        .semantics {
                            role = Role.Button
                            contentDescription = label
                            onClick {
                                video.togglePlay()
                                true
                            }
                        }
                        .pointerInteropFilter { video.centreTouch(it, left, top) },
                    contentAlignment = Alignment.Center,
                ) {
                    VideoSymbol(if (state.playing) 1 else 0)
                }
                val bottomHeight = with(density) { 76.dp.toPx() }.coerceAtMost(visible.height)
                Column(
                    Modifier.offset {
                            IntOffset(
                                visible.left.roundToInt(),
                                (visible.bottom - bottomHeight).roundToInt(),
                            )
                        }
                        .width(with(density) { visible.width.toDp() })
                        .height(with(density) { bottomHeight.toDp() })
                        .background(Color(0x66000000))
                ) {
                    Row(
                        Modifier.fillMaxWidth().height(44.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            state.time,
                            Modifier.padding(start = 8.dp).weight(1f),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                        IconButton(video::toggleMute, Modifier.size(44.dp).testTag("video-mute")) {
                            Box(
                                Modifier.semantics {
                                    contentDescription =
                                        video.host.a.s(
                                            if (state.muted) R.string.video_unmute
                                            else R.string.video_mute
                                        )
                                }
                            ) {
                                VideoSymbol(if (state.muted) 3 else 2)
                            }
                        }
                    }
                    val slider = rememberSliderState(state.progress)
                    LaunchedEffect(state.progress) { slider.value = state.progress }
                    val changeProgress: (Float) -> Unit = { value ->
                        slider.value = value.coerceIn(0f, 1f)
                        video.seek(slider.value)
                    }
                    Box(
                        Modifier.fillMaxWidth()
                            .height(32.dp)
                            .testTag("video-progress")
                            .clearAndSetSemantics {
                                val current = video.viewState
                                contentDescription = video.host.a.s(R.string.video_progress)
                                progressBarRangeInfo = ProgressBarRangeInfo(slider.value, 0f..1f)
                                if (!current.seekable) disabled()
                                setProgress { requested ->
                                    val target = requested.coerceIn(0f, 1f)
                                    if (!video.viewState.seekable || target == slider.value) false
                                    else {
                                        changeProgress(target)
                                        video.seekFinished()
                                        true
                                    }
                                }
                            }
                    ) {
                        Slider(
                            state = slider,
                            onValueChange = changeProgress,
                            onValueChangeFinished = video::seekFinished,
                            enabled = state.seekable,
                            modifier =
                                Modifier.fillMaxWidth().height(32.dp).padding(horizontal = 6.dp),
                            colors =
                                SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = Color.White,
                                    inactiveTrackColor = Color.White.copy(alpha = .4f),
                                ),
                        )
                    }
                }
                if (state.failure.isNotEmpty())
                    Text(
                        state.failure,
                        Modifier.offset {
                                IntOffset(visible.left.roundToInt(), visible.top.roundToInt())
                            }
                            .width(with(density) { visible.width.toDp() })
                            .background(Color(0xbb000000))
                            .padding(8.dp)
                            .testTag("video-error"),
                        color = Color.White,
                        style = MaterialTheme.typography.bodySmall,
                    )
            }
        }
    }
}

@Composable
private fun VideoSymbol(kind: Int) {
    Canvas(Modifier.size(24.dp)) {
        withTransform({
            scale(size.width / 24f, size.height / 24f, androidx.compose.ui.geometry.Offset.Zero)
        }) {
            if (kind == 0) {
                val path =
                    Path().apply {
                        moveTo(6f, 3f)
                        lineTo(21f, 12f)
                        lineTo(6f, 21f)
                        close()
                    }
                drawPath(path, Color.White)
            } else if (kind == 1) {
                drawRect(
                    Color.White,
                    androidx.compose.ui.geometry.Offset(5f, 3f),
                    androidx.compose.ui.geometry.Size(5f, 18f),
                )
                drawRect(
                    Color.White,
                    androidx.compose.ui.geometry.Offset(14f, 3f),
                    androidx.compose.ui.geometry.Size(5f, 18f),
                )
            } else {
                val path =
                    Path().apply {
                        moveTo(2f, 9f)
                        lineTo(6f, 9f)
                        lineTo(12f, 4f)
                        lineTo(12f, 20f)
                        lineTo(6f, 15f)
                        lineTo(2f, 15f)
                        close()
                    }
                drawPath(path, Color.White)
                if (kind == 3) {
                    drawLine(
                        Color.White,
                        androidx.compose.ui.geometry.Offset(16f, 8f),
                        androidx.compose.ui.geometry.Offset(22f, 16f),
                        2f,
                    )
                    drawLine(
                        Color.White,
                        androidx.compose.ui.geometry.Offset(22f, 8f),
                        androidx.compose.ui.geometry.Offset(16f, 16f),
                        2f,
                    )
                } else
                    drawArc(
                        Color.White,
                        -60f,
                        120f,
                        false,
                        androidx.compose.ui.geometry.Offset(8f, 5f),
                        androidx.compose.ui.geometry.Size(14f, 14f),
                        style = Stroke(2f),
                    )
            }
        }
    }
}
