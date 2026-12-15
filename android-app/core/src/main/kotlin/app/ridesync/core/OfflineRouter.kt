package app.ridesync.core

import btools.router.OsmNodeNamed
import btools.router.RideSyncHints
import btools.router.RoutingContext
import btools.router.RoutingEngine
import btools.mapaccess.MatchedWaypoint
import java.io.File
import kotlin.math.roundToInt

data class RoutePoint(val latitude: Double,val longitude: Double) {
    init { require(latitude.isFinite() && latitude in -90.0..90.0);require(longitude.isFinite() && longitude in -180.0..180.0) }
}
data class RouteManeuver(val nodeIndex: Int,val command: Int,val exitNumber: Int,val instruction: String? = null)
data class OfflineRoute(val points: List<RoutePoint>,val maneuvers: List<RouteManeuver>,val stops: List<RoutePoint>) {
    init {
        require(points.size>=2 && stops.size>=2)
        require(maneuvers.all { it.nodeIndex in points.indices })
    }
}

/** Blocking local routing; callers use a worker and cancel() when their owner stops. */
class OfflineRouter(private val segments: File,private val profile: File,private val timeoutMs: Long = 60_000) {
    @Volatile private var engine: RoutingEngine?=null
    @Volatile private var cancelled=false
    fun cancel() { cancelled=true;engine?.terminate() }

    @Synchronized fun route(stops: List<RoutePoint>): OfflineRoute {
        require(stops.size in 2..11) { "A route needs an origin, destination and at most nine intermediate stops" }
        require(timeoutMs>0) { "Routing deadline must be positive" }
        check(!cancelled) { "Routing cancelled" }
        require(segments.isDirectory && segments.listFiles()?.any { it.isFile && it.extension=="rd5" }==true) { "Import regional BRouter .rd5 routing data first" }
        require(profile.isFile && File(profile.parentFile,"lookups.dat").isFile) { "Offline routing profile is missing" }
        val nodes=stops.mapIndexed { index,point -> OsmNodeNamed().apply {
            name="stop$index"
            wpttype=MatchedWaypoint.WAYPOINT_TYPE_MEETING
            ilon=((point.longitude+180.0)*1_000_000).roundToInt()
            ilat=((point.latitude+90.0)*1_000_000).roundToInt()
        } }
        val context=RoutingContext().apply { localFunction=profile.absolutePath;memoryclass=128;turnInstructionMode=4 }
        val worker=RoutingEngine(null,null,segments,nodes,context)
        worker.quite=true
        engine=worker
        try {
            if(cancelled) worker.terminate()
            check(!cancelled) { "Routing cancelled" }
            worker.doRun(timeoutMs)
            check(!cancelled) { "Routing cancelled" }
            // Engine errors can contain coordinates/paths; keep them out of UI/diagnostic strings.
            check(worker.errorMessage==null) { "No offline route available. Check region coverage and road access." }
            val track=worker.foundTrack ?: error("Offline routing returned no route")
            check(RideSyncHints.maxSnapMeters(track)<=75.0) { "A stop is more than 75 m from a routable road. Check the destination or choose an accessible approach point." }
            val points=track.nodes.map { RoutePoint(it.iLat/1_000_000.0-90.0,it.iLon/1_000_000.0-180.0) }
            val maneuvers=RideSyncHints.from(track).map { RouteManeuver(it.nodeIndex(),it.command(),it.exitNumber()) }
            return OfflineRoute(points,maneuvers,stops.toList())
        } finally { worker.terminate();engine=null }
    }
}
