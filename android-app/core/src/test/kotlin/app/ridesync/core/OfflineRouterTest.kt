package app.ridesync.core

import app.ridesync.fixtures.OfflineRoutingFixture
import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class OfflineRouterTest {
    companion object {
        private val root=File("build/verification/offline-routing")
        private lateinit var segments: File
        private val profile get()=File(root,"profiles/motorcycle.brf")
        private val start=RoutePoint(50.000491,8.723037)
        private val end=RoutePoint(50.002899,8.712737)
        @BeforeClass @JvmStatic fun createRealRoadFixture() {
            segments=OfflineRoutingFixture.prepare(root)
            File("../app/src/main/assets/routing/motorcycle.brf").copyTo(profile,overwrite=true)
        }
    }

    @Test fun validatesCoordinatesAndStopCounts() {
        listOf(Double.NaN,91.0,-91.0).forEach { latitude -> assertThrows(IllegalArgumentException::class.java) { RoutePoint(latitude,0.0) } }
        val router=OfflineRouter(segments,profile)
        assertThrows(IllegalArgumentException::class.java) { router.route(listOf(start)) }
        assertThrows(IllegalArgumentException::class.java) { router.route(List(12) { start }) }
    }

    @Test fun calculatesRouteAndManeuversUsingLocalRoadData() {
        val result=OfflineRouter(segments,profile).route(listOf(start,end))
        assertTrue(result.points.size>2)
        assertTrue(distanceMeters(result.points.first(),start)<=75)
        assertTrue(distanceMeters(result.points.last(),end)<=75)
        assertTrue(result.maneuvers.isNotEmpty())
        assertTrue(result.maneuvers.all { it.nodeIndex in result.points.indices })
        assertEquals(listOf(start,end),result.stops)
    }

    @Test fun missingDataAndCancellationFailInsteadOfInventingARoute() {
        assertThrows(IllegalArgumentException::class.java) { OfflineRouter(File(root,"absent"),profile).route(listOf(start,end)) }
        val router=OfflineRouter(segments,profile)
        router.cancel()
        assertThrows(IllegalStateException::class.java) { router.route(listOf(start,end)) }
        val failure=assertThrows(IllegalStateException::class.java) { OfflineRouter(segments,profile).route(listOf(RoutePoint(22.5,88.3),RoutePoint(22.6,88.4))) }
        assertFalse(failure.message.orEmpty().contains("88.3"))
        assertFalse(failure.message.orEmpty().contains(root.absolutePath))
    }

    @Test fun stressRepeatedOfflineRoutesRemainDeterministic() {
        val expected=OfflineRouter(segments,profile).route(listOf(start,end))
        repeat(30) {
            val result=OfflineRouter(segments,profile).route(listOf(start,end))
            assertEquals(expected,result)
        }
        println("Offline routing stress: 30 repeated real-engine routes against generated local OSM data; no network API")
    }
}
