package app.reader404.ui

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class GestureVelocityTest {
    @Test fun releaseVelocityForgetsAPauseAndThePreviousDirectionAndIsRecycled() {
        val velocity = GestureVelocity()
        try {
            velocity.start(100)
            velocity.sample(120, 16f)
            velocity.sample(140, 32f)
            velocity.sample(160, 48f)
            assertTrue(velocity.velocity(170) > 400f)
            velocity.sample(180, 40f)
            velocity.sample(200, 32f)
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
