package app.ridesync.core

import org.junit.Assert.*
import org.junit.Test

class NotifDumpTest {
    @Test fun extractsOnlyMapsNavigationRecord() {
        val dump = """
          NotificationRecord(0x1: pkg=other.app user=0)
            category=navigation
            android.title=String(Wrong)
          NotificationRecord(0x2: pkg=com.google.android.apps.maps user=0)
            channel=1_foreground_navigation category=navigation
            android.title=String(400 m)
            android.text=String(Oak Street)
            android.subText=String(Arrive 14:25)
        """.trimIndent()
        val snapshot = NotifDump.navigation(dump)
        assertTrue(snapshot.active)
        assertEquals("400 m", snapshot.turnDist)
        assertEquals("Oak Street", snapshot.street)
        assertEquals("14:25", snapshot.arriveHHMM)
        assertFalse(NotifDump.navigation(dump.replace("category=navigation", "category=service").replace("1_foreground_navigation", "other")).active)
    }

    @Test fun ignoresGenericCallAndUnrelatedRecords() {
        val dump = """
          NotificationRecord(0x1: pkg=phone user=0)
            category=call
            android.title=String(Incoming call)
          NotificationRecord(0x2: pkg=phone user=0)
            category=call
            android.title=String(Example Caller)
        """.trimIndent()
        assertEquals("Example Caller", NotifDump.caller(dump))
        assertNull(NotifDump.caller(dump.replace("category=call", "category=message")))
    }

    @Test fun handlesEmptyAndRepeatedFixtures() {
        assertFalse(NotifDump.navigation("").active)
        repeat(1000) { assertNull(NotifDump.caller("NotificationRecord(0x1: pkg=x)\n category=call")) }
    }
    @Test fun extractsSummaryDistanceAndManeuverWithoutUsingTurnDistance() {
        val dump = """
          NotificationRecord(0x1: pkg=com.google.android.apps.maps user=0)
            category=navigation
            android.title=String(400 m)
            android.text=String(Turn right on Oak Street)
            android.subText=String(1.5 km · arrive 14:25)
        """.trimIndent()
        val nav = NotifDump.navigation(dump)
        assertEquals(1500, nav.remainingMeters)
        assertEquals("right", nav.maneuverKind)
        assertNull(NotifDump.navigation(dump.replace("1.5 km", "")).remainingMeters)
        assertEquals("uturn", NotifDump.navigation(dump.replace("Turn right", "Make a U-turn")).maneuverKind)
    }

    @Test fun callerCanBeInText() {
        val dump = """
          NotificationRecord(0x1: pkg=phone user=0)
            category=call
            android.title=String(Incoming call)
            android.text=String(Example Caller)
        """.trimIndent()
        assertEquals("Example Caller", NotifDump.caller(dump))
    }
    @Test fun parsesAndroid36MapsNotification() {
        val dump = """
            NotificationRecord(0x0cc64106: pkg=com.google.android.apps.maps user=UserHandle{0} id=1 tag=null importance=3 key=0|com.google.android.apps.maps|1|null|10158: Notification(channel=1_foreground_1 shortcut=null category=navigation))
                android.title=SpannableString (0 m)
                android.subText=String (16 min · 7.0 km · 11:10 PM ETA)
                android.text=SpannableString (toward Radha Nath Mullick Ln)
        """.trimIndent()
        val nav = NotifDump.navigation(dump)
        assertTrue(nav.active)
        assertEquals("toward Radha Nath Mullick Ln", nav.street)
        assertEquals("0 m", nav.turnDist)
        assertEquals("23:10", nav.arriveHHMM)
        assertEquals(7000, nav.remainingMeters)
    }
}
