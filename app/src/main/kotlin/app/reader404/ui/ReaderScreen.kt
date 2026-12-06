package app.reader404.ui

import app.reader404.reader.GesturePolicy

import app.reader404.MainActivity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs
import kotlin.math.roundToInt

/** Owns this Activity's brightness and screen flag; never changes the phone's settings. */
internal class ReaderScreen(private val app: MainActivity) : AutoCloseable {
    data class Options(val system: Boolean = true, val percent: Int = 50,
        val gesture: Boolean = false, val awake: Int = 5)

    var options by mutableStateOf(Options(app.prefs.getBoolean(SYSTEM, true),
        app.prefs.getInt(PERCENT, 50).coerceIn(1, 100), app.prefs.getBoolean(GESTURE, false),
        app.prefs.getInt(AWAKE, 5).takeIf { it in TIMES } ?: 5))
        private set
    var gesturePercent by mutableStateOf<Int?>(null)
        private set
    var interceptedNow = false
        private set
    private val handler = Handler(Looper.getMainLooper())
    private var foreground = false
    private var active = false
    private var document: String? = null
    private var lastInteraction = 0L
    private var scheduled = false
    private var playing = false
    private var held = false
    private var preview: Int? = null
    private var closed = false
    private var tracking = false
    private var claimed = false
    private var blocked = false
    private var downX = 0f
    private var downY = 0f
    private var initialPercent = 50
    private val slop = ViewConfiguration.get(app).scaledTouchSlop
    private val expiry = Runnable { scheduled = false; apply() }

    fun foreground(on: Boolean) {
        foreground = on
        if (!on) { playing = false; cancelGesture() }
        refresh()
    }

    fun refresh() {
        if (closed) return
        val uri = app.current?.uri
        val reading = foreground && app.screen == "home" && uri != null
        if (reading != active || uri != document) {
            lastInteraction = SystemClock.uptimeMillis()
            cancelTimer()
            if (uri != document) playing = false
            if (!reading || uri != document) cancelGesture()
        }
        active = reading
        document = uri
        apply()
    }

    fun interaction() {
        if (!active || closed) return
        lastInteraction = SystemClock.uptimeMillis()
        if (!held) apply()
    }

    fun videoPlaying(on: Boolean) {
        playing = on
        apply()
    }

    fun change(value: Options) {
        options = value.copy(percent = value.percent.coerceIn(1, 100), awake = value.awake.takeIf { it in TIMES } ?: 5)
        app.prefs.edit().putBoolean(SYSTEM, options.system).putInt(PERCENT, options.percent)
            .putBoolean(GESTURE, options.gesture).putInt(AWAKE, options.awake).apply()
        preview = null
        lastInteraction = SystemClock.uptimeMillis()
        cancelTimer()
        apply()
    }

    fun previewBrightness(percent: Int) { preview = percent.coerceIn(1, 100); apply() }
    fun cancelPreview() { preview = null; apply() }

    private fun apply() {
        if (closed) return
        val brightness = if (!active) -1f else preview?.div(100f)
            ?: if (options.system) -1f else options.percent / 100f
        val attributes = app.window.attributes
        if (attributes.screenBrightness != brightness) {
            attributes.screenBrightness = brightness
            app.window.attributes = attributes
        }
        val until = lastInteraction + options.awake.coerceAtLeast(0) * 60000L
        val keep = active && (playing || options.awake == -1 ||
            (options.awake > 0 && SystemClock.uptimeMillis() < until))
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        held = keep
        if ((app.window.attributes.flags and flag != 0) != keep) {
            if (keep) app.window.addFlags(flag) else app.window.clearFlags(flag)
        }
        if (!active || playing || options.awake <= 0 || !keep) cancelTimer()
        else if (!scheduled) { scheduled = true; handler.postAtTime(expiry, until) }
    }

    private fun cancelTimer() { handler.removeCallbacks(expiry); scheduled = false }

    /** Claim only vertical one-finger strokes in the reader's left strip. */
    fun touch(event: MotionEvent): Boolean {
        interceptedNow = false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelGesture()
            val density = app.resources.displayMetrics.density
            tracking = active && options.gesture && app.hasWindowFocus() && event.x in 0f..(24f * density) &&
                event.y > 72f * density && event.y < app.root.height - 72f * density
            if (!tracking) return false
            downX = event.x; downY = event.y
            initialPercent = if (options.system) (Settings.System.getInt(app.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS, 128) / 255f * 100).roundToInt().coerceIn(1, 100) else options.percent
            return false
        }
        if (event.pointerCount > 1) {
            if (claimed) { blocked = true; cancelPreview(); gesturePercent = null }
            tracking = false
        }
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            val consumed = claimed || blocked
            cancelGesture()
            return consumed
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val consumed = claimed || blocked
            if (claimed && !blocked) preview?.let { change(options.copy(system = false, percent = it)) }
            cancelGesture()
            return consumed
        }
        if (blocked) return true
        if (!tracking) return claimed
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            val dx = event.x - downX
            val dy = event.y - downY
            if (!claimed) {
                if (abs(dx) > slop && abs(dx) >= abs(dy)) { tracking = false; return false }
                if (abs(dy) <= slop || abs(dy) <= abs(dx) * 1.3f) return false
                claimed = true
                interceptedNow = true
            }
            val percent = GesturePolicy.brightness(initialPercent, dy / app.resources.displayMetrics.density)
            gesturePercent = percent
            previewBrightness(percent)
            return true
        }
        return claimed
    }

    private fun cancelGesture() {
        tracking = false; claimed = false; blocked = false
        gesturePercent = null
        preview = null
        if (!closed) apply()
    }

    override fun close() {
        foreground(false)
        cancelTimer()
        closed = true
    }

    companion object {
        const val SYSTEM = "reader_screen_system_brightness"
        const val PERCENT = "reader_screen_brightness_percent"
        const val GESTURE = "reader_screen_brightness_gesture"
        const val AWAKE = "reader_screen_awake_minutes"
        val TIMES = listOf(0, 5, 10, 30, -1)
    }
}
