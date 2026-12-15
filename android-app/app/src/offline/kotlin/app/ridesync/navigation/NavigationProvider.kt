package app.ridesync.navigation

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.LifecycleOwner
import app.ridesync.RideSyncApp
import app.ridesync.core.*
import kotlinx.coroutines.*
import org.mapsforge.core.graphics.Style
import org.mapsforge.core.model.LatLong
import org.mapsforge.map.android.graphics.AndroidGraphicFactory
import org.mapsforge.map.android.view.MapView
import org.mapsforge.map.layer.cache.InMemoryTileCache
import org.mapsforge.map.layer.overlay.Circle
import org.mapsforge.map.layer.overlay.Polyline
import org.mapsforge.map.layer.renderer.TileRendererLayer
import org.mapsforge.map.reader.MapFile
import org.mapsforge.map.rendertheme.internal.MapsforgeThemes
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

internal data class PreparedNavigation(val route: OfflineRoute,val origin: NavigationFix,val map: File,val segments: File,val profile: File)

object NavigationProvider : NavigationBridge {
    override val available=true
    private var preparation: Job?=null
    private var routing: OfflineRouter?=null
    private var prepared: PreparedNavigation?=null

    override fun prepare(activity: Activity,route: ImportedRoute,ready: (Boolean,String)->Unit) {
        preparation?.cancel();routing?.cancel();prepared=null
        preparation=(activity as LifecycleOwner).lifecycleScope.launch {
            var requestRouter: OfflineRouter?=null
            try {
                require(ContextCompat.checkSelfPermission(activity,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED) { "Precise location permission is required" }
                val files=withContext(Dispatchers.IO) {
                    val map=OfflineFiles.map(activity)
                    require(map.isFile) { "Import a regional Mapsforge .map file first" }
                    Triple(map,OfflineFiles.segments(activity),OfflineFiles.profile(activity))
                }
                val fix=withTimeout(25_000) { currentLocation(activity) }
                require(SystemClock.elapsedRealtime()-fix.elapsedMs in 0..10_000 && fix.accuracyMeters in 0.0..50.0) { "Wait for a fresh, accurate GPS fix and try again" }
                val plan=withContext(Dispatchers.IO) {
                    val map=MapFile(files.first)
                    val bounds=try { map.boundingBox() } finally { map.close() }
                    val points=listOf(fix.point)+(route.waypoints+route.destination).map { place -> resolvePlace(activity,place,bounds) }
                    require(points.all { bounds.contains(LatLong(it.latitude,it.longitude)) }) { "The imported map does not cover every route stop" }
                    points to bounds
                }
                val router=OfflineRouter(files.second,files.third).also { routing=it;requestRouter=it }
                val calculated=withContext(Dispatchers.IO) { router.route(plan.first) }
                require(calculated.points.all { plan.second.contains(LatLong(it.latitude,it.longitude)) }) { "The imported map does not cover the entire calculated route" }
                ensureActive()
                prepared=PreparedNavigation(calculated,fix,files.first,files.second,files.third)
                ready(true,"Offline route ready")
            } catch(e:TimeoutCancellationException) { ready(false,"No fresh GPS fix. Move to an open area and try again.") }
            catch(e:CancellationException) { throw e }
            catch(t:Throwable) {
                (activity.application as RideSyncApp).recorder.error("offline.prepare",t)
                ready(false,when(t) {
                    is IllegalArgumentException,is IllegalStateException -> t.message ?: "Could not prepare offline navigation"
                    else -> "Could not prepare offline navigation. Check map/routing data and GPS."
                })
            } finally { requestRouter?.cancel();if(routing===requestRouter) routing=null }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolvePlace(context: Context,place: Place,bounds: org.mapsforge.core.model.BoundingBox): RoutePoint {
        if(place.latitude!=null) return RoutePoint(place.latitude!!,place.longitude!!)
        require(!place.query.isNullOrBlank() && Geocoder.isPresent()) { "Share destination coordinates; this link needs an address lookup" }
        val matches=Geocoder(context).getFromLocationName(place.query!!,2,bounds.minLatitude,bounds.minLongitude,bounds.maxLatitude,bounds.maxLongitude).orEmpty()
        require(matches.size==1 && matches.single().hasLatitude() && matches.single().hasLongitude()) { "Destination lookup is unavailable or ambiguous. Share coordinates instead." }
        return RoutePoint(matches.single().latitude,matches.single().longitude)
    }

    private suspend fun currentLocation(context: Context): NavigationFix = suspendCancellableCoroutine { continuation ->
        if(ContextCompat.checkSelfPermission(context,Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED) throw SecurityException("Precise location permission is required")
        val signal=CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        val manager=context.getSystemService(LocationManager::class.java)
        require(manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) { "Enable GPS location and try again" }
        manager.getCurrentLocation(LocationManager.GPS_PROVIDER,signal,context.mainExecutor) { location ->
            if(continuation.isActive) {
                if(location==null) continuation.resumeWithException(IllegalStateException("No GPS fix available"))
                else runCatching { location.navigationFix() }.fold({ continuation.resume(it) },{ continuation.resumeWithException(it) })
            }
        }
    }

    override fun renderer(context: Context): FrameSource = OfflineScene(context,prepared ?: error("Prepare offline navigation first"))
    override fun stop() { preparation?.cancel();preparation=null;routing?.cancel();routing=null;prepared=null }
}

private fun Location.navigationFix()=NavigationFix(RoutePoint(latitude,longitude),accuracy.toDouble(),elapsedRealtimeNanos/1_000_000)

/** Canvas rendering from local vector files; no visible phone map or remote tile server. */
internal class OfflineScene(private val context: Context,private val prepared: PreparedNavigation): FrameSource {
    private val handler=Handler(Looper.getMainLooper())
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val locationManager=context.getSystemService(LocationManager::class.java)
    private val bitmap=Bitmap.createBitmap(526,300,Bitmap.Config.ARGB_8888)
    private val canvas=Canvas(bitmap)
    private val text=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=android.graphics.Color.WHITE;textSize=18f }
    private val panel=Paint().apply { color=0xee101418.toInt() }
    private var mapView: MapView?=null
    private var marker: Circle?=null
    private var line: Polyline?=null
    private var route=prepared.route
    private var tracker=RouteTracker(route)
    private var goodFix=prepared.origin
    private var issue=FixState.STALE
    private var closed=false
    private var callback: ((Bitmap)->Unit)?=null
    private var onFailure: ((Throwable)->Unit)?=null
    private var rerouting=false
    private var rerouteFailed=false
    private var lastReroute=0L
    private var offRouteFixes=0
    private var outsideMap=false
    private var bounds: org.mapsforge.core.model.BoundingBox?=null
    private var router: OfflineRouter?=null
    private val remainingStops=prepared.route.stops.drop(1).toMutableList()
    private val listener=LocationListener { location -> if(!closed) {
        runCatching { update(location.navigationFix()) }.onFailure {
            issue=FixState.INACCURATE
            (context.applicationContext as RideSyncApp).recorder.error("location.invalid",it)
        }
    } }
    private val tick=object:Runnable {
        override fun run() {
            if(closed) return
            try {
                canvas.drawColor(0xffe5e1d8.toInt())
                mapView?.draw(canvas)
                val progress=tracker.current(SystemClock.elapsedRealtime())
                val state=if(progress.state==FixState.STALE) FixState.STALE else issue
                val title=when {
                    state==FixState.STALE -> "GPS signal stale · position not current"
                    state==FixState.INACCURATE -> "GPS accuracy poor · waiting for fix"
                    outsideMap -> "Outside offline map coverage"
                    rerouting -> "Off route · recalculating locally…"
                    state==FixState.OFF_ROUTE -> if(rerouteFailed) "Off route · check routing coverage" else "Off route"
                    state==FixState.NEAR_DESTINATION -> "Destination nearby"
                    progress.distanceRemaining<30 && distanceMeters(goodFix.point,route.stops.last())>=30 -> "Route end · destination ${distanceMeters(goodFix.point,route.stops.last()).toInt()} m away"
                    else -> maneuverText(progress.maneuver)
                }
                canvas.drawRect(0f,0f,526f,52f,panel)
                text.textSize=18f;canvas.drawText(title,10f,23f,text)
                text.textSize=14f
                val remaining=if(progress.distanceRemaining<1000) "${progress.distanceRemaining.toInt()} m" else "%.1f km".format(java.util.Locale.US,progress.distanceRemaining/1000)
                val distance=progress.distanceToTurn?.let { "${it.toInt()} m to maneuver · " }.orEmpty()+"$remaining remaining"
                canvas.drawText(distance,10f,44f,text)
                canvas.drawRect(0f,280f,526f,300f,panel)
                text.textSize=12f;canvas.drawText("© OpenStreetMap contributors",8f,295f,text)
                callback?.invoke(bitmap)
            } catch(t:Throwable) { onFailure?.invoke(t);return }
            handler.postDelayed(this,250)
        }
    }

    override fun start(onFrame:(Bitmap)->Unit,onFailure:(Throwable)->Unit) {
        callback=onFrame;this.onFailure=onFailure
        try {
            if(ContextCompat.checkSelfPermission(context,Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED) throw SecurityException("Precise location permission is required")
            AndroidGraphicFactory.createInstance(context.applicationContext)
            val graphics=AndroidGraphicFactory.INSTANCE
            val view=MapView(context).also { mapView=it }
            view.setBuiltInZoomControls(false);view.mapScaleBar?.setVisible(false)
            view.model.displayModel.setUserScaleFactor(1f/org.mapsforge.map.model.DisplayModel.getDeviceScaleFactor())
            view.model.displayModel.setFixedTileSize(256)
            view.measure(View.MeasureSpec.makeMeasureSpec(526,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(300,View.MeasureSpec.EXACTLY))
            view.layout(0,0,526,300)
            view.setZoomLevel(17.toByte());view.setCenter(LatLong(goodFix.point.latitude,goodFix.point.longitude))
            val data=MapFile(prepared.map)
            bounds=data.boundingBox()
            val tiles=TileRendererLayer(InMemoryTileCache(64),data,view.model.mapViewPosition,graphics)
            tiles.setXmlRenderTheme(MapsforgeThemes.MOTORIDER)
            view.layerManager.layers.add(tiles)
            val stroke=graphics.createPaint().apply { setColor(0xff007cd9.toInt());setStrokeWidth(6f);setStyle(Style.STROKE) }
            line=Polyline(stroke,graphics).also { it.setPoints(route.points.map { p -> LatLong(p.latitude,p.longitude) });view.layerManager.layers.add(it) }
            val destination=route.stops.last()
            val destinationPaint=graphics.createPaint().apply { setColor(0xff13a95b.toInt());setStyle(Style.FILL) }
            view.layerManager.layers.add(Circle(LatLong(destination.latitude,destination.longitude),10f,destinationPaint,null))
            val fill=graphics.createPaint().apply { setColor(0xffe64444.toInt());setStyle(Style.FILL) }
            marker=Circle(LatLong(goodFix.point.latitude,goodFix.point.longitude),10f,fill,null).also { view.layerManager.layers.add(it) }
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER,1000,0f,listener,Looper.getMainLooper())
            issue=tracker.update(goodFix,SystemClock.elapsedRealtime()).state
            handler.post(tick)
        } catch(t:Throwable) { close();onFailure(t) }
    }

    private fun update(fix: NavigationFix) {
        val now=SystemClock.elapsedRealtime()
        val progress=tracker.update(fix,now);issue=progress.state
        if(issue==FixState.STALE || issue==FixState.INACCURATE) return
        goodFix=fix
        outsideMap=bounds?.contains(LatLong(fix.point.latitude,fix.point.longitude))==false
        val point=LatLong(fix.point.latitude,fix.point.longitude)
        mapView?.setCenter(point);marker?.setLatLong(point);marker?.requestRedraw()
        while(remainingStops.size>1 && distanceMeters(fix.point,remainingStops.first())<30) remainingStops.removeAt(0)
        offRouteFixes=if(issue==FixState.OFF_ROUTE) offRouteFixes+1 else 0
        if(offRouteFixes>=3 && !outsideMap && !rerouting && now-lastReroute>=30_000) {
            rerouting=true;lastReroute=now;offRouteFixes=0
            scope.launch {
                try {
                    val nextRouter=OfflineRouter(prepared.segments,prepared.profile).also { router=it }
                    val stops=listOf(fix.point)+remainingStops.toList()
                    val next=withContext(Dispatchers.IO) { nextRouter.route(stops) }
                    ensureActive()
                    require(next.points.all { bounds?.contains(LatLong(it.latitude,it.longitude))==true }) { "Reroute leaves offline map coverage" }
                    route=next;tracker=RouteTracker(next)
                    issue=tracker.update(goodFix,SystemClock.elapsedRealtime()).state
                    line?.setPoints(next.points.map { LatLong(it.latitude,it.longitude) });line?.requestRedraw()
                    rerouteFailed=false
                } catch(e:CancellationException) { throw e }
                catch(t:Throwable) { rerouteFailed=true;(context.applicationContext as RideSyncApp).recorder.error("offline.reroute",t) }
                finally { router?.cancel();router=null;rerouting=false }
            }
        }
    }

    override fun close() {
        closed=true;handler.removeCallbacks(tick);callback=null
        router?.cancel();scope.cancel()
        runCatching { locationManager.removeUpdates(listener) }
        runCatching { mapView?.destroyAll() };mapView=null
        if(!bitmap.isRecycled) bitmap.recycle()
    }

    private fun maneuverText(hint: RouteManeuver?): String = when(hint?.command) {
        2 -> "Turn left";3 -> "Slight left";4 -> "Sharp left";5 -> "Turn right";6 -> "Slight right";7 -> "Sharp right"
        8 -> "Keep left";9 -> "Keep right";10,11,15 -> "U-turn";13,14 -> "Roundabout · exit ${abs(hint.exitNumber)}"
        12 -> "Off route";16 -> "Off-road connector · verify access"
        17 -> "Exit left";18 -> "Exit right";100 -> "Destination ahead";else -> "Continue on route"
    }
}
