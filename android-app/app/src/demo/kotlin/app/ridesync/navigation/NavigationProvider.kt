package app.ridesync.navigation

import android.app.Activity
import android.content.Context
import app.ridesync.core.ImportedRoute

object NavigationProvider : NavigationBridge {
    override val available=false
    override fun prepare(activity: Activity, route: ImportedRoute, ready: (Boolean,String)->Unit) = ready(false,"Install the offline build and import regional map/routing files")
    override fun renderer(context: Context): FrameSource = error("Offline navigation unavailable in demo build")
    override fun stop() {}
}
