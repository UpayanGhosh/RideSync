package app.ridesync.core

data class Place(val latitude: Double? = null, val longitude: Double? = null, val query: String? = null, val placeId: String? = null) {
    init {
        require((latitude == null) == (longitude == null))
        require(latitude == null || latitude.isFinite() && latitude in -90.0..90.0)
        require(longitude == null || longitude.isFinite() && longitude in -180.0..180.0)
        require(latitude != null || !query.isNullOrBlank() || !placeId.isNullOrBlank())
    }
    val display: String get() = query ?: latitude?.let { "%.5f, %.5f".format(java.util.Locale.US, it, longitude) } ?: "Shared place"
}
data class ImportedRoute(val destination: Place, val waypoints: List<Place> = emptyList(), val source: String = "Google Maps")
sealed interface ImportResult {
    data class Ready(val route: ImportedRoute) : ImportResult
    data class Expand(val url: String) : ImportResult
    data class Unsupported(val reason: String) : ImportResult
}
enum class SessionPhase { IDLE, CONNECTING_WIFI, AUTHENTICATING, STARTING, STREAMING, RECONNECTING, STOPPING, ERROR }
enum class OutputTarget { SIMULATOR, TRIPPER, VDASH }
enum class SceneSource { DEMO, NAVIGATION }
data class SessionState(
    val phase: SessionPhase = SessionPhase.IDLE,
    val message: String = "Ready for a test ride",
    val source: SceneSource = SceneSource.DEMO,
    val output: OutputTarget = OutputTarget.SIMULATOR,
    val frames: Long = 0,
    val packets: Long = 0,
    val lastFrameAgeMs: Long? = null,
    val startedElapsedMs: Long? = null,
) { val active get() = phase !in setOf(SessionPhase.IDLE, SessionPhase.ERROR) }
