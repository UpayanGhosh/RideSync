package app.ridesync.navigation

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import app.ridesync.core.ImportedRoute

/** Main-thread renderer contract; renderer ownership belongs to the foreground service. */
interface FrameSource : AutoCloseable {
    fun start(onFrame: (Bitmap) -> Unit, onFailure: (Throwable) -> Unit)
    override fun close()
}
interface SurfaceFrameSource : FrameSource {
    fun startSurface(surface: android.view.Surface, onFailure: (Throwable) -> Unit)
    fun setFrameRate(fps: Int) {}
    fun snapshot(): android.os.Bundle = android.os.Bundle()
    fun sourceFrameAgeMs(): Long? = null
    fun button(code: Int) {}
}
interface NavigationBridge {
    @androidx.compose.runtime.Composable
    fun LiveMap(onStop: () -> Unit, onDiagnostics: () -> Unit) {}
    val available: Boolean
    suspend fun warmLocation(context: Context) {}
    fun prepare(activity: Activity, route: ImportedRoute, ready: (Boolean, String) -> Unit)
    fun renderer(context: Context, destination: String? = null): FrameSource
    fun stop()
}
