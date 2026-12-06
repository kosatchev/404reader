package app.reader404.reader

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/** Distances are dp, velocities dp/s. Viewports only limit otherwise unreachable gestures. */
internal object GesturePolicy {
    const val PAGE_DISTANCE = 96f
    const val PAGE_MINIMUM = 32f
    const val PINCH_DISTANCE = 64f

    fun project(position: Float, velocity: Float, minimumVelocity: Float, deceleration: Float, limit: Float): Float {
        if (!velocity.isFinite() || abs(velocity) < minimumVelocity) return position
        return position + sign(velocity) * min(limit, velocity * velocity / (2f * deceleration))
    }

    fun turnPage(distance: Float, velocity: Float, width: Float): Boolean {
        val threshold = min(PAGE_DISTANCE, width.coerceAtLeast(1f) * .4f)
        val minimum = min(PAGE_MINIMUM, threshold / 3f)
        if (abs(distance) < minimum) return false
        val predicted = project(distance, velocity, 400f, 6000f, threshold - minimum)
        return predicted * distance > 0 && abs(predicted) >= threshold
    }

    fun pinchDistance(span: Float, viewport: Float): Float =
        min(PINCH_DISTANCE, min(span * .5f, viewport * .25f)).coerceAtLeast(1f)

    fun pinchProjection(distance: Float, velocity: Float, threshold: Float): Float =
        if (abs(distance) < threshold * .25f) distance
        else project(distance, velocity, 80f, 4000f, min(16f, threshold * .25f))

    fun brightness(initial: Int, distance: Float): Int = (initial - distance / 2.4f).roundToInt().coerceIn(1, 100)
}
