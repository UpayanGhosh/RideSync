package app.ridesync.core

import kotlin.math.*

data class NavigationFix(val point: RoutePoint,val accuracyMeters: Double,val elapsedMs: Long)
enum class FixState { CURRENT, STALE, INACCURATE, OFF_ROUTE, NEAR_DESTINATION }
data class RouteProgress(val state: FixState,val distanceRemaining: Double,val distanceToTurn: Double?,val maneuver: RouteManeuver?,val alongMeters: Double)

fun distanceMeters(a: RoutePoint,b: RoutePoint): Double {
    val lat1=Math.toRadians(a.latitude);val lat2=Math.toRadians(b.latitude)
    val h=sin((lat2-lat1)/2).pow(2)+cos(lat1)*cos(lat2)*sin(Math.toRadians(b.longitude-a.longitude)/2).pow(2)
    return 6_371_000*2*atan2(sqrt(h.coerceIn(0.0,1.0)),sqrt((1-h).coerceIn(0.0,1.0)))
}

/** Progress estimation never replaces the actual GPS point used to draw the position marker. */
class RouteTracker(private val route: OfflineRoute) {
    private val cumulative=DoubleArray(route.points.size).also { values ->
        for(i in 1 until values.size) values[i]=values[i-1]+distanceMeters(route.points[i-1],route.points[i])
    }
    private var along=0.0
    private var lastFix: NavigationFix?=null
    private var lastState=FixState.CURRENT
    val totalMeters get()=cumulative.last()

    fun update(fix: NavigationFix,nowMs: Long): RouteProgress {
        if(fix.elapsedMs<0 || nowMs-fix.elapsedMs !in 0..10_000 || lastFix?.let { fix.elapsedMs<it.elapsedMs }==true) return result(FixState.STALE)
        if(!fix.accuracyMeters.isFinite() || fix.accuracyMeters !in 0.0..50.0) return result(FixState.INACCURATE)
        val previous=lastFix
        val elapsed=previous?.let { (fix.elapsedMs-it.elapsedMs).coerceAtLeast(1)/1000.0 }
        if(previous!=null && distanceMeters(previous.point,fix.point)>85.0*elapsed!!+previous.accuracyMeters+fix.accuracyMeters+30) return result(FixState.INACCURATE)
        var closest=Double.POSITIVE_INFINITY
        var position=along
        val window=if(previous==null) 500.0 else max(250.0,85.0*elapsed!!+fix.accuracyMeters*2)
        for(i in 0 until route.points.lastIndex) {
            if(cumulative[i+1]<along-100 || cumulative[i]>along+window) continue
            val a=route.points[i];val b=route.points[i+1]
            val scale=cos(Math.toRadians(fix.point.latitude)).coerceAtLeast(0.00001)
            fun x(p: RoutePoint): Double {
                val delta=((p.longitude-fix.point.longitude+540)%360)-180
                return Math.toRadians(delta)*6_371_000*scale
            }
            fun y(p: RoutePoint)=Math.toRadians(p.latitude-fix.point.latitude)*6_371_000
            val ax=x(a);val ay=y(a);val bx=x(b);val by=y(b)
            val dx=bx-ax;val dy=by-ay
            val t=if(dx*dx+dy*dy<0.000001) 0.0 else ((-ax*dx-ay*dy)/(dx*dx+dy*dy)).coerceIn(0.0,1.0)
            val distance=hypot(ax+t*dx,ay+t*dy)
            val candidate=cumulative[i]+(cumulative[i+1]-cumulative[i])*t
            if(distance<closest-0.01 || abs(distance-closest)<=0.01 && abs(candidate-along)<abs(position-along)) { closest=distance;position=candidate }
        }
        lastFix=fix
        lastState=if(totalMeters-position<30 && distanceMeters(fix.point,route.stops.last())<30 && fix.accuracyMeters<=25) {
            along=max(along,position)
            FixState.NEAR_DESTINATION
        } else if(closest>max(40.0,fix.accuracyMeters*2)) FixState.OFF_ROUTE else {
            along=max(along,position)
            FixState.CURRENT
        }
        return result(lastState)
    }

    fun current(nowMs: Long): RouteProgress = result(if(lastFix==null || nowMs-lastFix!!.elapsedMs>10_000) FixState.STALE else lastState)

    private fun result(state: FixState): RouteProgress {
        val next=route.maneuvers.firstOrNull { cumulative[it.nodeIndex]>along+8 }
        return RouteProgress(state,(totalMeters-along).coerceAtLeast(0.0),next?.let { (cumulative[it.nodeIndex]-along).coerceAtLeast(0.0) },next,along)
    }
}
