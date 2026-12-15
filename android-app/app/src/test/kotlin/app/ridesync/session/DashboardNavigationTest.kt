package app.ridesync.session

import org.junit.Assert.assertEquals
import org.junit.Test

class DashboardNavigationTest {
    @Test fun convertsMetersToTenthsOfKilometers() {
        assertEquals(70, metersToDashboardTenths(7000))
        assertEquals(1, metersToDashboardTenths(50))
        assertEquals(0, metersToDashboardTenths(-1))
        assertEquals(65535, metersToDashboardTenths(Int.MAX_VALUE))
    }
    @Test fun convertsTurnDistanceToMeters() {
        assertEquals(1250, turnDistanceMeters("1.25 km"))
        assertEquals(300, turnDistanceMeters("300 m"))
        assertEquals(null, turnDistanceMeters("unknown"))
    }
    @Test fun normalizesEta() {
        assertEquals("0735", dashboardEta("7:35"))
        assertEquals("0000", dashboardEta(""))
        assertEquals("0000", dashboardEta("invalid"))
    }
}
