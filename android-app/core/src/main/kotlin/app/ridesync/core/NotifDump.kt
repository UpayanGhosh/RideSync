package app.ridesync.core

/** Best-effort parsing of notification dumps. Values are never persisted or logged. */
data class NavSnapshot(
    val active: Boolean = false,
    val title: String = "",
    val text: String = "",
    val subText: String = "",
    val street: String = "",
    val turnDist: String = "",
    val arriveHHMM: String = "",
    val remainingMeters: Int? = null,
    val maneuverKind: String = "",
)

object NotifDump {
    private val record = Regex("(?m)^\\s*(?:NotificationRecord\\(|(?:\\d+\\|[^\\n]*\\|))")
    private val genericCall = setOf("incoming call", "ongoing call", "call", "phone", "unknown", "unknown caller")

    private fun records(dump: String): List<String> {
        val starts = record.findAll(dump).map { it.range.first }.toList()
        return starts.mapIndexed { index, start -> dump.substring(start, starts.getOrElse(index + 1) { dump.length }) }
    }

    private fun field(record: String, name: String): String {
        val match = Regex("(?m)^\\s*android\\.${Regex.escape(name)}\\s*=\\s*(?:[\\w.$]+)?\\s*\\(([^\\r\\n]*)\\)\\s*$")
            .find(record) ?: return ""
        return match.groupValues[1].replace('\u00a0', ' ').replace('\u202f', ' ').trim().removeSurrounding("\"")
    }

    fun navigation(dump: String): NavSnapshot {
        val entry = records(dump).firstOrNull {
            Regex("\\bpkg=com\\.google\\.android\\.apps\\.maps(?:\\s|[|,)])").containsMatchIn(it) &&
                (Regex("\\b(?:m?channel|channelId)=1_foreground[^\\s,)}]*", RegexOption.IGNORE_CASE).containsMatchIn(it) ||
                    Regex("\\b(?:category|cat)=navigation\\b", RegexOption.IGNORE_CASE).containsMatchIn(it))
        } ?: return NavSnapshot()
        val title = field(entry, "title")
        val text = field(entry, "text")
        val subText = field(entry, "subText")
        val distance = Regex("(?i)\\b(\\d+(?:[.,]\\d+)?)\\s*(km|mi|m|ft)\\b").find(title)
        val etaMatch = Regex("(?i)\\b(\\d{1,2}):([0-5]\\d)(?:\\s*(AM|PM))?\\b").find("$text $subText")
        val eta = etaMatch?.let {
            val h = it.groupValues[1].toInt()
            val suffix = it.groupValues[3].uppercase()
            val hour = when { suffix.isEmpty() && h in 0..23 -> h; suffix.isNotEmpty() && h in 1..12 -> h % 12 + if (suffix == "PM") 12 else 0; else -> return@let "" }
            "%02d:%s".format(java.util.Locale.ROOT, hour, it.groupValues[2])
        }.orEmpty()
        // Remaining distance is derived only from the summary, never the turn distance.
        val remaining = Regex("(?i)\\b(\\d+(?:[.,]\\d+)?)\\s*(km|mi|m|ft)\\b").find(subText)
        val meters = remaining?.let {
            val value = it.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return@let null
            val factor = when (it.groupValues[2].lowercase()) { "km" -> 1000.0; "mi" -> 1609.344; "ft" -> 0.3048; else -> 1.0 }
            (value * factor).takeIf { n -> n <= Int.MAX_VALUE }?.toInt()
        }
        val instruction = "$title $text".lowercase()
        val maneuver = when {
            Regex("\\bu[- ]?turn\\b").containsMatchIn(instruction) -> "uturn"
            Regex("\\b(left)\\b").containsMatchIn(instruction) -> "left"
            Regex("\\b(right)\\b").containsMatchIn(instruction) -> "right"
            Regex("\\b(straight|continue)\\b").containsMatchIn(instruction) -> "straight"
            Regex("\\b(arrive|destination)\\b").containsMatchIn(instruction) -> "arrive"
            else -> ""
        }
        return NavSnapshot(true, title, text, subText, text, distance?.value.orEmpty(), eta, meters, maneuver)
    }

    /** Call notifications are intentionally opt-in at the caller. */
    fun caller(dump: String): String? = records(dump).asSequence()
        .filter { Regex("\\b(?:category|cat)=call\\b", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        .flatMap { sequenceOf(field(it, "title"), field(it, "text")) }
        .firstOrNull { it.isNotBlank() && it.lowercase() !in genericCall }
}
