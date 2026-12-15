package app.ridesync.navigation

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CircularOverlayTest {
    @Test fun cropIsInsideMapsBufferAndCentersArrow() {
        val crop = CircularOverlay.crop
        assertEquals(520, crop.width())
        assertEquals(297, crop.height())
        assertTrue(crop.left >= 0 && crop.top >= 0 && crop.right <= 1600 && crop.bottom <= 760)
        assertEquals(1156, crop.centerX())
    }
    @Test fun truncatedTextUsesEllipsis() {
        assertEquals("Mai\u2026", CircularOverlay.truncate("Main Street", 4))
        assertEquals("Main", CircularOverlay.truncate("Main", 4))
    }
    @Test fun chordClampsOutsideCircle() {
        assertEquals(0f, CircularOverlay.halfChord(-1f), 0.001f)
        assertEquals(263f, CircularOverlay.halfChord(263f), 0.001f)
        assertEquals(0f, CircularOverlay.halfChord(526f), 0.001f)
    }
}
