package app.ridesync

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import app.ridesync.core.MapsImport
import app.ridesync.core.ImportResult
import app.ridesync.core.RoutePoint
import app.ridesync.core.NavigationFix
import app.ridesync.navigation.firstUsableFix
import app.ridesync.navigation.AddressChoice
import app.ridesync.navigation.lookupChoices
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import app.ridesync.navigation.MapTile
import app.ridesync.navigation.OnlineMapFrame
import app.ridesync.navigation.OnlineMaps
import app.ridesync.navigation.decodeRoute
import app.ridesync.navigation.visibleTiles
import app.ridesync.navigation.roundCaptionWidth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Cache
import okhttp3.OkHttp
import okhttp3.OkHttpClient
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnlineNavigationTest {
    private val origin = RoutePoint(52.517, 13.38886)
    private val waypoint = RoutePoint(52.518, 13.392)
    private val destination = RoutePoint(52.5294, 13.3977)
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var maps: OnlineMaps

    @Before fun startFixture() {
        val app = RuntimeEnvironment.getApplication()
        OkHttp.initialize(app)
        server = MockWebServer().apply { start() }
        client = OkHttpClient.Builder().cache(Cache(app.cacheDir.resolve("tiles"), 2 * 1024L * 1024))
            .callTimeout(5, TimeUnit.SECONDS).build()
        maps = OnlineMaps(client, server.url("/route"), server.url("/"))
    }

    @After fun stopFixture() {
        client.cache?.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        server.close()
    }

    @Test fun ambiguousOrShortenedAddressesRequireReview() {
        val name = "Business, Street, Area, City, State, Country"
        val a = AddressChoice(destination, "a")
        val b = AddressChoice(waypoint, "b")
        assertEquals(true to listOf(a), lookupChoices(name) { listOf(a, a) })
        assertEquals(false to listOf(a,b), lookupChoices(name) { listOf(a,b) })
        repeat(1000) {
            val requests = mutableListOf<String>()
            val result = lookupChoices(name) { text ->
                requests.add(text)
                if (text.startsWith("Street")) listOf(b) else emptyList()
            }
            assertEquals(false to listOf(b), result)
            assertEquals(3, requests.size)
        }
        assertTrue(lookupChoices(name) { emptyList() }.second.isEmpty())
    }

    @Test fun waitsThroughPoorAndStaleReadingsThenStopsAtFirstGoodFix() = runBlocking {
        val good = NavigationFix(origin, 50.0, 10_000)
        var stopped = false
        val fixes = flow {
            try {
                repeat(1000) { emit(good.copy(accuracyMeters = 51.0)) }
                emit(good.copy(elapsedMs = 9_999))
                emit(good.copy(elapsedMs = 20_001))
                emit(good.copy(accuracyMeters = Double.NaN))
                emit(good)
                fail("Should have stopped collecting")
            } finally { stopped = true }
        }
        assertEquals(good, fixes.firstUsableFix { 20_000L })
        assertTrue(stopped)
    }

    @Test fun timeoutReleasesUnusableLocationStream() = runBlocking {
        var stopped = false
        val fixes = flow {
            try {
                emit(NavigationFix(origin, 105.0, 1L))
                kotlinx.coroutines.awaitCancellation()
            } finally { stopped = true }
        }
        assertNull(withTimeoutOrNull(100L) { fixes.firstUsableFix { 2L } })
        assertTrue(stopped)
    }

    @Test fun googleShareCoordinatesReachMotorcycleRouterWithoutRegionalFiles() = runBlocking {
        val share = MapsImport.parse("https://www.google.com/maps/dir/?api=1&destination=52.5294%2C13.3977&waypoints=52.518%2C13.392") as ImportResult.Ready
        val stops = listOf(origin) + (share.route.waypoints + share.route.destination).map {
            RoutePoint(requireNotNull(it.latitude), requireNotNull(it.longitude))
        }
        val legs = listOf(listOf(origin, waypoint), listOf(waypoint, destination))
        server.enqueue(MockResponse(body = response(legs)))
        val route = maps.route(stops)
        assertEquals(listOf(origin, waypoint, destination), route.stops)
        assertEquals(legs.flatten(), route.points)
        assertEquals(listOf(1, 3), route.maneuvers.map { it.nodeIndex })
        assertEquals("Turn right", route.maneuvers.last().instruction)
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals("app.ridesync.prototype", request.headers["X-Client-Id"])
        assertEquals("motorcycle", JSONObject(request.body!!.utf8()).getString("costing"))
    }

    @Test fun failedOnlineRouteDoesNotBecomeSuccessfulNavigation() = runBlocking {
        server.enqueue(MockResponse(code = 503))
        val failure = runCatching { maps.route(listOf(origin, destination)) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(1, server.requestCount)
    }

    @Test fun rejectsTruncatedShapeMissingStopAndWrongRoadEndpoint() {
        val stops = listOf(origin, destination)
        assertThrows(IllegalArgumentException::class.java) { decodeRoute(response(emptyList()), stops) }
        assertThrows(IllegalArgumentException::class.java) { decodeRoute(response(listOf(listOf(waypoint, destination))), stops) }
        val malformed = JSONObject(response(listOf(stops)))
        malformed.getJSONObject("trip").getJSONArray("legs").getJSONObject(0).put("shape", "_p~iF")
        assertThrows(IllegalArgumentException::class.java) { decodeRoute(malformed.toString(), stops) }
    }

    @Test fun approachReviewAcceptsRoadEndpointAndRejectionCancels() = runBlocking {
        val roadEnd = RoutePoint(52.5284, 13.3977)
        server.enqueue(MockResponse(body = response(listOf(listOf(origin, roadEnd)))))
        var reviewedGap = 0.0
        val accepted = maps.route(listOf(origin, destination)) { endpoint, gap ->
            assertEquals(roadEnd, endpoint)
            reviewedGap = gap
            true
        }
        assertEquals(roadEnd, accepted.stops.last())
        assertTrue(reviewedGap in 75.0..500.0)

        server.enqueue(MockResponse(body = response(listOf(listOf(origin, roadEnd)))))
        val failure = runCatching { maps.route(listOf(origin, destination)) { _, _ -> false } }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
    }

    @Test fun decodeReviewAllowsApproachUpTo500mButKeepsOriginAndWaypointsStrict() {
        val roadEnd = RoutePoint(52.5284, 13.3977)
        val payload = response(listOf(listOf(origin, roadEnd)))
        repeat(1_000) {
            assertThrows(IllegalArgumentException::class.java) { decodeRoute(payload, listOf(origin, destination)) }
            assertEquals(roadEnd, decodeRoute(payload, listOf(origin, destination), reviewApproach = true).points.last())
        }
        val farEnd = RoutePoint(52.5234, 13.3977)
        assertThrows(IllegalArgumentException::class.java) {
            decodeRoute(response(listOf(listOf(origin, farEnd))), listOf(origin, destination), reviewApproach = true)
        }
        val wrongOrigin = RoutePoint(origin.latitude + 0.001, origin.longitude)
        assertThrows(IllegalArgumentException::class.java) {
            decodeRoute(response(listOf(listOf(wrongOrigin, roadEnd))), listOf(origin, destination), reviewApproach = true)
        }
        val other = RoutePoint(52.520, 13.394)
        assertThrows(IllegalArgumentException::class.java) {
            decodeRoute(response(listOf(listOf(origin, other), listOf(other, roadEnd))), listOf(origin, waypoint, destination), true)
        }
    }

    @Test fun tileRequestsIdentifyAppAndUseHttpCache() = runBlocking {
        server.enqueue(tileResponse())
        repeat(2) {
            val bitmap = maps.tile(MapTile(100, 200))
            assertEquals(Color.BLUE, bitmap.getPixel(10, 10))
            bitmap.recycle()
        }
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/16/100/200.png", request.target)
        assertTrue(request.headers["User-Agent"]!!.startsWith("RideSync/"))
        assertEquals(1, server.requestCount)
    }

    @Test fun drawsRouteAndPositionBeforeTilesThenRendersVisibleTiles() {
        val nearby = RoutePoint(origin.latitude, origin.longitude + 0.002)
        val route = listOf(origin, nearby)
        val expected = visibleTiles(origin).map { "/16/${it.tile.x}/${it.tile.y}.png" }.toSet()
        expected.forEach { _ -> server.enqueue(tileResponse()) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val frame = OnlineMapFrame(maps, scope)
        val bitmap = Bitmap.createBitmap(526, 300, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        try {
            assertFalse(frame.draw(canvas, origin, route, nearby))
            assertEquals(0xff145fd7.toInt(), bitmap.getPixel(263, 150))
            val main = shadowOf(Looper.getMainLooper())
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
            var complete: Boolean
            do {
                Thread.sleep(10)
                main.idle()
                complete = frame.draw(canvas, origin, route, nearby)
            } while (!complete && System.nanoTime() < deadline)
            assertTrue(complete)
            assertEquals(Color.BLUE, bitmap.getPixel(70, 70))
            assertEquals(expected, List(expected.size) { server.takeRequest(1, TimeUnit.SECONDS)!!.target }.toSet())
            assertEquals(expected.size, server.requestCount)
        } finally {
            frame.close()
            scope.cancel()
            bitmap.recycle()
        }
    }

    @Test fun phoneZoomAndPortraitTilesAreIndependentOfTheDashboard() {
        val original = visibleTiles(origin)
        for (zoom in 13..18) {
            val tiles = visibleTiles(origin, 470, 768, zoom)
            assertTrue(tiles.size in 1..16)
            assertTrue(tiles.all { it.tile.zoom == zoom })
            assertTrue(tiles.minOf { it.top } <= 0 && tiles.maxOf { it.top } + 256 >= 767)
            assertTrue(tiles.minOf { it.left } <= 0 && tiles.maxOf { it.left } + 256 >= 469)
        }
        assertEquals(original, visibleTiles(origin, 526, 300, 16))
    }

    @Test fun allCaptionCornersFitInsideRoundDisplayWithInset() {
        for ((y,size) in listOf(74f to 16f, 96f to 13f, 246f to 12f)) {
            val half = roundCaptionWidth(y,size) / 2
            assertTrue(half >= 90f)
            for (edge in listOf(y-size-2, y+5)) {
                assertTrue(half*half + (edge-150)*(edge-150) <= 142f*142f + 0.01f)
            }
        }
    }

    @Test fun stressLocalRouteDecodeAndMovingViewportBounds() {
        val points = List(4_000) { i -> RoutePoint(i * 0.000001, 1.0) }
        val stops = listOf(points.first(), points.last())
        val payload = response(listOf(points))
        repeat(100) {
            val route = decodeRoute(payload, stops)
            assertEquals(points.size, route.points.size)
            assertEquals(points.last(), route.points.last())
        }
        repeat(30_000) { i ->
            val latitude = if (i % 2 == 0) 85.0 else -85.0
            val longitude = if (i % 2 == 0) 180.0 - i * 0.000001 else -180.0 + i * 0.000001
            val tiles = visibleTiles(RoutePoint(latitude, longitude))
            val zoom = 13 + i % 6
            val phone = visibleTiles(RoutePoint(latitude, longitude), 470, 768, zoom)
            assertTrue(phone.size in 1..16 && phone.all { it.tile.x in 0 until (1 shl zoom) })
            assertTrue(tiles.size in 1..12)
            assertTrue(tiles.all { it.tile.x in 0..65535 && it.tile.y in 0..65535 })
        }
        val borderTiles = visibleTiles(RoutePoint(0.0, 180.0)).map { it.tile.x }.toSet()
        assertTrue(0 in borderTiles && 65535 in borderTiles)
    }

    private fun response(legs: List<List<RoutePoint>>): String = JSONObject().put("trip", JSONObject().put("status", 0)
        .put("legs", JSONArray(legs.map { points -> JSONObject().put("shape", polyline(points))
            .put("maneuvers", JSONArray().put(JSONObject().put("begin_shape_index", points.lastIndex).put("instruction", "Turn right")))
        }))).toString()

    private fun tileResponse(): MockResponse {
        val png = java.io.ByteArrayOutputStream()
        Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
            compress(Bitmap.CompressFormat.PNG, 100, png)
            recycle()
        }
        return MockResponse.Builder().body(Buffer().write(png.toByteArray()))
            .addHeader("Cache-Control", "max-age=604800").build()
    }

    private fun polyline(points: List<RoutePoint>): String = buildString {
        var lastLat = 0
        var lastLon = 0
        fun write(delta: Int) {
            var value = (delta shl 1) xor (delta shr 31)
            while (value >= 32) {
                append(((value and 31 or 32) + 63).toChar())
                value = value ushr 5
            }
            append((value + 63).toChar())
        }
        for (point in points) {
            val lat = kotlin.math.round(point.latitude * 1_000_000).toInt()
            val lon = kotlin.math.round(point.longitude * 1_000_000).toInt()
            write(lat - lastLat)
            write(lon - lastLon)
            lastLat = lat
            lastLon = lon
        }
    }
}
