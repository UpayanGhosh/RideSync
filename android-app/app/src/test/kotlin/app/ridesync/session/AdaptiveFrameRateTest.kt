package app.ridesync.session

import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveFrameRateTest {
    @Test fun adaptsWithinBoundsAndHoldsWithoutSamples() {
        assertEquals(7, adaptiveFrameRate(6, 100, 92))
        assertEquals(6, adaptiveFrameRate(6, 100, 75))
        assertEquals(4, adaptiveFrameRate(6, 100, 74))
        assertEquals(4, adaptiveFrameRate(4, 100, 0))
        assertEquals(12, adaptiveFrameRate(12, 100, 100))
        assertEquals(6, adaptiveFrameRate(6, 0, 0))
    }
}
