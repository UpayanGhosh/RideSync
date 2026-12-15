package app.ridesync.navigation

import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.text.TextPaint
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.ridesync.RideSyncApp
import app.ridesync.core.FixState
import app.ridesync.core.ImportedRoute
import app.ridesync.core.NavigationFix
import app.ridesync.core.OutputTarget
import app.ridesync.core.SessionPhase
import app.ridesync.core.OfflineRoute
import app.ridesync.core.Place
import app.ridesync.core.RoutePoint
import app.ridesync.core.RouteTracker
import app.ridesync.core.distanceMeters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first

internal suspend fun Flow<NavigationFix>.firstUsableFix(now: () -> Long): NavigationFix =
    first { now() - it.elapsedMs in 0..10_000 && it.accuracyMeters in 0.0..50.0 }

internal fun addressQueries(query: String): List<String> {
    val parts = query.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.size < 4) return listOf(query)
    return listOf(query, (parts.take(1) + parts.takeLast(3)).joinToString(", "),
        parts.drop(1).joinToString(", ")).distinct()
}

internal data class AddressChoice(val point: RoutePoint, val label: String)

internal fun lookupChoices(query: String, search: (String) -> List<AddressChoice>): Pair<Boolean,List<AddressChoice>> {
    for (candidate in addressQueries(query)) {
        val matches = search(candidate).distinctBy { it.point }
        if (matches.isNotEmpty()) return (candidate == query && matches.size == 1) to matches
    }
    return false to emptyList()
}

private data class PreparedNavigation(val route: OfflineRoute, val origin: NavigationFix)

object NavigationProvider : NavigationBridge {
    private val guidance = MutableStateFlow<PhoneGuidance?>(null)

    @androidx.compose.runtime.Composable
    override fun LiveMap(onStop: () -> Unit, onDiagnostics: () -> Unit) {
        PhoneNavigation(guidance, onStop, onDiagnostics)
    }
    override val available = true
    private var preparation: Job? = null
    private var prepared: PreparedNavigation? = null
    private var maps: OnlineMaps? = null

    override fun prepare(activity: Activity, route: ImportedRoute, ready: (Boolean, String) -> Unit) {
        stop()
        preparation = (activity as LifecycleOwner).lifecycleScope.launch {
            val log = (activity.application as RideSyncApp).recorder
            var stage = "gps"
            try {
                log.event("online.gps_requested")
                val position = async { runCatching {
                    kotlinx.coroutines.withTimeoutOrNull(25_000) {
                        locationUpdates(activity).firstUsableFix(SystemClock::elapsedRealtime)
                    }
                } }
                stage = "geocode"
                log.event("online.resolving_stops", mapOf("count" to route.waypoints.size + 1))
                val destinations = try {
                    (route.waypoints + route.destination).map { resolvePlace(activity, it) }
                } catch (e: Exception) {
                    position.cancel()
                    throw e
                }
                stage = "gps"
                val initial = position.await().getOrThrow()
                val fix = if (initial != null && SystemClock.elapsedRealtime() - initial.elapsedMs > 10_000) {
                    withTimeout(25_000) { locationUpdates(activity).firstUsableFix(SystemClock::elapsedRealtime) }
                } else initial
                if (fix == null) {
                    log.event("online.gps_timeout")
                    ready(false, "No accurate GPS position yet. Move near a window or outdoors and try again.")
                    return@launch
                }
                val stops = listOf(fix.point) + destinations
                stage = "route"
                log.event("online.route_requested")
                val services = maps ?: OnlineMaps.create(activity.applicationContext).also { maps = it }
                val calculated = services.route(stops) { endpoint, gap ->
                    log.event("online.approach_offered")
                    confirmApproach(activity, endpoint, gap).also {
                        log.event("online.approach_reviewed", mapOf("granted" to it))
                    }
                }
                ensureActive()
                log.event("online.route_ready", mapOf("count" to calculated.maneuvers.size))
                prepared = PreparedNavigation(calculated, fix)
                ready(true, "Route ready")
            } catch (_: TimeoutCancellationException) {
                log.event("online.gps_timeout")
                ready(false, "No recent location within 50 m accuracy after 25 seconds. Move near a window or outdoors and try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("online.prepare.$stage", e)
                ready(false, if (e is IllegalArgumentException || e is IllegalStateException) {
                    e.message ?: "Could not prepare navigation"
                } else "Route unavailable. Check mobile internet and try again.")
            }
        }
    }

    private suspend fun confirmApproach(activity: Activity, endpoint: RoutePoint, gap: Double): Boolean =
        suspendCancellableCoroutine { continuation ->
            val coordinates = String.format(Locale.US, "%.6f, %.6f", endpoint.latitude, endpoint.longitude)
            val dialog = AlertDialog.Builder(activity)
                .setTitle("Stop at the road instead?")
                .setMessage("The motorcycle route ends ${kotlin.math.ceil(gap).toInt()} m in a straight line from your pin, at $coordinates. This may not be an entrance. Check access before riding.")
                .setPositiveButton("Use road endpoint") { _, _ -> continuation.resume(true) }
                .setNegativeButton("Cancel") { _, _ -> continuation.resume(false) }
                .setOnCancelListener { continuation.resume(false) }
                .show()
            continuation.invokeOnCancellation { activity.runOnUiThread { dialog.dismiss() } }
        }

    @Suppress("DEPRECATION")
    private suspend fun resolvePlace(context: Activity, place: Place): RoutePoint {
        place.latitude?.let { return RoutePoint(it, requireNotNull(place.longitude)) }
        require(!place.query.isNullOrBlank() && Geocoder.isPresent()) { "Share a destination with coordinates" }
        val query = requireNotNull(place.query)
        val log = (context.application as RideSyncApp).recorder
        val (exact, matches) = withContext(Dispatchers.IO) {
            val geocoder = Geocoder(context)
            lookupChoices(query) { text ->
                ensureActive()
                val choices = geocoder.getFromLocationName(text, 5).orEmpty()
                    .filter { it.hasLatitude() && it.hasLongitude() }
                    .map { address ->
                        val coordinates = String.format(Locale.US, "%.6f, %.6f", address.latitude, address.longitude)
                        AddressChoice(RoutePoint(address.latitude, address.longitude),
                            listOfNotNull(address.getAddressLine(0), coordinates).joinToString("\n"))
                    }
                log.event("online.address_matches", mapOf("count" to choices.size))
                choices
            }
        }
        require(matches.isNotEmpty()) { "Couldn’t locate this address. In Maps, press and hold the entrance to drop a pin, then share that pin." }
        if (exact) return matches.single().point
        return suspendCancellableCoroutine { continuation ->
            val dialog = AlertDialog.Builder(context)
                .setTitle("Choose a match for ${query.substringBefore(',').take(60)}")
                .setItems(matches.map { it.label }.toTypedArray()) { _, index -> continuation.resume(matches[index].point) }
                .setNegativeButton("Cancel") { d, _ -> d.cancel() }
                .setOnCancelListener { continuation.resumeWith(Result.failure(IllegalArgumentException("Choose a destination to continue."))) }
                .show()
            continuation.invokeOnCancellation { context.runOnUiThread { dialog.dismiss() } }
        }
    }

    override suspend fun warmLocation(context: Context) {
        if (ContextCompat.checkSelfPermission(context, ACCESS_FINE_LOCATION) != PERMISSION_GRANTED) return
        try {
            kotlinx.coroutines.withTimeoutOrNull(15_000) {
                locationUpdates(context).firstUsableFix(SystemClock::elapsedRealtime)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            (context.applicationContext as RideSyncApp).recorder.error("online.location_warmup", e)
        }
    }

    private fun locationUpdates(context: Context): Flow<NavigationFix> = callbackFlow {
        require(ContextCompat.checkSelfPermission(context, ACCESS_FINE_LOCATION) == PERMISSION_GRANTED) { "Precise location permission is required" }
        val manager = context.getSystemService(LocationManager::class.java)
        require(manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) { "Enable GPS location and try again" }
        val log = (context.applicationContext as RideSyncApp).recorder
        val listener = LocationListener { location ->
            val fix = runCatching { location.navigationFix() }.getOrNull() ?: return@LocationListener
            log.event("online.fix_candidate", mapOf(
                "source" to location.provider,
                "fix_age_ms" to SystemClock.elapsedRealtime() - fix.elapsedMs,
                "accuracy_m" to fix.accuracyMeters.takeIf { it.isFinite() }
            ))
            trySend(fix)
        }
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER)
            .filter { manager.isProviderEnabled(it) }
        providers.mapNotNull { manager.getLastKnownLocation(it) }
            .sortedByDescending { it.elapsedRealtimeNanos }.forEach { listener.onLocationChanged(it) }
        try {
            providers.forEach {
                manager.requestLocationUpdates(it, 1000L, 0f, listener, Looper.getMainLooper())
            }
            awaitClose()
        } finally {
            manager.removeUpdates(listener)
        }
    }

    override fun renderer(context: Context): FrameSource = OnlineScene(context, checkNotNull(prepared), checkNotNull(maps), guidance)

    override fun stop() {
        preparation?.cancel()
        preparation = null
        guidance.value = null
        prepared = null
    }
}

private fun Location.navigationFix() = NavigationFix(RoutePoint(latitude, longitude), if (hasAccuracy()) accuracy.toDouble() else Double.NaN, elapsedRealtimeNanos / 1_000_000)

/** The foreground service owns this renderer, location listener and route for the whole ride. */
private class OnlineScene(private val context: Context, prepared: PreparedNavigation, private val maps: OnlineMaps,
    private val guidance: MutableStateFlow<PhoneGuidance?>) : FrameSource {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val locationManager = context.getSystemService(LocationManager::class.java)
    private val log = (context.applicationContext as RideSyncApp).recorder
    private val bitmap = Bitmap.createBitmap(FRAME_WIDTH, FRAME_HEIGHT, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val map = OnlineMapFrame(maps, scope)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val panel = Paint().apply { color = 0xee101418.toInt() }
    private var route = prepared.route
    private var tracker = RouteTracker(route)
    private var goodFix = prepared.origin
    private var issue = FixState.STALE
    private var closed = false
    private var rerouting = false
    private var rerouteFailed = false
    private var lastReroute: Long? = null
    private var offRouteFixes = 0
    private var mapComplete: Boolean? = null
    private var lastReportedState: FixState? = null
    private val remainingStops = route.stops.drop(1).toMutableList()
    private var onFrame: ((Bitmap) -> Unit)? = null
    private var onFailure: ((Throwable) -> Unit)? = null
    private val listener = LocationListener { location ->
        if (!closed) runCatching {
            val fix = location.navigationFix()
            if (fix.elapsedMs > goodFix.elapsedMs) update(fix)
        }.onFailure {
            issue = FixState.INACCURATE
            log.error("location.invalid", it)
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            if (closed) return
            try {
                render()
                onFrame?.invoke(bitmap)
                handler.postDelayed(this, 250)
            } catch (e: Exception) {
                onFailure?.invoke(e)
            }
        }
    }

    override fun start(onFrame: (Bitmap) -> Unit, onFailure: (Throwable) -> Unit) {
        this.onFrame = onFrame
        this.onFailure = onFailure
        try {
            if (ContextCompat.checkSelfPermission(context, ACCESS_FINE_LOCATION) != PERMISSION_GRANTED) {
                throw SecurityException("Precise location permission is required")
            }
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, listener, Looper.getMainLooper())
            if (locationManager.isProviderEnabled(LocationManager.FUSED_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.FUSED_PROVIDER, 1000, 0f, listener, Looper.getMainLooper())
            }
            update(goodFix)
            handler.post(tick)
        } catch (e: Exception) {
            close()
            onFailure(e)
        }
    }

    private fun render() {
        val complete = map.draw(canvas, goodFix.point, route.points, route.stops.last())
        val mapChanged = mapComplete != complete
        if (mapChanged) {
            mapComplete = complete
            log.event("online.basemap", mapOf("status" to if (complete) "ready" else "incomplete"))
        }
        val progress = tracker.current(SystemClock.elapsedRealtime())
        val state = if (progress.state == FixState.STALE) FixState.STALE else issue
        if (mapChanged || state != lastReportedState) {
            (context.applicationContext as RideSyncApp).session.update { session ->
                if (session.output != OutputTarget.SIMULATOR || session.phase != SessionPhase.STREAMING) session
                else session.copy(message = when {
                    state == FixState.STALE -> "Waiting for a fresh GPS position"
                    state == FixState.INACCURATE -> "GPS accuracy is low"
                    state == FixState.OFF_ROUTE -> "Off route. Checking for a new route…"
                    !complete -> "Route ready. Waiting for map tiles…"
                    state == FixState.NEAR_DESTINATION -> "Destination nearby"
                    else -> "Route, GPS and map ready"
                })
            }
            log.event("online.position", mapOf("status" to state.name))
            lastReportedState = state
        }
        val title = when {
            state == FixState.STALE -> "GPS stale · position not current"
            state == FixState.INACCURATE -> "GPS accuracy poor"
            rerouting -> "Off route · recalculating"
            state == FixState.OFF_ROUTE -> if (rerouteFailed) "Off route · reroute unavailable" else "Off route"
            state == FixState.NEAR_DESTINATION -> "Destination nearby"
            progress.distanceRemaining < 30 -> "Route end · verify final approach"
            else -> progress.maneuver?.instruction ?: "Continue on route"
        }
        val remaining = if (progress.distanceRemaining < 1000) "${progress.distanceRemaining.toInt()} m"
            else "%.1f km".format(Locale.US, progress.distanceRemaining / 1000)
        val turn = progress.distanceToTurn?.let { "${it.toInt()} m to maneuver · " }.orEmpty()
        guidance.value = PhoneGuidance(maps, goodFix.point, route, title, remaining, progress.distanceToTurn?.toInt(), state)
        caption(title, 74f, 16f)
        caption(if (complete) "$turn$remaining left" else "Map unavailable · $remaining left", 96f, 13f)
        caption("© OpenStreetMap contributors", 246f, 12f)
    }

    private fun caption(label: String, y: Float, size: Float) {
        val width = roundCaptionWidth(y, size)
        text.textSize = size
        val trimmed = TextUtils.ellipsize(label, text, width - 12f, TextUtils.TruncateAt.END).toString()
        val center = FRAME_WIDTH / 2f
        canvas.drawRoundRect(center - width / 2, y - size - 2, center + width / 2, y + 5, 5f, 5f, panel)
        canvas.drawText(trimmed, center - text.measureText(trimmed) / 2f, y, text)
    }

    private fun update(fix: NavigationFix) {
        val now = SystemClock.elapsedRealtime()
        issue = tracker.update(fix, now).state
        if (issue == FixState.STALE || issue == FixState.INACCURATE) return
        goodFix = fix
        while (remainingStops.size > 1 && distanceMeters(fix.point, remainingStops.first()) < 30) remainingStops.removeAt(0)
        offRouteFixes = if (issue == FixState.OFF_ROUTE) offRouteFixes + 1 else 0
        if (offRouteFixes >= 3 && !rerouting && lastReroute?.let { now - it < 30_000 } != true) reroute(fix, now)
    }

    private fun reroute(fix: NavigationFix, now: Long) {
        log.event("online.reroute_requested")
        rerouting = true
        lastReroute = now
        offRouteFixes = 0
        val stops = listOf(fix.point) + remainingStops.toList()
        scope.launch {
            try {
                val next = maps.route(stops)
                ensureActive()
                route = next
                tracker = RouteTracker(next)
                issue = tracker.update(goodFix, SystemClock.elapsedRealtime()).state
                rerouteFailed = false
                log.event("online.reroute_ready")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rerouteFailed = true
                log.error("online.reroute", e)
            } finally {
                rerouting = false
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        guidance.value = null
        handler.removeCallbacks(tick)
        scope.cancel()
        locationManager.removeUpdates(listener)
        map.close()
        bitmap.recycle()
        onFrame = null
        onFailure = null
    }
}

// Fill the full video frame. Keep text inside a centered circular crop with a small inset.
internal fun roundCaptionWidth(baseline: Float, size: Float): Float {
    val radius = FRAME_HEIGHT / 2f - 8f
    val offset = maxOf(kotlin.math.abs(baseline - size - 2 - FRAME_HEIGHT / 2f),
        kotlin.math.abs(baseline + 5 - FRAME_HEIGHT / 2f))
    return 2f * kotlin.math.sqrt((radius * radius - offset * offset).coerceAtLeast(0f))
}
