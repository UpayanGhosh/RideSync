package app.ridesync.core

import org.junit.Assert.*
import org.junit.Test

class RouteProgressTest {
    private val points=(0..100).map { RoutePoint(22.0,88.0+it*0.0001) }
    private fun tracker()=RouteTracker(OfflineRoute(points,listOf(RouteManeuver(50,5,0)),listOf(points.first(),points.last())))
    @Test fun tracksProgressAndPreservesEngineManeuver() {
        val t=tracker();val initial=t.update(NavigationFix(points[0],5.0,1000),1000)
        assertEquals(5,initial.maneuver!!.command)
        val moved=t.update(NavigationFix(points[10],5.0,5000),5000)
        assertTrue(moved.distanceRemaining<initial.distanceRemaining)
        assertEquals(FixState.CURRENT,moved.state)
        assertTrue(moved.distanceToTurn!!>0)
    }
    @Test fun rejectsStaleInaccurateAndImpossibleJumpsWithoutAdvancing() {
        val t=tracker();t.update(NavigationFix(points[0],5.0,1000),1000)
        assertEquals(FixState.STALE,t.update(NavigationFix(points[20],5.0,1000),12000).state)
        assertEquals(FixState.INACCURATE,t.update(NavigationFix(points[20],100.0,2000),2000).state)
        val jump=t.update(NavigationFix(points.last(),5.0,2000),2000)
        assertEquals(FixState.INACCURATE,jump.state);assertEquals(0.0,jump.alongMeters,0.001)
        assertEquals(FixState.STALE,t.current(12000).state)
    }
    @Test fun offRouteIsExplicitAndDoesNotInventProgress() {
        val t=tracker();t.update(NavigationFix(points.first(),5.0,1000),1000)
        val off=t.update(NavigationFix(RoutePoint(22.001,88.0),5.0,6000),6000)
        assertEquals(FixState.OFF_ROUTE,off.state);assertEquals(0.0,off.alongMeters,0.001)
    }
    @Test fun stressLongTrackKeepsProgressMonotonicAndMarksDestinationNearby() {
        val long=(0..3000).map { RoutePoint(22.0,88.0+it*0.00001) }
        val t=RouteTracker(OfflineRoute(long,emptyList(),listOf(long.first(),long.last())))
        var previous=0.0
        long.forEachIndexed { i,p ->
            val result=t.update(NavigationFix(p,5.0,1000+i*1000L),1000+i*1000L)
            assertTrue(result.alongMeters>=previous);previous=result.alongMeters
            assertTrue(result.distanceRemaining>=0)
        }
        assertEquals(FixState.NEAR_DESTINATION,t.current(3_001_000).state)
    }
    @Test fun distanceHandlesDatelineAndCoincidentPoints() {
        assertEquals(0.0,distanceMeters(points[0],points[0]),0.0001)
        assertTrue(distanceMeters(RoutePoint(0.0,179.999),RoutePoint(0.0,-179.999)) in 220.0..224.0)
    }
    @Test fun reachingTheRoadEndpointDoesNotClaimTheOriginalDestinationWasReached() {
        val target=RoutePoint(points.last().latitude+0.0005,points.last().longitude)
        val t=RouteTracker(OfflineRoute(points,emptyList(),listOf(points.first(),target)))
        points.forEachIndexed { i,p -> t.update(NavigationFix(p,5.0,1000+i*1000L),1000+i*1000L) }
        assertNotEquals(FixState.NEAR_DESTINATION,t.current(101_000).state)
        assertEquals(FixState.NEAR_DESTINATION,t.update(NavigationFix(target,5.0,106_000),106_000).state)
    }
}
