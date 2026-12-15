package app.ridesync.navigation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class OverlayState(val active: Boolean = false, val turn: String = "", val distance: String = "", val eta: String = "", val menuVisible: Boolean = false, val menuIndex: Int = 0)

object CircularOverlay {
    internal fun halfChord(y: Float): Float = sqrt((263f * 263f - (263f - y) * (263f - y)).coerceAtLeast(0f))
    internal val crop = Rect((1600 * .7225 - 260).roundToInt(), (760 * .93 - 297 * .85).roundToInt(), (1600 * .7225 - 260).roundToInt() + 520, (760 * .93 - 297 * .85).roundToInt() + 297)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    fun draw(canvas: Canvas, map: Bitmap?, state: OverlayState) {
        canvas.drawColor(Color.BLACK)
        if (state.active && map != null && map.width >= crop.right && map.height >= crop.bottom) {
            canvas.drawBitmap(map, crop, Rect(3, 1, 523, 298), paint)
        } else if (!state.active) {
            text(canvas, SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()), 263f, 155f, 50f, true)
        }
        if (state.active && (state.turn.isNotBlank() || state.distance.isNotBlank())) {
            val half = halfChord(46f).coerceAtMost(205f)
            chip(canvas, RectF(263f-half, 46f, 263f+half, 110f))
            text(canvas, state.turn, 263f, 72f, 21f, true, half * 2 - 20f)
            text(canvas, state.distance, 263f, 99f, 19f, true, half * 2 - 20f)
        }
        if (state.active && state.eta.isNotBlank()) {
            chip(canvas, RectF(75f, 245f, 210f, 284f))
            text(canvas, state.eta, 142f, 271f, 19f, true)
        }
        if (state.menuVisible) {
            val options = listOf("Play/Pause", "Next", "Prev", "Phone screen on/off", "Close")
            chip(canvas, RectF(120f, 42f, 406f, 258f))
            options.forEachIndexed { i, item -> text(canvas, (if (i == state.menuIndex) "> " else "") + item, 263f, 72f + i*39f, 20f, true) }
        }
    }
    private fun chip(canvas: Canvas, rect: RectF) { paint.color = 0xdd111820.toInt(); canvas.drawRoundRect(rect, 14f, 14f, paint); paint.color = Color.WHITE }
    internal fun truncate(value: String, count: Int): String =
        if (count < value.length && count > 1) value.take(count - 1) + "\u2026" else value.take(count)
    private fun text(canvas: Canvas, value: String, x: Float, y: Float, size: Float, centered: Boolean, maxWidth: Float = 260f) {
        paint.color = Color.WHITE; paint.textSize = size; paint.textAlign = if (centered) Paint.Align.CENTER else Paint.Align.LEFT
        val count = paint.breakText(value, true, maxWidth, null)
        val shown = truncate(value, count)
        canvas.drawText(shown, x, y, paint)
    }
}
