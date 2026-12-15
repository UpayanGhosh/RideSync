package app.ridesync.navigation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecureFallbackTest {
    @Test fun requiresExplicitOptInAndActiveSecureLock() {
        for (enabled in listOf(false,true)) for (secure in listOf(false,true)) for (locked in listOf(false,true)) {
            val allowed=secureFallbackEligible(enabled,secure,locked)
            if (enabled && secure && locked) assertTrue(allowed) else assertFalse(allowed)
        }
    }
}
