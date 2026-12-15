package app.ridesync.navigation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import app.ridesync.BuildConfig
import app.ridesync.core.OfflineRoute
import app.ridesync.core.RouteManeuver
import app.ridesync.core.RoutePoint
import app.ridesync.core.distanceMeters
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Cache
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val MAP_ZOOM = 16
internal data class MapTile(val x: Int, val y: Int, val zoom: Int = MAP_ZOOM)

internal class OnlineMaps(
    private val http: OkHttpClient,
    private val routeUrl: HttpUrl,
    private val tilesUrl: HttpUrl
) {
    private val routingLock = Mutex()
    private var nextRouteTime = 0L

    suspend fun route(
        stops: List<RoutePoint>,
        confirmApproach: (suspend (RoutePoint, Double) -> Boolean)? = null
    ): OfflineRoute {
        val route = requestRoute(stops, confirmApproach != null)
        val endpoint = route.points.last()
        val gap = distanceMeters(endpoint, stops.last())
        if (gap <= 75) return route
        require(confirmApproach != null && confirmApproach(endpoint, gap)) {
            "Navigation cancelled. Choose a road entrance or another destination."
        }
        return route.copy(stops = stops.dropLast(1) + endpoint)
    }

    private suspend fun requestRoute(stops: List<RoutePoint>, reviewApproach: Boolean): OfflineRoute = routingLock.withLock {
        require(stops.size in 2..11) { "A route needs an origin, destination and at most nine stops" }
        delay((nextRouteTime - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        nextRouteTime = SystemClock.elapsedRealtime() + 2_000
        val locations = JSONArray(stops.map { point ->
            JSONObject().put("lat", point.latitude).put("lon", point.longitude).put("type", "break")
        })
        val body = JSONObject().put("locations", locations).put("costing", "motorcycle")
            .put("shape_format", "polyline6").toString().toRequestBody("application/json".toMediaType())
        val request = request(routeUrl).header("X-Client-Id", "app.ridesync.prototype").post(body).build()
        fetch(request, 8 * 1024 * 1024) { decodeRoute(it.decodeToString(), stops, reviewApproach) }
    }

    suspend fun tile(tile: MapTile): Bitmap {
        val url = tilesUrl.newBuilder().addPathSegments("${tile.zoom}/${tile.x}/${tile.y}.png").build()
        return fetch(request(url).build(), 256 * 1024) { data ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            if (bounds.outWidth != 256 || bounds.outHeight != 256) throw IOException("Invalid map tile size")
            BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw IOException("Invalid map tile")
        }
    }

    private fun request(url: HttpUrl) = Request.Builder().url(url)
        .header("User-Agent", "RideSync/${BuildConfig.VERSION_NAME} (app.ridesync.prototype; Android)")

    private suspend fun <T> fetch(request: Request, limit: Int, decode: (ByteArray) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (!it.isSuccessful) throw IOException("Map service HTTP ${it.code}")
                            val source = it.body.source()
                            if (source.request(limit + 1L)) throw IOException("Map service response exceeds limit")
                            decode(source.readByteArray())
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }

    companion object {
        fun create(context: Context): OnlineMaps {
            val http = OkHttpClient.Builder()
                .cache(Cache(File(context.cacheDir, "online-map-tiles"), 32L * 1024 * 1024))
                .followRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(15, TimeUnit.SECONDS).build()
            return OnlineMaps(http, BuildConfig.ROUTE_URL.toHttpUrl(), "https://tile.openstreetmap.org/".toHttpUrl())
        }
    }
}

internal fun decodeRoute(response: String, stops: List<RoutePoint>, reviewApproach: Boolean = false): OfflineRoute {
    val trip = JSONObject(response).getJSONObject("trip")
    require(trip.getInt("status") == 0) { "Routing service could not calculate a route" }
    val legs = trip.getJSONArray("legs")
    require(legs.length() == stops.size - 1) { "Routing service omitted a route stop" }
    val points = mutableListOf<RoutePoint>()
    val maneuvers = mutableListOf<RouteManeuver>()
    for (index in 0 until legs.length()) {
        val leg = legs.getJSONObject(index)
        val shape = decodeShape(leg.getString("shape"))
        require(shape.size >= 2 && points.size + shape.size <= 100_000) { "Routing service returned an invalid route size" }
        require(distanceMeters(shape.first(), stops[index]) <= 75) {
            if (index == 0) "GPS position is over 75 m from the route. Try again near a road."
            else "Waypoint $index is over 75 m from the route. Choose a road entrance."
        }
        val finalStop = index == legs.length() - 1
        val limit = if (finalStop && reviewApproach) 500 else 75
        require(distanceMeters(shape.last(), stops[index + 1]) <= limit) {
            if (finalStop) "Destination is over $limit m from the route. Share a pin at a road entrance."
            else "Waypoint ${index + 1} is over 75 m from the route. Choose a road entrance."
        }
        val offset = points.size
        points.addAll(shape)
        val steps = leg.getJSONArray("maneuvers")
        for (stepIndex in 0 until steps.length()) {
            val step = steps.getJSONObject(stepIndex)
            val node = step.getInt("begin_shape_index")
            require(node in shape.indices) { "Routing service returned an invalid maneuver" }
            val instruction = step.getString("instruction").replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").trim().take(160)
            if (instruction.isNotEmpty()) maneuvers += RouteManeuver(offset + node, 0, 0, instruction)
        }
    }
    return OfflineRoute(points, maneuvers.sortedBy { it.nodeIndex }, stops.toList())
}

private fun decodeShape(encoded: String): List<RoutePoint> {
    var cursor = 0
    fun delta(): Int {
        var value = 0L
        for (shift in 0..30 step 5) {
            require(cursor < encoded.length) { "Truncated route shape" }
            val part = encoded[cursor++].code - 63
            require(part in 0..63) { "Invalid route shape" }
            value = value or ((part and 31).toLong() shl shift)
            if (part < 32) {
                require(value <= 1_440_000_000L) { "Route coordinate delta is too large" }
                return ((value shr 1) xor -(value and 1)).toInt()
            }
        }
        error("Invalid route coordinate encoding")
    }
    var lat = 0
    var lon = 0
    return buildList {
        while (cursor < encoded.length) {
            require(size < 100_000) { "Route shape is too large" }
            lat = Math.addExact(lat, delta())
            lon = Math.addExact(lon, delta())
            add(RoutePoint(lat / 1_000_000.0, lon / 1_000_000.0))
        }
    }
}
