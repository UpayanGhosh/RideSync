package app.ridesync.privileged

import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.view.Surface
import app.ridesync.core.NotifDump

/** Shell-side service. Operations are limited to the Maps task and this session's display. */
class DashHelper : IDashHelper.Stub() {
    private var display: VirtualDisplay? = null
    private var displayFlags = 0
    private var client: IBinder? = null
    private val death = IBinder.DeathRecipient { release() }
    private var pip: String? = null
    private var panelOff = false
    private var panelMethod: java.lang.reflect.Method? = null
    private var panelToken: IBinder? = null
    private var callsAllowed = false
    private var mediaAllowed = false
    private var mediaManager: android.media.session.MediaSessionManager? = null
    init { if (Looper.myLooper() == null) Looper.prepare() }

    @Synchronized override fun setClient(client: IBinder?) {
        if (this.client != null) release()
        callsAllowed = false; mediaAllowed = false
        this.client = client
        if (client != null) try { client.linkToDeath(death, 0) } catch (_: Exception) { release() }
    }
    private fun shellContext(): Context {
        val type = Class.forName("android.app.ActivityThread")
        var thread = type.getMethod("currentActivityThread").invoke(null)
        if (thread == null) {
            thread = type.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            type.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, thread)
        }
        val system = type.getDeclaredMethod("getSystemContext").invoke(thread) as Context
        return object : ContextWrapper(system) {
            override fun getPackageName() = "com.android.shell"
            override fun getOpPackageName() = "com.android.shell"
        }
    }
    @Synchronized override fun createDisplay(surface: Surface?, width: Int, height: Int, dpi: Int): Int {
        if (surface == null || width != 1600 || height != 760 || dpi != 140 || display != null || client == null) return -1
        return try {
            val dm = DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(shellContext())
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or (1 shl 10)
            // The unlocked flag applies only to this virtual display, not the physical keyguard.
            for (candidate in listOf(flags or (1 shl 11) or (1 shl 12), flags or (1 shl 12), flags)) {
                try {
                    val cfg = VirtualDisplayConfig.Builder("RideSync Maps", width, height, dpi).setFlags(candidate).setSurface(surface).setRequestedRefreshRate(20f).build()
                    display = dm.createVirtualDisplay(cfg, null, null)
                    if (display != null) { displayFlags = candidate; break }
                } catch (_: Exception) { }
            }
            display?.display?.displayId ?: -1
        } catch (_: Exception) { -1 } catch (_: LinkageError) { -1 }
    }
    private fun command(vararg args: String): String? = try {
        val process = ProcessBuilder(*args).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        if (process.waitFor() == 0) output.trim() else null
    } catch (_: Exception) { null }
    private fun task(): Pair<Int, Int>? {
        val dump = command("am", "stack", "list") ?: return null
        val roots = Regex("(?m)^\\s*RootTask id=(\\d+).*displayId=(\\d+)[^\\n]*").findAll(dump).toList()
        for ((i, root) in roots.withIndex()) {
            val block = dump.substring(root.range.last + 1, roots.getOrNull(i + 1)?.range?.first ?: dump.length)
            val tasks = Regex("(?m)\\btaskId=(\\d+):\\s+([^\\s]+)").findAll(block).toList()
            if (tasks.size == 1 && tasks.single().groupValues[2].startsWith("$MAPS/")) {
                return root.groupValues[1].toInt() to root.groupValues[2].toInt()
            }
        }
        return null
    }
    @Synchronized override fun mapsOwnsDisplay(): Boolean {
        val target = display?.display?.displayId ?: return false
        if (client == null) return false
        // Query the task service directly: this check is on the frame path.
        try {
            val manager = Class.forName("android.app.ActivityTaskManager")
            val service = manager.getMethod("getService").invoke(null)
            val method = Class.forName("android.app.IActivityTaskManager").getMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType)
            val roots = method.invoke(service, target) as? List<*> ?: return false
            if (roots.isEmpty()) return false
            return roots.all { root ->
                if (root == null) return@all false
                val top = root.javaClass.getField("topActivity").get(root) as? android.content.ComponentName ?: return@all false
                if (top.packageName != MAPS) return@all false
                val names = root.javaClass.getField("childTaskNames").get(root) as? Array<*> ?: return@all false
                names.isNotEmpty() && names.all { it is String && (it.startsWith("$MAPS/") || it.contains(": $MAPS/")) }
            }
        } catch (_: Throwable) { /* Unsupported platform: use bounded fallback below. */ }
        val dump = command("am", "stack", "list") ?: return false
        val roots = Regex("(?m)^\\s*RootTask id=(\\d+).*displayId=(\\d+)[^\\n]*").findAll(dump).toList()
        var found = false
        for ((i, root) in roots.withIndex()) {
            if (root.groupValues[2].toIntOrNull() != target) continue
            val block = dump.substring(root.range.last + 1, roots.getOrNull(i + 1)?.range?.first ?: dump.length)
            val tasks = Regex("(?m)\\btaskId=(\\d+):\\s+([^\\s]+)").findAll(block).toList()
            if (tasks.isEmpty() || tasks.any { !it.groupValues[2].startsWith("$MAPS/") }) return false
            found = true
        }
        return found
    }
    override fun mapsTask(): String = task()?.let { "${it.first} ${it.second}" } ?: ""
    @Synchronized override fun launchMaps(displayId: Int): String {
        if (displayId != display?.display?.displayId || client == null) return "unavailable"
        if (task()?.second == displayId && mapsOwnsDisplay()) return "ok"
        return if (command("monkey", "-p", MAPS, "1") != null) "ok" else "unavailable"
    }
    @Synchronized override fun startNavigation(displayId: Int, destination: String?): String {
        val target = display?.display?.displayId ?: return "unavailable"
        val dest = destination?.trim()?.take(256).orEmpty()
        if (displayId != target || client == null || dest.isEmpty()) return "unavailable"
        blockPip()
        task()?.let { (id, onDisplay) -> if (onDisplay != target) command("am", "display", "move-stack", id.toString(), target.toString()) }
        val uri = "google.navigation:q=${Uri.encode(dest)}&mode=l"
        return if (command("am", "start", "--display", target.toString(), "-a", "android.intent.action.VIEW", "-d", uri, MAPS) != null) "ok" else "unavailable"
    }
    @Synchronized override fun resumeMaps(): Boolean {
        val target = display?.display?.displayId ?: return false
        if (!mapsOwnsDisplay()) return false
        return command("am", "start", "--display", target.toString(), "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", MAPS) != null
    }
    private fun blockPip(): Boolean {
        if (pip != null) return true
        val result = command("appops", "get", MAPS, "PICTURE_IN_PICTURE") ?: return false
        val old = Regex("PICTURE_IN_PICTURE: (allow|ignore|deny|default|foreground)").find(result)?.groupValues?.get(1) ?: if (result.contains("No operations", ignoreCase = true)) "default" else return false
        pip = old
        if (command("appops", "set", MAPS, "PICTURE_IN_PICTURE", "ignore") == null) { pip = null; return false }
        return true
    }
    @Synchronized override fun moveTask(taskId: Int, displayId: Int): String {
        val target = display?.display?.displayId ?: return "unavailable"
        if (client == null || task()?.first != taskId || (displayId != 0 && displayId != target)) return "unavailable"
        if (displayId != 0 && !blockPip()) return "unavailable"
        val success = command("am", "display", "move-stack", taskId.toString(), displayId.toString()) != null
        if (displayId == 0 || !success) restorePip()
        return if (success) "ok" else "unavailable"
    }
    private fun restorePip() { pip?.let { if (command("appops", "set", MAPS, "PICTURE_IN_PICTURE", it) != null) pip = null } }
    override fun stopMaps(): String = "unavailable" // Never force-stop the rider's active navigation.
    @Synchronized override fun setPanel(on: Boolean): Boolean {
        if (!on && (client == null || display == null)) return false
        return try {
            if (panelMethod == null || panelToken == null) {
                val factory = Class.forName("com.android.internal.os.ClassLoaderFactory")
                val loader = factory.getDeclaredMethod("createClassLoader", String::class.java, String::class.java, String::class.java, ClassLoader::class.java, Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, String::class.java).invoke(null, "/system/framework/services.jar", null, null, ClassLoader.getSystemClassLoader(), 0, true, null) as ClassLoader
                val dc = loader.loadClass("com.android.server.display.DisplayControl")
                Runtime::class.java.getDeclaredMethod("loadLibrary0", Class::class.java, String::class.java).apply { isAccessible = true }.invoke(Runtime.getRuntime(), dc, "android_servers")
                val ids = dc.getMethod("getPhysicalDisplayIds").invoke(null) as LongArray
                val token = dc.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType).invoke(null, ids.first()) as? IBinder ?: return false
                panelMethod = Class.forName("android.view.SurfaceControl").getMethod("setDisplayPowerMode", IBinder::class.java, Int::class.javaPrimitiveType)
                panelToken = token
            }
            panelMethod!!.invoke(null, panelToken, if (on) 2 else 0)
            panelOff = !on
            true
        } catch (_: Throwable) { false }
    }
    @Synchronized override fun setDataConsent(calls: Boolean, media: Boolean) {
        callsAllowed = client != null && calls
        mediaAllowed = client != null && media
    }
    private fun media(): android.media.session.MediaController? {
        if (!mediaAllowed || client == null) return null
        return try {
            if (mediaManager == null) {
                try {
                    val type = Class.forName("android.media.MediaServiceManager")
                    val service = type.getDeclaredConstructor().newInstance()
                    for (name in listOf("android.media.MediaFrameworkInitializer", "android.media.MediaFrameworkPlatformInitializer")) {
                        try { Class.forName(name).getDeclaredMethod("setMediaServiceManager", type).apply { isAccessible = true }.invoke(null, service) } catch (_: Exception) { }
                    }
                } catch (_: Exception) { }
                mediaManager = shellContext().getSystemService(android.media.session.MediaSessionManager::class.java)
            }
            val sessions = mediaManager?.getActiveSessions(null).orEmpty()
            sessions.firstOrNull { it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING } ?: sessions.firstOrNull()
        } catch (_: Exception) { null }
    }
    @Synchronized override fun mediaAction(action: Int) {
        val controller = media() ?: return
        try { when (action) {
            1 -> controller.transportControls.skipToNext()
            2 -> controller.transportControls.skipToPrevious()
            3 -> if (controller.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING) controller.transportControls.pause() else controller.transportControls.play()
        } } catch (_: Exception) { }
    }
    @Synchronized override fun key(code: Int) {
        val allowed = code in listOf(223, 224) || (callsAllowed && code in listOf(6, 79))
        if (client != null && display != null && allowed) command("input", "keyevent", code.toString())
    }
    @Synchronized override fun feed(): Bundle {
        val b = Bundle()
        if (client == null) return b
        val dump = command("dumpsys", "notification", "--noredact") ?: ""
        val nav = NotifDump.navigation(dump)
        b.putInt("displayFlags", displayFlags)
        b.putBoolean("mapsOwnsDisplay", mapsOwnsDisplay())
        b.putBoolean("nav", nav.active); b.putString("title", nav.title); b.putString("text", nav.text); b.putString("sub", nav.subText)
        b.putString("street", nav.street); b.putString("turnDist", nav.turnDist); b.putString("arriveHHMM", nav.arriveHHMM)
        nav.remainingMeters?.let { b.putInt("remainingMeters", it) }; b.putString("maneuverKind", nav.maneuverKind)
        if (callsAllowed) {
            b.putString("caller", NotifDump.caller(dump))
            val tel = command("dumpsys", "telephony.registry").orEmpty()
            val states = Regex("mCallState=(\\d)").findAll(tel).map { it.groupValues[1].toInt() }.toList()
            b.putInt("callState", if (1 in states) 1 else if (2 in states) 2 else 0)
            b.putString("number", Regex("mCallIncomingNumber=(\\+?[0-9][0-9 ()-]{3,})").find(tel)?.groupValues?.get(1)?.trim())
        }
        media()?.let { controller ->
            b.putString("mediaPkg", controller.packageName)
            b.putBoolean("playing", controller.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING)
            controller.metadata?.let { md ->
                b.putString("song", md.getString(android.media.MediaMetadata.METADATA_KEY_TITLE))
                b.putString("artist", md.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST))
                b.putString("album", md.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM))
            }
        }
        return b
    }
    @Synchronized override fun release() {
        if (panelOff) setPanel(true)
        val current = task(); val target = display?.display?.displayId
        if (current != null && current.second == target) moveTask(current.first, 0)
        restorePip()
        display?.release(); display = null; displayFlags = 0
        callsAllowed = false; mediaAllowed = false; mediaManager = null
        try { client?.unlinkToDeath(death, 0) } catch (_: NoSuchElementException) { }; client = null
    }
    override fun destroy() {
        release()
        System.exit(0)
    }
    companion object { private const val MAPS = "com.google.android.apps.maps" }
}
