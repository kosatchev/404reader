package app.reader404.ui

import app.reader404.R

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.view.animation.AnimationUtils
import java.util.function.Consumer
import kotlin.math.abs

/** ValueAnimator observes the system duration scale and disabled animations. */
internal class ZoomTransition : AutoCloseable {
    @JvmField var animator: ValueAnimator? = null

    fun running(): Boolean = animator != null

    fun cancel() {
        val previous = animator ?: return
        animator = null
        previous.cancel()
    }

    /** Complete accepted motion explicitly; cancellation never performs its final action. */
    fun finish() { animator?.end() }

    fun start(
        context: Context,
        from: Float,
        to: Float,
        frame: Consumer<Float>,
        finished: Runnable,
    ) {
        startMotion(context, from, to, frame, finished, 1f, false, 0f)
    }

    /** Continue a drag from its existing offset, using only the remaining travel time. */
    fun settle(context: Context, from: Float, to: Float, distance: Float, frame: Consumer<Float>, finished: Runnable,
        velocity: Float = 0f) {
        startMotion(context, from, to, frame, finished, distance.coerceIn(0f, 1f), true, velocity)
    }

    private fun startMotion(context: Context, from: Float, to: Float, frame: Consumer<Float>,
        finished: Runnable, fraction: Float, settling: Boolean, velocity: Float) {
        cancel()
        if (!ValueAnimator.areAnimatorsEnabled() || abs(from - to) < .00001f) {
            frame.accept(to)
            finished.run()
            return
        }
        val next = ValueAnimator.ofFloat(from, to)
        animator = next
        next.duration =
            (context.resources.getInteger(android.R.integer.config_shortAnimTime) * fraction).toLong().coerceAtLeast(1)
        next.interpolator =
            AnimationUtils.loadInterpolator(context, if (settling) android.R.interpolator.linear_out_slow_in
                else android.R.interpolator.fast_out_slow_in)
        if (settling && velocity.isFinite() && velocity * (to - from) > 0f) {
            next.duration = minOf(next.duration, (2000f * abs(to - from) / abs(velocity)).toLong().coerceAtLeast(1))
            val tangent = (velocity * next.duration / 1000f / (to - from)).coerceIn(0f, 3f)
            next.setInterpolator { t ->
                val square = t * t
                val cube = square * t
                (-2f * cube + 3f * square) + tangent * (cube - 2f * square + t)
            }
        }
        next.addUpdateListener { if (animator === next) frame.accept(it.animatedValue as Float) }
        next.addListener(
            object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(value: Animator) {
                    if (animator === next) animator = null
                }

                override fun onAnimationEnd(value: Animator) {
                    if (animator !== next) return
                    animator = null
                    finished.run()
                }
            }
        )
        next.start()
    }

    override fun close() {
        cancel()
    }
}
