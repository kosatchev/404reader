package app.reader404.reader

import org.junit.Assert.*
import org.junit.Test

class GesturePolicyTest {
    @Test fun slowAndFastPageTurnsHaveTheSamePhysicalDistanceOnPhoneAndTablet() {
        for (width in listOf(240f, 360f, 800f, 1200f)) {
            assertFalse(GesturePolicy.turnPage(95f, 0f, width))
            assertTrue(GesturePolicy.turnPage(96f, 0f, width))
            assertFalse(GesturePolicy.turnPage(31f, 4000f, width))
            assertTrue(GesturePolicy.turnPage(32f, 1200f, width))
            assertFalse(GesturePolicy.turnPage(64f, 0f, width))
            assertFalse(GesturePolicy.turnPage(64f, -1200f, width))
            assertTrue(GesturePolicy.turnPage(-64f, -1200f, width))
        }
        assertFalse(GesturePolicy.turnPage(39f, 0f, 100f))
        assertTrue(GesturePolicy.turnPage(40f, 0f, 100f))
    }

    @Test fun brightnessUsesTwentyFourDpPerTenPointsWithoutMomentum() {
        assertEquals(60, GesturePolicy.brightness(50, -24f))
        assertEquals(40, GesturePolicy.brightness(50, 24f))
        assertEquals(100, GesturePolicy.brightness(50, -240f))
        assertEquals(1, GesturePolicy.brightness(50, 240f))
    }
}
