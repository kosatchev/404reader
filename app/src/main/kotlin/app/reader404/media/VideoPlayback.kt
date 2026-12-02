package app.reader404.media

import android.net.Uri
import android.view.TextureView
import androidx.media3.common.*
import androidx.media3.exoplayer.*
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlin.math.*

internal interface VideoEvents {
    fun changed()

    fun firstFrame()

    fun size(width: Int, height: Int)

    fun failed()

    fun interrupted()
}

internal interface VideoBackend : AutoCloseable {
    fun load(uri: String, position: Long)

    fun play(value: Boolean)

    fun seek(position: Long)

    fun position(): Long

    fun duration(): Long

    fun playing(): Boolean

    fun ended(): Boolean

    fun seekable(): Boolean

    fun mute(value: Boolean)

    fun stop()

    override fun close()
}

internal fun interface VideoFactory {
    fun create(texture: TextureView, events: VideoEvents): VideoBackend
}


@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class Media3Backend(texture: TextureView, events: VideoEvents) : VideoBackend {
    private val player: ExoPlayer
    private var currentUri = ""

    init {
        val context = texture.context.applicationContext
        val load =
            DefaultLoadControl.Builder()
                .setBufferDurationsMsForLocalPlayback(1000, 5000, 250, 500)
                .setBufferDurationsMsForStreaming(1000, 5000, 250, 500)
                .setTargetBufferBytes(12 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholdsForLocalPlayback(false)
                .setPrioritizeTimeOverSizeThresholdsForStreaming(false)
                .setBackBuffer(0, false)
                .build()
        player =
            ExoPlayer.Builder(
                    context,
                    DefaultRenderersFactory(context).setEnableDecoderFallback(true),
                )
                .setLoadControl(load)
                .build()
        player.setWakeMode(C.WAKE_MODE_NONE)
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true,
        )
        player.setHandleAudioBecomingNoisy(true)
        player.trackSelectionParameters =
            player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        player.setVideoTextureView(texture)
        player.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) = events.changed()

                override fun onIsPlayingChanged(isPlaying: Boolean) = events.changed()

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (
                        !playWhenReady &&
                            (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
                                reason ==
                                    Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
                    )
                        events.interrupted()
                }
            }
        )
        player.addAnalyticsListener(
            object : AnalyticsListener {
                private fun current(event: AnalyticsListener.EventTime): Boolean {
                    if (currentUri.isEmpty()) return false
                    if (event.timeline.isEmpty)
                        return player.currentMediaItem?.mediaId == currentUri
                    return event.windowIndex >= 0 &&
                        event.windowIndex < event.timeline.windowCount &&
                        event.timeline
                            .getWindow(event.windowIndex, Timeline.Window())
                            .mediaItem
                            .mediaId == currentUri
                }

                override fun onPlayerError(
                    eventTime: AnalyticsListener.EventTime,
                    error: PlaybackException,
                ) {
                    if (current(eventTime)) events.failed()
                }

                override fun onRenderedFirstFrame(
                    eventTime: AnalyticsListener.EventTime,
                    output: Any,
                    renderTimeMs: Long,
                ) {
                    if (current(eventTime)) events.firstFrame()
                }

                override fun onVideoSizeChanged(
                    eventTime: AnalyticsListener.EventTime,
                    videoSize: VideoSize,
                ) {
                    if (current(eventTime))
                        events.size(
                            max(
                                1,
                                (videoSize.width * videoSize.pixelWidthHeightRatio)
                                    .roundToInt(),
                            ),
                            videoSize.height,
                        )
                }
            }
        )
    }

    override fun load(uri: String, position: Long) {
        val parsed = Uri.parse(uri)
        require(parsed.scheme == "file" || parsed.scheme == "content") { "Local clips only" }
        currentUri = uri
        player.setMediaItem(
            MediaItem.Builder().setUri(parsed).setMediaId(uri).build(),
            position,
        )
        player.prepare()
    }

    override fun play(value: Boolean) {
        player.playWhenReady = value
    }

    override fun seek(position: Long) {
        player.seekTo(position)
    }

    override fun position() = max(0, player.currentPosition)

    override fun duration() = max(0, player.duration)

    override fun playing() = player.isPlaying

    override fun ended() = player.playbackState == Player.STATE_ENDED

    override fun seekable() = player.isCurrentMediaItemSeekable

    override fun mute(value: Boolean) {
        player.volume = if (value) 0f else 1f
    }

    override fun stop() {
        currentUri = ""
        player.pause()
        player.stop()
        player.clearMediaItems()
    }

    override fun close() = player.release()
}
