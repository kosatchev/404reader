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

    fun start(
        context: Context,
        from: Float,
        to: Float,
        frame: Consumer<Float>,
        finished: Runnable,
    ) {
        cancel()
        if (!ValueAnimator.areAnimatorsEnabled() || abs(from - to) < .00001f) {
            frame.accept(to)
            finished.run()
            return
        }
        val next = ValueAnimator.ofFloat(from, to)
        animator = next
        next.duration =
            context.resources.getInteger(android.R.integer.config_shortAnimTime).toLong()
        next.interpolator =
            AnimationUtils.loadInterpolator(context, android.R.interpolator.fast_out_slow_in)
        next.addUpdateListener { frame.accept(it.animatedValue as Float) }
        next.addListener(
            object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(value: Animator) {
                    if (animator === next) animator = null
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
