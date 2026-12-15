package app.ridesync.session

/** Dashboard's 0x10 distance unit represents one tenth of a kilometre. */
internal fun metersToDashboardTenths(meters: Int): Int =
    ((meters.coerceAtLeast(0).toLong() + 50) / 100).coerceAtMost(65535).toInt()

internal fun dashboardEta(value: String): String =
    value.replace(":", "").padStart(4, '0').takeIf { it.matches(Regex("[0-9]{4}")) } ?: "0000"

/** Parse the Maps turn distance into metres for dashboard unit 0x30. */
internal fun turnDistanceMeters(value: String): Int? {
    val match = Regex("(?i)^\\s*(\\d+(?:[.,]\\d+)?)\\s*(m|km|ft|mi)\\s*$").matchEntire(value) ?: return null
    val number=match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
    val factor=when(match.groupValues[2].lowercase()) { "km" -> 1000.0; "mi" -> 1609.344; "ft" -> .3048; else -> 1.0 }
    return (number*factor).coerceIn(0.0,65535.0).toInt()
}
