package app.reader404.ui

import android.os.Handler
import android.os.Looper
import app.reader404.media.ImageSettings
import app.reader404.reader.PageSequence

/** Playback follows the disk index; only one displayed item and one deadline are retained. */
internal class GalleryPlayback(private val host: ImageReaderSession) : AutoCloseable {
    private val handler = Handler(Looper.getMainLooper())
    private var generation = 0
    private var target = -1
    private var expected = -1
    private var waiting = false
    private var lookup = false
    private var repeatOnly = false
    private var closed = false
    var running = false
        private set
    private val advance = Runnable { if (running && !closed) step() }
    private val prefs get() = host.a.prefs

    fun cancel() {
        ++generation
        handler.removeCallbacksAndMessages(null)
        running = false
        target = -1
        expected = -1
        waiting = false
        lookup = false
        host.canvas.cancelPlaybackCenter()
        host.video.refreshControls()
    }

    fun ended() {
        if (closed || !host.foreground || host.canvas.grid()) return
        cancel()
        val continuous = prefs.getBoolean(ImageSettings.CONTINUE, false)
        val loop = prefs.getBoolean(ImageSettings.LOOP, false)
        if (!continuous && !loop) return
        running = true
        repeatOnly = !continuous
        expected = host.canvas.currentPage()
        val token = generation
        if (repeatOnly) handler.post {
            if (!closed && running && token == generation && host.foreground) host.video.playFromStart()
        } else findNext()
        host.video.refreshControls()
    }

    fun indexReady() {
        if (running && !repeatOnly && target < 0) { expected = host.canvas.currentPage(); findNext() }
    }

    /** A decoded animation can collapse a predicted pair while continuation is active. */
    fun reindex(before: PageSequence, after: PageSequence): Boolean {
        if (!running || closed) return false
        val position = before.part(expected)
        expected = after.index(position.source, position.half)
        if (target >= 0) {
            val destination = before.part(target)
            target = after.index(destination.source, destination.half)
        }
        ++generation
        handler.removeCallbacks(advance)
        lookup = false
        waiting = true
        host.canvas.cancelPlaybackCenter()
        return true
    }

    fun projectionReady() {
        if (!running || closed) return
        if (repeatOnly) host.video.playFromStart()
        else if (target < 0) findNext()
        else host.canvas.centerForPlayback(expected)
    }

    private fun findNext() {
        if (lookup || host.index == null) return
        lookup = true
        val token = generation
        host.findNextVideo(expected, prefs.getBoolean(ImageSettings.LOOP, false)) { next ->
            if (closed || !running || token != generation) return@findNextVideo
            lookup = false
            if (next == null) cancel()
            else { target = next; step() }
        }
    }

    private fun step() {
        if (closed || !running || !host.foreground || host.count == 0 || host.canvas.grid()) { cancel(); return }
        expected = (expected + 1) % host.count
        waiting = true
        host.canvas.centerForPlayback(expected)
    }

    fun presented(page: Int, ready: Boolean, animated: Boolean, settled: Boolean) {
        if (!running) return
        if (!host.foreground || host.canvas.grid()) { cancel(); return }
        if (repeatOnly || !waiting || page != expected || !ready || !settled) return
        waiting = false
        val token = generation
        if (page == target) handler.post {
            if (!closed && running && token == generation && host.foreground) host.video.playFromStart()
        } else handler.postDelayed(advance, ImageSettings.displayTime(prefs, animated))
    }

    fun settingsChanged() {
        if (!running) return
        val continuous = prefs.getBoolean(ImageSettings.CONTINUE, false)
        val loop = prefs.getBoolean(ImageSettings.LOOP, false)
        if (repeatOnly && (!loop || continuous) || !repeatOnly && !continuous) cancel()
    }

    override fun close() { cancel(); closed = true }
}
