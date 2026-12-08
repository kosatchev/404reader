package app.reader404.ui

import android.animation.ValueAnimator
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ZoomTransitionTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val motion = ZoomTransition()
    private var value = 0f
    private var completions = 0
    private fun scale(value: Float) = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, value)
    @Before fun setup() { scale(1f) }
    @After fun close() { motion.close(); scale(1f) }
    private fun start() = motion.start(context, 0f, 100f, { value = it }, { completions++ })

    @Test fun cancelKeepsTheCurrentFrameWithoutCompletingTheAction() {
        start()
        val animator = requireNotNull(motion.animator)
        animator.currentPlayTime = animator.duration / 2
        val before = value
        assertTrue(before in 1f..99f)
        motion.cancel()
        assertFalse(motion.running())
        assertEquals(before, value, 0f)
        assertEquals(0, completions)
        animator.end()
        assertEquals(before, value, 0f)
        assertEquals(0, completions)
    }
    @Test fun replacementCannotRunOldFramesOrTheOldCompletion() {
        start()
        val old = requireNotNull(motion.animator)
        var next = 0
        motion.start(context, 10f, 20f, { value = it }, { next++ })
        val current = requireNotNull(motion.animator)
        old.end()
        assertSame(current, motion.animator)
        assertEquals(0, completions)
        current.end()
        assertEquals(20f, value, 0f)
        assertEquals(1, next)
    }
    @Test fun finishAppliesTheLastFrameAndCompletesExactlyOnce() {
        start()
        motion.finish(); motion.finish(); motion.cancel()
        assertEquals(100f, value, 0f)
        assertEquals(1, completions)
        assertFalse(motion.running())
    }
    @Test fun externalAnimatorCancellationDoesNotCompleteItsAction() {
        start()
        requireNotNull(motion.animator).cancel()
        assertFalse(motion.running())
        assertEquals(0, completions)
    }
    @Test fun closeAbortsTheAction() {
        start(); motion.close()
        assertEquals(0, completions)
        assertFalse(motion.running())
    }
    @Test fun disabledMotionIsImmediateAndCompletesOnce() {
        scale(0f); start()
        assertEquals(100f, value, 0f)
        assertEquals(1, completions)
        assertFalse(motion.running())
        motion.cancel(); motion.finish(); motion.close()
        assertEquals(1, completions)
    }
}
