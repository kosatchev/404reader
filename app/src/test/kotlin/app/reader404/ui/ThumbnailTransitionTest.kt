package app.reader404.ui

import android.graphics.RectF
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ThumbnailTransitionTest {
    @Test fun interpolatesSizeAndPositionWithoutChangingTheSelectedPage() {
        val from = RectF(0f, 100f, 400f, 700f)
        val to = RectF(220f, 12f, 320f, 162f)
        val motion = ThumbnailTransition(17, from, to)
        assertEquals(from, motion.rect())
        motion.progress = .5f
        assertEquals(RectF(110f, 56f, 360f, 431f), motion.rect())
        motion.progress = 1f
        assertEquals(to, motion.rect())
        assertEquals(17, motion.page)
        assertEquals(RectF(0f, 100f, 400f, 700f), from)
        assertEquals(RectF(220f, 12f, 320f, 162f), to)
    }

    @Test fun handoffKeepsTheDisplayedRectangleAndOpacityWhenTheGridIsCorrected() {
        val motion = ThumbnailTransition(17, RectF(0f, 100f, 400f, 700f), RectF(220f, 12f, 320f, 162f))
        motion.progress = .4f
        val held = motion.rect()
        val opacity = motion.backgroundAlpha
        val actual = RectF(215f, 15f, 315f, 165f)
        motion.retarget(actual)
        assertEquals(held.left, motion.rect().left, .0001f)
        assertEquals(held.top, motion.rect().top, .0001f)
        assertEquals(held.right, motion.rect().right, .0001f)
        assertEquals(held.bottom, motion.rect().bottom, .0001f)
        assertEquals(opacity, motion.backgroundAlpha)
        assertEquals(.4f, motion.progress, 0f)
        motion.progress = .5f
        assertEquals(127, motion.backgroundAlpha)
        motion.progress = 1f
        assertEquals(0, motion.backgroundAlpha)
        assertEquals(actual, motion.rect())
    }

    @Test fun cancelledEntryReturnsFromTheHeldFrameAndRevealedBackground() {
        val original = RectF(0f, 100f, 400f, 700f)
        val motion = ThumbnailTransition(17, original, RectF(220f, 12f, 320f, 162f))
        motion.progress = .2f
        val visible = motion.rect()
        val alpha = motion.backgroundAlpha
        motion.returning = true
        assertEquals(visible, motion.rect())
        assertEquals(alpha, motion.backgroundAlpha)
        motion.progress = .1f
        assertTrue(motion.backgroundAlpha > alpha)
        motion.progress = 0f
        assertEquals(255, motion.backgroundAlpha)
        assertEquals(original, motion.rect())
    }
}
