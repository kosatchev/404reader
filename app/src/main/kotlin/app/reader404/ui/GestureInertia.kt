package app.reader404.ui

import android.view.MotionEvent
import android.view.VelocityTracker
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

/** A single gesture, measured in fractions of a page or thumbnail transition per second. */
internal class GestureVelocity {
    private var tracker: VelocityTracker? = null
    private var down = 0L
    private var lastTime = 0L
    private var lastMotion = 0L
    private var position = 0f
    private var direction = 0f

    fun start(time: Long, value: Float = 0f) {
        clear()
        down = time
        lastTime = time
        lastMotion = time
        position = value
        tracker = VelocityTracker.obtain()
        add(time, value, MotionEvent.ACTION_DOWN)
    }

    fun sample(time: Long, value: Float) {
        if (tracker == null || time <= lastTime) return
        val delta = value - position
        if (abs(delta) <= .0001f) {
            lastTime = time
            return
        }
        if (abs(delta) > .0001f) {
            // A deliberate reversal must not inherit the velocity of the outward stroke.
            if (direction != 0f && sign(delta) != direction) {
                tracker?.clear()
                down = lastTime
                add(lastTime, position, MotionEvent.ACTION_DOWN)
            }
            direction = sign(delta)
            lastMotion = time
        }
        add(time, value, MotionEvent.ACTION_MOVE)
        lastTime = time
        position = value
    }

    private fun add(time: Long, value: Float, action: Int) {
        val event = MotionEvent.obtain(down, time, action, value * 1000f, 0f, 0)
        try { tracker?.addMovement(event) } finally { event.recycle() }
    }

    fun velocity(time: Long): Float {
        if (tracker == null || time - lastMotion > 100) return 0f
        tracker?.computeCurrentVelocity(1000, 16000f)
        val velocity = (tracker?.xVelocity ?: 0f) / 1000f
        // A stationary release has no new stroke; fade its age instead of fitting a fake reversal.
        val freshness = (1f - (time - lastMotion).coerceAtLeast(0) / 100f).coerceIn(0f, 1f)
        return if (velocity * direction > 0f) velocity * freshness else 0f
    }

    fun clear() {
        tracker?.recycle()
        tracker = null
        direction = 0f
    }
}

/** Short, bounded braking travel; the prediction does not depend on animation speed. */
internal object GestureInertia {
    fun project(position: Float, velocity: Float, minimumVelocity: Float, deceleration: Float, limit: Float): Float {
        if (!velocity.isFinite() || abs(velocity) < minimumVelocity) return position
        return position + sign(velocity) * min(limit, velocity * velocity / (2f * deceleration))
    }

    fun pinch(progress: Float, velocity: Float): Float =
        if (progress < .06f) progress else project(progress, velocity, .15f, 6f, .16f).coerceIn(0f, .5f)
}
