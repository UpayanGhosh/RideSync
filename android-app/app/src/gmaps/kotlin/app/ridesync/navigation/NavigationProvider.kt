package app.ridesync.navigation

import android.app.Activity
import android.content.Context
import app.ridesync.core.ImportedRoute

object NavigationProvider : NavigationBridge {
    override val available = true
    override fun prepare(activity: Activity, route: ImportedRoute, ready: (Boolean, String) -> Unit) {
        ready(true, "")
    }
    override fun renderer(context: Context, destination: String?): FrameSource =
        GoogleMapsEngine(context.applicationContext, destination)
    override fun stop() {}
}
