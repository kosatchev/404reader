package app.reader404.ui

import app.reader404.R
import app.reader404.media.ImageSettings
import app.reader404.media.Media3Backend
import app.reader404.media.PlaybackState
import app.reader404.media.VideoBackend
import app.reader404.media.VideoEvents
import app.reader404.media.VideoFactory
import app.reader404.media.VideoKinds
import app.reader404.storage.DirectoryIndex
import app.reader404.storage.DocRef

import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.TextureView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.*
import androidx.media3.exoplayer.*
import androidx.media3.exoplayer.analytics.AnalyticsListener
import java.util.Locale
import kotlin.math.*

internal data class VideoFrame(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 0f,
    val bottom: Float = 0f,
) {
    val width
        get() = (right - left).coerceAtLeast(0f)

    val height
        get() = (bottom - top).coerceAtLeast(0f)
}

internal data class VideoUiState(
    val visible: Boolean = false,
    val bounds: VideoFrame = VideoFrame(),
    val visibleBounds: VideoFrame = VideoFrame(),
    val renderWidth: Int = 1,
    val renderHeight: Int = 1,
    val controls: Boolean = true,
    val playing: Boolean = false,
    val muted: Boolean = false,
    val progress: Float = 0f,
    val seekable: Boolean = false,
    val time: String = "",
    val failure: String = "",
    val rotated: Boolean = false,
)

/** One lazy player, one native texture and Compose controls for the centred local clip. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class GalleryVideo(@JvmField val host: ImageReaderSession) : AutoCloseable {
    @JvmField
    val texture =
        TextureView(host.a).apply {
            isOpaque = false
            alpha = 0f
        }
    private val states = host.a.libraryState.playback
    @JvmField val area = RectF()
    private val handler = Handler(Looper.getMainLooper())
    private var backend: VideoBackend? = null
    @JvmField var uri = ""
    private var savedPosition = 0L
    private var knownDuration = 0L
    private var lastSaved = 0L
    private var loaded = false
    @JvmField var commandedPlay = false
    private var requestedPlay = false
    @JvmField var pausedByUser = false
    private var finished = false
    private var moving = false
    private var seeking = false
    private var lastAutoplay = autoplay()
    private var foreground = host.foreground
    @JvmField var controlsVisible = true
    private var closed = false
    private var failure = ""
    private var renderWidth = 1
    private var renderHeight = 1
    private var middleX = 0f
    private var middleY = 0f
    private var publishPending = false
    var viewState by mutableStateOf(VideoUiState())
        private set

    private val publisher = Runnable {
        publishPending = false
        if (!closed) publish()
    }
    private val ticker =
        object : Runnable {
            override fun run() {
                if (closed || !foreground || !loaded) return
                refreshControls()
                if (SystemClock.uptimeMillis() - lastSaved > 5000) {
                    remember()
                    host.a.current
                        ?.takeIf { it.uri == uri }
                        ?.let { host.a.libraryState.persist(it) }
                    lastSaved = SystemClock.uptimeMillis()
                }
                if (commandedPlay) handler.postDelayed(this, 250)
            }
        }

    fun bind(row: DirectoryIndex.Row?, bounds: RectF?, grid: Boolean, duration: Long) {
        val next =
            if (row != null && VideoKinds.supported(row.name, row.mime) && !grid && bounds != null)
                row.uri
            else ""
        val changed = next != uri
        val durationChanged = knownDuration != duration
        if (changed) {
            remember()
            stopLoaded()
            uri = next
            val state = states.get(uri)
            savedPosition =
                state?.position ?: host.a.current?.takeIf { it.uri == uri }?.videoPosition ?: 0
            pausedByUser = state?.paused == true
            finished = state?.ended == true
            requestedPlay = false
            failure = ""
            controlsVisible = true
        }
        knownDuration = duration
        if (uri.isEmpty()) {
            host.a.keepReadingScreenOn(false)
            refreshControls()
            return
        }
        val rect = requireNotNull(bounds)
        area.set(rect)
        val rotated = host.canvas.rotated(host.canvas.currentPage())
        val width = max(1, if (rotated) host.canvas.getHeight() else host.canvas.getWidth()).toFloat()
        val height = width * if (rotated) rect.width() / max(1f, rect.height()) else rect.height() / max(1f, rect.width())
        val sample =
            min(1f, min(4096f / max(width, height), sqrt(4f * 1024 * 1024 / (width * height))))
        renderWidth = max(1, (width * sample).roundToInt())
        renderHeight = max(1, (height * sample).roundToInt())
        val visible = RectF(rect)
        if (
            visible.intersect(
                0f,
                0f,
                host.canvas.getWidth().toFloat(),
                host.canvas.getHeight().toFloat(),
            )
        ) {
            middleX = visible.centerX()
            middleY = visible.centerY()
        }
        if (changed) sync() else if (durationChanged) refreshControls()
        // bind runs during canvas drawing. Publish geometry after this frame, without a draw loop.
        refreshControls()
    }

    private fun autoplay() = host.a.prefs.getBoolean(ImageSettings.AUTO_VIDEO, false)

    fun sync() {
        if (closed) return
        val desired =
            uri.isNotEmpty() &&
                foreground &&
                !moving &&
                !seeking &&
                failure.isEmpty() &&
                (requestedPlay || autoplay() && !pausedByUser && !finished && !host.playback.running)
        if (desired) {
            try {
                if (backend == null)
                    backend =
                        factory.create(
                            texture,
                            object : VideoEvents {
                                override fun changed() {
                                    if (closed) return
                                    if (loaded && backend?.ended() == true && !finished) {
                                        finished = true
                                        requestedPlay = false
                                        commandedPlay = false
                                        remember()
                                        host.playback.ended()
                                    }
                                    refreshControls()
                                }

                                override fun firstFrame() {
                                    if (!closed && loaded) texture.alpha = 1f
                                }

                                override fun size(width: Int, height: Int) {
                                    if (!closed && loaded) host.videoSize(uri, width, height)
                                }

                                override fun failed() {
                                    if (!closed && loaded) fail()
                                }

                                override fun interrupted() {
                                    if (closed || !foreground || !loaded) return
                                    requestedPlay = false
                                    pausedByUser = true
                                    host.playback.cancel()
                                    sync()
                                    remember()
                                }
                            },
                        )
                if (!loaded) {
                    loaded = true
                    backend?.mute(host.a.prefs.getBoolean("media_muted", false))
                    backend?.load(uri, savedPosition)
                }
            } catch (_: RuntimeException) {
                fail()
                return
            } catch (_: LinkageError) {
                fail()
                return
            }
        }
        if (loaded && backend != null && commandedPlay != desired) {
            commandedPlay = desired
            backend?.play(desired)
        }
        handler.removeCallbacks(ticker)
        if (desired) handler.postDelayed(ticker, 250)
        refreshControls()
    }

    private fun fail() {
        if (closed) return
        host.playback.cancel()
        remember()
        failure = host.a.s(R.string.video_invalid)
        requestedPlay = false
        pausedByUser = true
        stopLoaded()
        controlsVisible = true
        refreshControls()
    }

    fun togglePlay() {
        if (closed || uri.isEmpty() || !foreground || moving) return
        host.playback.cancel()
        if (commandedPlay) {
            requestedPlay = false
            pausedByUser = true
        } else {
            if (finished || loaded && backend?.ended() == true) {
                host.cancelPositionRestore()
                savedPosition = 0
                if (loaded) backend?.seek(0)
            }
            finished = false
            failure = ""
            pausedByUser = false
            requestedPlay = true
        }
        sync()
        remember()
    }

    fun playFromStart() {
        if (closed || uri.isEmpty() || !foreground || moving) return
        host.cancelPositionRestore()
        savedPosition = 0
        if (loaded) backend?.seek(0)
        finished = false
        pausedByUser = false
        failure = ""
        requestedPlay = true
        sync()
        remember()
    }

    fun toggleControls() {
        if (uri.isNotEmpty()) {
            controlsVisible = !controlsVisible
            refreshControls()
        }
    }

    fun toggleMute() {
        val muted = !host.a.prefs.getBoolean("media_muted", false)
        host.a.prefs.edit().putBoolean("media_muted", muted).apply()
        backend?.mute(muted)
        refreshControls()
    }

    fun singleTap(x: Float, y: Float): Boolean {
        if (uri.isEmpty() || !area.contains(x, y)) return false
        val radius = host.a.dp(36f)
        if (abs(x - middleX) <= radius && abs(y - middleY) <= radius) togglePlay()
        else toggleControls()
        return true
    }

    fun centreTouch(event: MotionEvent, left: Float, top: Float): Boolean {
        val copy = MotionEvent.obtain(event)
        return try {
            copy.offsetLocation(left, top)
            host.canvas.touch(copy)
        } finally {
            copy.recycle()
        }
    }

    fun motionStarted() {
        if (!moving) {
            moving = true
            requestedPlay = false
            sync()
            remember()
        }
    }

    fun motionEnded() {
        if (moving) {
            moving = false
            sync()
        }
    }

    fun active(value: Boolean) {
        foreground = value && !closed
        if (!foreground) {
            cancelSeek()
            requestedPlay = false
            remember()
            stopLoaded()
            backend?.close()
            backend = null
        } else {
            lastAutoplay = autoplay()
            sync()
        }
        refreshControls()
    }

    fun settingsChanged() {
        val next = autoplay()
        if (lastAutoplay && !next) requestedPlay = false
        lastAutoplay = next
        sync()
    }

    private fun duration(): Long =
        backend?.takeIf { loaded && it.duration() > 0 }?.duration() ?: knownDuration

    fun remember() {
        if (uri.isEmpty()) return
        if (loaded) backend?.let { savedPosition = max(0, it.position()) }
        states.put(uri, PlaybackState(savedPosition, pausedByUser, finished))
        host.a.current?.takeIf { it.uri == uri }?.videoPosition = savedPosition
    }

    fun position(value: Long) {
        host.cancelPositionRestore()
        applyPosition(value)
    }

    fun restorePosition(target: String,value: Long) {
        if (!closed && uri==target) applyPosition(value)
    }

    private fun applyPosition(value: Long) {
        savedPosition = max(0, value)
        finished = false
        if (loaded) backend?.seek(savedPosition)
        if (uri.isNotEmpty()) states.put(uri, PlaybackState(savedPosition, pausedByUser, false))
        host.a.current?.videoPosition = savedPosition
        refreshControls()
    }

    fun save(ref: DocRef) {
        if (ref.uri == uri) {
            remember()
            ref.videoPosition = savedPosition
        }
    }

    private fun stopLoaded() {
        cancelSeek()
        handler.removeCallbacks(ticker)
        commandedPlay = false
        loaded = false
        backend?.stop()
        texture.alpha = 0f
        host.a.keepReadingScreenOn(false)
    }

    fun reset() {
        remember()
        stopLoaded()
        uri = ""
        failure = ""
        refreshControls()
    }

    fun seek(value: Float) {
        val player = backend ?: return
        if (!loaded || !player.seekable()) return
        val duration = duration()
        if (duration <= 0) return
        if (!seeking) {
            host.cancelPositionRestore()
            seeking = true
            player.play(false)
        }
        finished = false
        if (!commandedPlay) pausedByUser = true
        savedPosition = (duration * value.coerceIn(0f, 1f).toDouble()).toLong()
        player.seek(savedPosition)
        refreshControls()
    }

    fun seekFinished() {
        if (!seeking) return
        seeking = false
        backend?.play(commandedPlay && foreground && !moving)
        remember()
        refreshControls()
    }

    /** Retire a removed gesture without starting playback or losing its chosen position. */
    fun cancelSeek() {
        if (!seeking) return
        seeking = false
        requestedPlay = false
        pausedByUser = true
        if (loaded) backend?.play(false)
        commandedPlay = false
        remember()
        refreshControls()
    }

    fun canSeek() = loaded && backend?.seekable() == true && duration() > 0

    fun refreshControls() {
        val playing = loaded && backend?.playing() == true && foreground && !moving
        host.a.keepReadingScreenOn(playing || host.playback.running && foreground)
        if (!publishPending && !closed) {
            publishPending = true
            handler.post(publisher)
        }
    }

    private fun publish() {
        val position =
            if (seeking) savedPosition else backend?.takeIf { loaded }?.position() ?: savedPosition
        val duration = duration()
        val visible = RectF(area)
        visible.intersect(
            0f,
            0f,
            host.canvas.getWidth().toFloat(),
            host.canvas.getHeight().toFloat(),
        )
        viewState =
            VideoUiState(
                uri.isNotEmpty(),
                VideoFrame(area.left, area.top, area.right, area.bottom),
                VideoFrame(visible.left, visible.top, visible.right, visible.bottom),
                renderWidth,
                renderHeight,
                controlsVisible,
                commandedPlay,
                host.a.prefs.getBoolean("media_muted", false),
                if (duration > 0) (position.toDouble() / duration).toFloat().coerceIn(0f, 1f)
                else 0f,
                loaded && backend?.seekable() == true && duration > 0,
                clock(position) + " / " + clock(duration),
                failure,
                host.canvas.rotated(host.canvas.currentPage()),
            )
    }

    override fun close() {
        if (closed) return
        remember()
        closed = true
        foreground = false
        stopLoaded()
        backend?.close()
        backend = null
        handler.removeCallbacks(publisher)
        publishPending = false
    }

    companion object {
        @JvmField var factory = VideoFactory { texture, events -> Media3Backend(texture, events) }

        @JvmStatic
        fun clock(millis: Long): String {
            val seconds = max(0, millis) / 1000
            return if (seconds >= 3600)
                String.format(
                    Locale.ROOT,
                    "%d:%02d:%02d",
                    seconds / 3600,
                    seconds / 60 % 60,
                    seconds % 60,
                )
            else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
        }
    }

}
