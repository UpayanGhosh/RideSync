package app.ridesync.navigation

import android.app.Activity
import android.content.Context
import app.ridesync.core.ImportedRoute

object NavigationProvider : NavigationBridge {
    override val available = false
    override fun prepare(activity: Activity, route: ImportedRoute, ready: (Boolean, String) -> Unit) =
        ready(false, "Install the Google Maps RideSync build to stream navigation")
    override fun renderer(context: Context, destination: String?): FrameSource =
        error("Navigation unavailable in demo build")
    override fun stop() {}
}
