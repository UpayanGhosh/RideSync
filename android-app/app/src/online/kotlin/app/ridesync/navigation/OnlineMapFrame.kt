package app.ridesync.navigation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import app.ridesync.core.RoutePoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import kotlin.math.cos

private const val TILE_SIZE = 256
internal const val FRAME_WIDTH = 526
internal const val FRAME_HEIGHT = 300

private data class MapPixel(val x: Double, val y: Double)
internal data class VisibleTile(val tile: MapTile, val left: Float, val top: Float)

private fun project(point: RoutePoint, zoom: Int): MapPixel {
    val worldSize = TILE_SIZE * (1 shl zoom).toDouble()
    val radians = Math.toRadians(point.latitude.coerceIn(-85.05112878, 85.05112878))
    return MapPixel(
        (point.longitude + 180) / 360 * worldSize,
        (1 - ln(tan(radians) + 1 / cos(radians)) / Math.PI) / 2 * worldSize
    )
}

internal fun visibleTiles(center: RoutePoint, width: Int = FRAME_WIDTH, height: Int = FRAME_HEIGHT, zoom: Int = MAP_ZOOM): List<VisibleTile> {
    val world = project(center, zoom)
    val count = 1 shl zoom
    val left = world.x - width / 2.0
    val top = world.y - height / 2.0
    val firstX = floor(left / TILE_SIZE).toInt()
    val lastX = floor((left + width - 1) / TILE_SIZE).toInt()
    val firstY = floor(top / TILE_SIZE).toInt().coerceAtLeast(0)
    val lastY = floor((top + height - 1) / TILE_SIZE).toInt().coerceAtMost(count - 1)
    return buildList {
        for (y in firstY..lastY) for (x in firstX..lastX) {
            add(VisibleTile(MapTile(Math.floorMod(x, count), y, zoom), (x * TILE_SIZE - left).toFloat(), (y * TILE_SIZE - top).toFloat()))
        }
    }
}

/** A viewport owns only the tiles needed for its display. */
internal class OnlineMapFrame(
    private val maps: OnlineMaps, private val scope: CoroutineScope,
    private val width: Int = FRAME_WIDTH, private val height: Int = FRAME_HEIGHT,
    private val zoom: Int = MAP_ZOOM,
    private val invalidate: (() -> Unit)? = null
) : AutoCloseable {
    private val worldSize = TILE_SIZE * (1 shl zoom).toDouble()
    private val bitmaps = LinkedHashMap<MapTile, Bitmap>(24, 0.75f, true)
    private val loading = mutableMapOf<MapTile, Job>()
    private val retryAfter = mutableMapOf<MapTile, Long>()
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)
    private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff145fd7.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeJoin = Paint.Join.ROUND
    }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val routePath = Path()
    private val tileBounds = RectF()
    private var lastRoute: List<RoutePoint>? = null
    private var lastCenter: RoutePoint? = null
    private var projectedRoute = emptyList<MapPixel>()
    private var destination = MapPixel(0.0, 0.0)

    /** Returns true when the entire visible basemap is available. */
    fun draw(canvas: Canvas, center: RoutePoint, route: List<RoutePoint>, stop: RoutePoint): Boolean {
        canvas.drawColor(0xffe5e1d8.toInt())
        val visible = visibleTiles(center, width, height, zoom)
        val keys = visible.mapTo(mutableSetOf()) { it.tile }
        for (tile in loading.keys.toList()) if (tile !in keys) loading.remove(tile)?.cancel()
        retryAfter.keys.retainAll(keys)
        var complete = true
        for ((tile, x, y) in visible) {
            val bitmap = bitmaps[tile]
            if (bitmap == null) {
                complete = false
                if (tile !in loading && SystemClock.elapsedRealtime() >= (retryAfter[tile] ?: 0)) load(tile)
            } else {
                tileBounds.set(x, y, x + TILE_SIZE, y + TILE_SIZE)
                canvas.drawBitmap(bitmap, null, tileBounds, image)
            }
        }
        if (route !== lastRoute || center != lastCenter) updateOverlay(center, route, stop)
        canvas.drawPath(routePath, routePaint)
        markerPaint.color = 0xff13a95b.toInt()
        canvas.drawCircle(destination.x.toFloat(), destination.y.toFloat(), 9f, markerPaint)
        markerPaint.color = Color.WHITE
        canvas.drawCircle(width / 2f, height / 2f, 10f, markerPaint)
        markerPaint.color = 0xff145fd7.toInt()
        canvas.drawCircle(width / 2f, height / 2f, 7f, markerPaint)
        return complete
    }

    private fun load(tile: MapTile) {
        loading[tile] = scope.launch {
            try {
                bitmaps[tile] = maps.tile(tile)
                if (bitmaps.size > 24) {
                    val oldest = bitmaps.entries.iterator()
                    val evicted = oldest.next().value
                    // Hardware display lists may retain a phone tile past this draw.
                    if (invalidate == null) evicted.recycle()
                    oldest.remove()
                }
                invalidate?.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                retryAfter[tile] = SystemClock.elapsedRealtime() + 30_000
            } finally {
                loading.remove(tile)
            }
        }
    }

    private fun updateOverlay(center: RoutePoint, route: List<RoutePoint>, stop: RoutePoint) {
        if (route !== lastRoute) projectedRoute = route.map { project(it, zoom) }
        lastRoute = route
        lastCenter = center
        val world = project(center, zoom)
        fun screenX(x: Double): Double = ((x - world.x + 1.5 * worldSize) % worldSize) - worldSize / 2 + width / 2.0
        fun screenY(y: Double): Double = y - world.y + height / 2.0
        routePath.rewind()
        var previousX = Double.NaN
        for (point in projectedRoute) {
            val x = screenX(point.x)
            val y = screenY(point.y)
            if (previousX.isNaN() || abs(x - previousX) > worldSize / 2) routePath.moveTo(x.toFloat(), y.toFloat())
            else routePath.lineTo(x.toFloat(), y.toFloat())
            previousX = x
        }
        val stopPixel = project(stop, zoom)
        destination = MapPixel(screenX(stopPixel.x), screenY(stopPixel.y))
    }

    override fun close() {
        loading.values.toList().forEach { it.cancel() }
        loading.clear()
        if (invalidate == null) bitmaps.values.forEach { it.recycle() }
        bitmaps.clear()
    }
}
