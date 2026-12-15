package app.ridesync.navigation

import android.app.Activity
import android.content.Context
import app.ridesync.core.ImportedRoute

object NavigationProvider : NavigationBridge {
    override val available = true
    override fun prepare(activity: Activity, route: ImportedRoute, ready: (Boolean, String) -> Unit) {
        ready(false, "Start navigation directly in Google Maps, then start the ride.")
    }
    override fun renderer(context: Context): FrameSource = GoogleMapsEngine(context.applicationContext)
    override fun stop() {}
}
