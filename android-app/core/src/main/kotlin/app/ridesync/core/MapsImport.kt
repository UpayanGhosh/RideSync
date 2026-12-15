package app.ridesync.core

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** Import intent, not Google Maps' private route geometry. No network access here. */
object MapsImport {
    private val shortHosts = setOf("maps.app.goo.gl", "goo.gl")
    fun permittedHost(host: String?) = host?.lowercase() in setOf("www.google.com", "google.com", "maps.google.com", "maps.app.goo.gl", "goo.gl")
    private fun decode(s: String) = URLDecoder.decode(s, StandardCharsets.UTF_8)
    private fun query(s: String?) = s.orEmpty().split('&').filter { it.contains('=') }.associate {
        val p = it.split('=', limit = 2); decode(p[0]) to decode(p[1])
    }
    private fun place(raw: String, id: String? = null): Place {
        if(raw.startsWith("place_id:")) return Place(placeId=raw.removePrefix("place_id:"))
        val coordinate=raw.trim().removePrefix("loc:").substringBefore('(').trim()
        val parts = coordinate.split(',')
        val lat = parts.getOrNull(0)?.trim()?.toDoubleOrNull()
        val lon = parts.getOrNull(1)?.trim()?.toDoubleOrNull()
        return if (parts.size == 2 && lat != null && lon != null) Place(lat, lon, placeId = id)
        else Place(query = raw.trim().take(500), placeId = id)
    }
    fun parse(text: String): ImportResult { return try {
        require(text.length <= 16_384) { "Shared text is too large" }
        val raw = Regex("(?:https://|geo:)[^\\s<>]+", RegexOption.IGNORE_CASE).find(text.trim())?.value?.trimEnd('.', ')')
            ?: return ImportResult.Unsupported("Share a Google Maps link or a geo: location")
        val uri = URI(raw)
        if (uri.scheme.equals("geo", true)) {
            val s = uri.rawSchemeSpecificPart
            val params = query(s.substringAfter('?', ""))
            val value = params["q"] ?: s.substringBefore('?')
            val clean = value.substringBefore('(').trim()
            return ImportResult.Ready(ImportedRoute(place(clean), source = "geo link"))
        }
        require(uri.scheme == "https" && permittedHost(uri.host) && uri.rawUserInfo == null && (uri.port == -1 || uri.port == 443)) { "Unsupported Maps URL" }
        if (uri.host.lowercase() in shortHosts) {
            require(uri.host != "goo.gl" || uri.path.startsWith("/maps/")) { "Unsupported short link" }
            return ImportResult.Expand(raw)
        }
        require(uri.path == "/maps" || uri.path.startsWith("/maps/")) { "Expected a Maps URL" }
        val q = query(uri.rawQuery)
        val path = uri.rawPath.split('/').filter { it.isNotBlank() }
        val dest = q["destination"] ?: q["query"] ?: q["q"]
        val route = if (!dest.isNullOrBlank()) {
            val wp = q["waypoints"].orEmpty().split('|').filter { it.isNotBlank() }
            require(wp.size <= 9) { "At most nine shared waypoints are supported" }
            ImportedRoute(place(dest, q["destination_place_id"] ?: q["query_place_id"]), wp.map { place(it) })
        } else if (path.getOrNull(1) == "dir") {
            val stops = path.drop(2).takeWhile { !it.startsWith('@') && !it.startsWith("data=") }.map(::decode).filter { it.isNotBlank() }
            require(stops.isNotEmpty() && stops.size <= 11) { "No supported route stops found" }
            ImportedRoute(place(stops.last()), if (stops.size > 2) stops.drop(1).dropLast(1).map { place(it) } else emptyList())
        } else if(path.getOrNull(1)=="place" && path.size>=3) {
            val name=decode(path[2]).take(500)
            // Common shared-place payload. Never substitute the @viewport camera center.
            val coordinates=Regex("!3d(-?\\d+(?:\\.\\d+)?)!4d(-?\\d+(?:\\.\\d+)?)")
                .findAll(decode(uri.rawPath)).map { it.groupValues[1] to it.groupValues[2] }.distinct().toList()
            require(coordinates.size<=1) { "This place link contains ambiguous coordinates" }
            if(coordinates.isNotEmpty()) {
                val (latitude,longitude)=coordinates.single()
                ImportedRoute(Place(latitude.toDouble(),longitude.toDouble(),query=name))
            } else ImportedRoute(Place(query=name))
        } else {
            return ImportResult.Unsupported("This link has no reliable destination. Share a place or directions link, or enter coordinates.")
        }
        ImportResult.Ready(route)
    } catch (e: Exception) { ImportResult.Unsupported(e.message ?: "Could not read this link") }
    }
}
