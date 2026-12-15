package app.ridesync

import android.app.Application
import android.graphics.Bitmap
import app.ridesync.core.SessionState
import app.ridesync.diagnostics.FlightRecorder
import app.ridesync.tft.tripperWifiName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class RideSyncApp : Application() {
    lateinit var recorder: FlightRecorder
        private set
    val session = MutableStateFlow(SessionState())
    private val preview = MutableStateFlow<Bitmap?>(null)
    val livePreview = preview.asStateFlow()
    @Volatile var previewEnabled = false
    private val dashboardPreferences get() = getSharedPreferences("dashboard", MODE_PRIVATE)
    private val savedDash = MutableStateFlow<String?>(null)
    val pairedDash = savedDash.asStateFlow()

    internal fun publishPreview(bitmap: Bitmap?) {
        preview.value = bitmap
    }

    internal val pairedBssid: String? get() = dashboardPreferences.getString("bssid", null)
    internal fun savePairedDash(ssid: String?, bssid: String? = null) {
        require(ssid == null || ssid == tripperWifiName(ssid))
        dashboardPreferences.edit().putString("ssid", ssid).putString("bssid", if (ssid == null) null else bssid).apply()
        savedDash.value = ssid
    }

    override fun onCreate() {
        super.onCreate()
        savedDash.value = tripperWifiName(dashboardPreferences.getString("ssid", null))
        recorder=FlightRecorder(this)
        val previous=Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread,error ->
            runCatching { recorder.error("uncaught",error) }
            if (previous != null) previous.uncaughtException(thread,error)
            else { android.os.Process.killProcess(android.os.Process.myPid()); kotlin.system.exitProcess(10) }
        }
    }
}
