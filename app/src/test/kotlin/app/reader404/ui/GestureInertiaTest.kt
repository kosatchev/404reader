package app.reader404.ui

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class GestureInertiaTest {
    @Test fun brakingCanCompleteAThirdWidthStrokeButNotASlowOrReversedOne() {
        assertTrue(GestureInertia.project(1f / 3, 2.5f, 1f, 15f, .35f) > .5f)
        assertEquals(1f / 3, GestureInertia.project(1f / 3, .5f, 1f, 15f, .35f), 0f)
        assertTrue(GestureInertia.project(.6f, -3f, 1f, 15f, .35f) < .5f)
        assertEquals(.68f, GestureInertia.project(.33f, 100f, 1f, 15f, .35f), .0001f)
        assertTrue(GestureInertia.pinch(.23f, 1f) > .28f)
        assertTrue(GestureInertia.pinch(.32f, -1f) < .28f)
        assertEquals(.03f, GestureInertia.pinch(.03f, 100f), 0f)
    }

    @Test fun releaseVelocityForgetsAPauseAndThePreviousDirectionAndIsRecycled() {
        val velocity = GestureVelocity()
        try {
            velocity.start(100)
            velocity.sample(120, .08f)
            velocity.sample(140, .16f)
            velocity.sample(160, .24f)
            assertTrue(velocity.velocity(170) > 1f)
            velocity.sample(180, .20f)
            velocity.sample(200, .16f)
            assertTrue(velocity.velocity(210) < 0f)
            assertEquals(0f, velocity.velocity(400), 0f)
            velocity.clear()
            assertEquals(0f, velocity.velocity(410), 0f)
        } finally { velocity.clear() }
    }

    @Test fun aStationaryReleaseSlowsTheLastStrokeWithoutInventingAReverseFling() {
        val velocity = GestureVelocity()
        try {
            velocity.start(100)
            velocity.sample(120, .7f)
            velocity.sample(140, .7f)
            val released = velocity.velocity(140)
            assertTrue(released > 0f)
            velocity.sample(180, .7f)
            val held = velocity.velocity(180)
            assertTrue(held >= 0f && held < released)
            assertEquals(0f, velocity.velocity(240), 0f)
        } finally { velocity.clear() }
    }
}
