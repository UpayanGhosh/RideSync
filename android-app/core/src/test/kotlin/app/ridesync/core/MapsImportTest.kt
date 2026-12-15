package app.ridesync.core

import org.junit.Assert.*
import org.junit.Test

class MapsImportTest {
    @Test fun directionsAndWaypoints() {
        val r=MapsImport.parse("Ride here https://www.google.com/maps/dir/?api=1&destination=27.04%2C88.26&waypoints=25%2C87%7C26%2C88") as ImportResult.Ready
        assertEquals(27.04,r.route.destination.latitude!!,0.00001);assertEquals(2,r.route.waypoints.size)
    }
    @Test fun placesAndGeo() {
        assertTrue(MapsImport.parse("https://maps.app.goo.gl/abcdef") is ImportResult.Expand)
        val r=MapsImport.parse("geo:0,0?q=22.5,88.3(Stop)") as ImportResult.Ready
        assertEquals(22.5,r.route.destination.latitude!!,0.00001)
        assertEquals("Darjeeling",(MapsImport.parse("https://www.google.com/maps/search/?api=1&query=Darjeeling") as ImportResult.Ready).route.destination.query)
    }
    @Test fun rejectsSpoofedOrUnsupportedLinks() {
        listOf("https://google.com.evil/maps?q=1,2", "https://www.google.com:444/maps?q=1,2", "https://evil@google.com/maps?q=1,2", "https://goo.gl/other", "https://google.com/maps?q=91,1", "https://google.com/maps/@22,88,10z").forEach {
            assertTrue(it,MapsImport.parse(it) is ImportResult.Unsupported)
        }
    }
    @Test fun pathDirectionsPreserveIntermediateStops() {
        val r=MapsImport.parse("https://www.google.com/maps/dir/Kolkata/Siliguri/Darjeeling/@25,88,8z") as ImportResult.Ready
        assertEquals("Darjeeling",r.route.destination.query);assertEquals("Siliguri",r.route.waypoints.single().query)
    }
    @Test fun commonPlaceLinkUsesPlaceCoordinatesNotViewport() {
        val r=MapsImport.parse("https://www.google.com/maps/place/Darjeeling/@27.0,88.0,12z/data=!4m6!3m5!1sabc!8m2!3d27.041!4d88.266!16sxyz") as ImportResult.Ready
        assertEquals(27.041,r.route.destination.latitude!!,0.000001)
        assertEquals(88.266,r.route.destination.longitude!!,0.000001)
        assertEquals("Darjeeling",r.route.destination.query)
        assertTrue(MapsImport.parse("https://google.com/maps/place/Test/data=!3d22!4d88!3d23!4d89") is ImportResult.Unsupported)
    }
}
