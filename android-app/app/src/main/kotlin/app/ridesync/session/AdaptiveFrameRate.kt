package app.ridesync.session

/** Keep the previous rate if no encoded frames were observed in the sampling window. */
internal fun adaptiveFrameRate(current: Int, sent: Long, acknowledged: Long): Int {
    if (sent <= 0) return current
    val ratio = acknowledged.coerceAtLeast(0).toDouble() / sent
    return when {
        ratio >= .92 -> (current + 1).coerceAtMost(12)
        ratio < .75 -> (current - 2).coerceAtLeast(4)
        else -> current
    }
}
