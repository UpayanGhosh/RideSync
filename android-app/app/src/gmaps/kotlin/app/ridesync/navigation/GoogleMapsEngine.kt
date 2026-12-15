package app.ridesync.navigation

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.hardware.display.DisplayManager
import android.media.Image
import android.media.ImageReader
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.PixelCopy
import android.view.Surface
import app.ridesync.BuildConfig
import app.ridesync.RideSyncApp
import app.ridesync.privileged.DashHelper
import app.ridesync.privileged.IDashHelper
import rikka.shizuku.Shizuku

/** Captures only the dedicated Maps display. The helper restores it when the client dies. */
class GoogleMapsEngine(
    private val context: Context,
    private val initialDestination: String? = null
) : SurfaceFrameSource {
    private val args = Shizuku.UserServiceArgs(ComponentName(context, DashHelper::class.java))
        .daemon(false).processNameSuffix("helper").debuggable(BuildConfig.DEBUG).version(BuildConfig.VERSION_CODE)
    private val client = Binder()
    private val thread = HandlerThread("MapsCapture").apply { start() }
    private val handler = Handler(thread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bindTimeout = Runnable { if (!closed) failure(IllegalStateException("Shizuku helper did not become ready within 15 seconds")) }
    private var reader: ImageReader? = null
    @Volatile private var helper: IDashHelper? = null
    @Volatile private var closed = false
    private var bound = false
    private var heldImage: Image? = null
    private var heldBuffer: HardwareBuffer? = null
    private var heldBitmap: Bitmap? = null
    @Volatile private var lastSourceFrame = 0L
    @Volatile private var fps = 6
    @Volatile private var data = android.os.Bundle()
    @Volatile private var navigationProjected = false
    @Volatile private var mapsDisplayActive = false
    @Volatile private var requireFreshFrame = true
    private var feedThread: Thread? = null
    private var menu = false
    private var menuIndex = 0
    private var lastButton = 0L
    private var lastDirection = -1
    private var lastDown = 0L
    @Volatile private var panelOff = false
    private var panelNoticeUntil = 0L
    private var receiverRegistered = false
    private var displayListenerRegistered = false
    private var lastPowerEvent = 0L
    private var fallbackWakePending = false
    @Volatile private var fallbackActive = false
    private var lastBlackCheck = 0L
    private var blackSince = 0L
    private var nudges = 0
    private var checkingBlack = false
    private var blackCopyFailureLogged = false
    private var lastPreviewAt = 0L
    private var previewReader: ImageReader? = null
    private var previewRenderer: android.graphics.HardwareRenderer? = null
    private var previewNode: android.graphics.RenderNode? = null

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) handler.post { onDisplayOff() }
        }
    }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY && context.getSystemService(DisplayManager::class.java)
                    .getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_OFF) handler.post { onDisplayOff() }
        }
    }
    private fun onDisplayOff(allowRetry: Boolean = true) {
        val now = SystemClock.elapsedRealtime()
        if (closed || fallbackWakePending || now - lastPowerEvent < 1000) return
        lastPowerEvent = now
        val h = helper ?: return
        if (panelOff) {
            if (runCatching { h.setPanel(true) }.getOrDefault(false)) { panelOff = false; fallbackActive = false }
            return
        }
        val enabled = context.getSharedPreferences("gmaps_privacy", Context.MODE_PRIVATE).getBoolean("secure_screen_fallback", false)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (!secureFallbackEligible(enabled, keyguard.isDeviceSecure, keyguard.isDeviceLocked)) {
            if (enabled && keyguard.isDeviceSecure && allowRetry) handler.postDelayed({
                if (!closed && !context.getSystemService(PowerManager::class.java).isInteractive) {
                    lastPowerEvent = 0L; onDisplayOff(false)
                }
            }, 1500)
            return
        }
        if (!runCatching { h.setPanel(false) }.getOrDefault(false)) {
            panelNoticeUntil = now + 5000
            return
        }
        panelOff = true
        fallbackActive = true
        fallbackWakePending = true
        if (!keyguard.isDeviceSecure || !keyguard.isDeviceLocked) {
            if (runCatching { h.setPanel(true) }.getOrDefault(false)) { panelOff = false; fallbackActive = false }
            fallbackWakePending = false
            return
        }
        try { h.key(224) } catch (_: Exception) {
            if (runCatching { h.setPanel(true) }.getOrDefault(false)) { panelOff = false; fallbackActive = false }
            fallbackWakePending = false
            return
        }
        handler.postDelayed({
            fallbackWakePending = false
            val power = context.getSystemService(PowerManager::class.java)
            if (!closed && (!power.isInteractive || !keyguard.isDeviceLocked || !keyguard.isDeviceSecure)) {
                if (runCatching { h.setPanel(true) }.getOrDefault(false)) { panelOff = false; fallbackActive = false }
            } else if (!closed && !runCatching { h.setPanel(false) }.getOrDefault(false)) {
                if (runCatching { h.setPanel(true) }.getOrDefault(false)) { panelOff = false; fallbackActive = false }
                panelNoticeUntil = SystemClock.elapsedRealtime() + 5000
            }
        }, 2000)
    }

    private var output: Surface? = null
    private lateinit var failure: (Throwable) -> Unit
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            handler.post {
                if (closed) return@post
                try {
                    val h = IDashHelper.Stub.asInterface(binder); helper = h
                    h.setClient(client)
                    val r = ImageReader.newInstance(1600, 760, PixelFormat.RGBA_8888, 3,
                        HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
                    reader = r
                    val display = h.createDisplay(r.surface, 1600, 760, 140)
                    check(display >= 0) { "Unable to create the Maps display on this device" }
                    mainHandler.removeCallbacks(bindTimeout)
                    feedThread = Thread({
                        var moved = false
                        var inactiveAt = 0L
                        var arrivalAt = 0L
                        var lastLaunch = 0L
                        var resumePending = false
                        var destinationLaunched = false
                        val dest = initialDestination?.trim().orEmpty()
                        while (!closed) {
                            try {
                                val prefs = context.getSharedPreferences("gmaps_privacy", Context.MODE_PRIVATE)
                                if (fallbackActive && !prefs.getBoolean("secure_screen_fallback", false)) handler.post {
                                    if (fallbackActive && runCatching { h.setPanel(true) }.getOrDefault(false)) { panelOff = false; fallbackActive = false }
                                }
                                h.setDataConsent(prefs.getBoolean("caller", false), prefs.getBoolean("media", false))
                                if (!destinationLaunched && dest.isNotEmpty()) {
                                    destinationLaunched = true
                                    val launchResult = h.startNavigation(display, dest)
                                    (context as? RideSyncApp)?.recorder?.event("maps.start_nav", mapOf("status" to launchResult))
                                    if (launchResult == "ok") {
                                        moved = true
                                        mapsDisplayActive = true
                                        lastLaunch = SystemClock.elapsedRealtime()
                                    }
                                }
                                data = h.feed()
                                val active = data.getBoolean("nav")
                                val now = SystemClock.elapsedRealtime()
                                val arrival = active && listOf(data.getString("title", ""), data.getString("text", ""))
                                    .any { it.contains("arriv", ignoreCase = true) }
                                if (arrival) { if (arrivalAt == 0L) arrivalAt = now } else arrivalAt = 0L
                                val projected = active && (arrivalAt == 0L || now - arrivalAt < 45_000)
                                if (projected && !navigationProjected) requireFreshFrame = true
                                navigationProjected = projected
                                mapsDisplayActive = projected || moved
                                if (navigationProjected) {
                                    inactiveAt = 0
                                    val taskInfo = h.mapsTask().split(" ")
                                    val taskDisplay = taskInfo.getOrNull(1)?.toIntOrNull()
                                    if (!moved || taskDisplay != display) {
                                        if (now - lastLaunch >= 5000) {
                                            lastLaunch = now
                                            if (h.launchMaps(display) == "ok") {
                                                Thread.sleep(400)
                                                val current = h.mapsTask().substringBefore(" ").toIntOrNull()
                                                if (current != null) {
                                                    moved = h.moveTask(current, display) == "ok"
                                                    if (moved) { Thread.sleep(400); resumePending = !h.resumeMaps() }
                                                }
                                            }
                                        }
                                    } else if (resumePending && now - lastLaunch >= 5000) {
                                        lastLaunch = now
                                        resumePending = !h.resumeMaps()
                                    }
                                } else if (moved) {
                                    if (inactiveAt == 0L) inactiveAt = now
                                    if ((arrivalAt != 0L && now - arrivalAt >= 45_000) || now - inactiveAt >= 20_000) {
                                        val task = h.mapsTask().substringBefore(" ").toIntOrNull()
                                        if (task != null && h.moveTask(task, 0) == "ok") { moved = false; mapsDisplayActive = false; resumePending = false }
                                    }
                                }
                                Thread.sleep(1000)
                            } catch (_: InterruptedException) { break }
                            catch (t: Throwable) { if (!closed) failure(t); break }
                        }
                    }, "MapsFeed").apply { start() }
                    r.setOnImageAvailableListener({ capture(it) }, handler)
                    handler.post(renderTick)
                } catch (t: Throwable) { failure(t) }
            }
        }
        override fun onServiceDisconnected(name: ComponentName) { if (!closed) failure(IllegalStateException("Shizuku helper disconnected")) }
    }

    private fun renderPreview(bitmap: Bitmap?, showMap: Boolean, now: Long) {
        val app = context as? RideSyncApp ?: return
        if (!app.previewEnabled || now - lastPreviewAt < 120) return
        lastPreviewAt = now
        if (!showMap || bitmap == null || bitmap.width < 1540 || bitmap.height < 760) {
            app.publishPreview(null)
            return
        }
        val pw = 820
        val ph = 760
        try {
            val target = previewReader ?: ImageReader.newInstance(
                pw, ph, PixelFormat.RGBA_8888, 2,
                HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_CPU_READ_RARELY
            ).also { previewReader = it }
            val renderer = previewRenderer ?: android.graphics.HardwareRenderer().also {
                it.setSurface(target.surface)
                previewRenderer = it
            }
            val node = previewNode ?: android.graphics.RenderNode("RideSyncPhoneMap").also {
                it.setPosition(0, 0, pw, ph)
                renderer.setContentRoot(it)
                previewNode = it
            }
            val canvas = node.beginRecording()
            try {
                canvas.drawColor(android.graphics.Color.BLACK)
                // Full clean Google Maps canvas (right of Maps' left instruction panel)
                canvas.drawBitmap(
                    bitmap,
                    android.graphics.Rect(720, 0, 1540, 760),
                    android.graphics.Rect(0, 0, pw, ph),
                    android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
                )
            } finally { node.endRecording() }
            renderer.createRenderRequest().syncAndDraw()
            val image = target.acquireLatestImage() ?: return
            try {
                val plane = image.planes.firstOrNull() ?: return
                val rowStride = plane.rowStride
                val pixelStride = plane.pixelStride
                val buf = plane.buffer
                val out = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
                if (pixelStride == 4 && rowStride == pw * 4) {
                    buf.rewind()
                    out.copyPixelsFromBuffer(buf)
                } else {
                    val pixels = IntArray(pw * ph)
                    for (y in 0 until ph) {
                        val row = y * rowStride
                        for (x in 0 until pw) {
                            val off = row + x * pixelStride
                            val r = buf.get(off).toInt() and 0xFF
                            val g = buf.get(off + 1).toInt() and 0xFF
                            val b = buf.get(off + 2).toInt() and 0xFF
                            val a = buf.get(off + 3).toInt() and 0xFF
                            pixels[y * pw + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                        }
                    }
                    out.setPixels(pixels, 0, pw, 0, 0, pw, ph)
                }
                app.publishPreview(out)
            } finally { image.close() }
        } catch (_: Throwable) { }
    }

    private val renderTick = object : Runnable {
        override fun run() {
            if (closed) return
            try {
                val bitmap = heldBitmap
                val showPhoneMap = navigationProjected || mapsDisplayActive
                val mapsOnly = if (showPhoneMap) runCatching { helper?.mapsOwnsDisplay() == true }.getOrDefault(false) else false
                if (!navigationProjected || (mapsOnly && bitmap != null && !requireFreshFrame)) {
                    val now = SystemClock.elapsedRealtime()
                    val overlayState = OverlayState(
                        active = navigationProjected,
                        turn = if (now < panelNoticeUntil) "Screen control unavailable" else data.getString("street", ""),
                        distance = data.getString("turnDist", ""),
                        eta = data.getString("arriveHHMM", ""),
                        menuVisible = menu,
                        menuIndex = menuIndex
                    )
                    val surface = output
                    if (surface != null) {
                        val canvas = surface.lockHardwareCanvas()
                        try { CircularOverlay.draw(canvas, bitmap, overlayState) }
                        finally { surface.unlockCanvasAndPost(canvas) }
                        renderPreview(bitmap, showPhoneMap, now)
                        val r = reader
                        if (navigationProjected && r != null && now - lastBlackCheck >= 2000 && !checkingBlack) checkBlack(r, now)
                    }
                }
            } catch (t: Throwable) { if (!closed) failure(t) }
            if (!closed) handler.postDelayed(this, 1000L / fps)
        }
    }

    private fun discardHeld() {
        heldBitmap?.recycle(); heldBitmap = null
        heldBuffer?.close(); heldBuffer = null
        heldImage?.close(); heldImage = null
    }

    private fun capture(r: ImageReader) {
        val image = try { r.acquireLatestImage() } catch (t: Throwable) { if (!closed) failure(t); return }
            ?: return
        var buffer: HardwareBuffer? = null
        try {
            if (!mapsDisplayActive || !runCatching { helper?.mapsOwnsDisplay() == true }.getOrDefault(false)) {
                discardHeld(); requireFreshFrame = true; return
            }
            buffer = image.hardwareBuffer ?: return
            val bitmap = Bitmap.wrapHardwareBuffer(buffer, null) ?: return
            discardHeld()
            heldImage = image; heldBuffer = buffer; heldBitmap = bitmap
            lastSourceFrame = SystemClock.elapsedRealtime()
            if (navigationProjected) requireFreshFrame = false
            buffer = null
        } catch (t: Throwable) { if (!closed) failure(t) }
        finally { if (heldImage !== image) { buffer?.close(); image.close() } }
    }

    override fun sourceFrameAgeMs(): Long? = lastSourceFrame.takeIf { it > 0 }?.let { SystemClock.elapsedRealtime() - it }

    private fun recordBlackSample(black: Int, count: Int) {
        if (count > 0 && black.toDouble() / count > .97) {
            if (blackSince == 0L) blackSince = SystemClock.elapsedRealtime()
            if (SystemClock.elapsedRealtime() - blackSince >= 5000 && nudges < 3) {
                nudges++; blackSince = 0
                runCatching { helper?.resumeMaps() }
            }
        } else { blackSince = 0; nudges = 0 }
    }

    private fun thumbnailBlackSample(): Pair<Int, Int>? {
        val bitmap = heldBitmap ?: return null
        val target = ImageReader.newInstance(32, 24, PixelFormat.RGBA_8888, 2,
            HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_CPU_READ_RARELY)
        val renderer = android.graphics.HardwareRenderer()
        val node = android.graphics.RenderNode("MapsThumbnail")
        try {
            node.setPosition(0, 0, 32, 24)
            val canvas = node.beginRecording()
            try { canvas.drawBitmap(bitmap, null, android.graphics.Rect(0, 0, 32, 24), null) }
            finally { node.endRecording() }
            renderer.setSurface(target.surface)
            renderer.setContentRoot(node)
            renderer.createRenderRequest().syncAndDraw()
            val image = target.acquireLatestImage() ?: return null
            try {
                val plane = image.planes.firstOrNull() ?: return null
                val pixels = plane.buffer
                var black = 0
                for (y in 0 until 24) for (x in 0 until 32) {
                    val offset = y * plane.rowStride + x * plane.pixelStride
                    if (offset + 2 >= pixels.limit()) return null
                    if ((pixels.get(offset).toInt() and 255) < 12 && (pixels.get(offset + 1).toInt() and 255) < 12 && (pixels.get(offset + 2).toInt() and 255) < 12) black++
                }
                return black to 32 * 24
            } finally { image.close() }
        } finally { renderer.destroy(); target.close() }
    }

    private fun useThumbnailFallback() {
        val sample = runCatching { thumbnailBlackSample() }.getOrNull()
        if (sample != null) recordBlackSample(sample.first, sample.second) else blackSince = 0
    }

    private fun checkBlack(reader: ImageReader, now: Long) {
        lastBlackCheck = now
        if (blackCopyFailureLogged) { useThumbnailFallback(); return }
        checkingBlack = true
        val sample = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(reader.surface, sample, { result ->
                try {
                    if (closed || !navigationProjected) { blackSince = 0; return@request }
                    if (result != PixelCopy.SUCCESS) {
                        blackCopyFailureLogged = true
                        (context as? RideSyncApp)?.recorder?.event("maps.black_check_unavailable", mapOf("status" to result))
                        useThumbnailFallback()
                        return@request
                    }
                    val pixels = IntArray(32 * 24)
                    sample.getPixels(pixels, 0, 32, 0, 0, 32, 24)
                    val black = pixels.count { (it shr 16 and 255) < 12 && (it shr 8 and 255) < 12 && (it and 255) < 12 }
                    recordBlackSample(black, pixels.size)
                } finally { checkingBlack = false; sample.recycle() }
            }, handler)
        } catch (_: Exception) {
            checkingBlack = false; sample.recycle(); blackCopyFailureLogged = true
            useThumbnailFallback()
        }
    }

    override fun snapshot(): android.os.Bundle = android.os.Bundle(data)

    override fun button(code: Int) {
        val now = SystemClock.elapsedRealtime()
        val direction = code == 0x13 || code == 0x14 || code == 0x15
        if (direction && lastDirection != -1 && code != lastDirection && now - lastButton < 200) return
        if (direction) { lastDirection = code; lastButton = now }
        handler.post {
            val callState = data.getInt("callState", 0)
            when (code) {
                0x06 -> if (callState == 1) helper?.key(79) else if (menu) menuIndex = (menuIndex + 4) % 5
                0x07 -> if (callState != 0) helper?.key(6)
                0x15 -> if (callState == 1) helper?.key(6) else if (menu) menuIndex = (menuIndex + 1) % 5 else {
                    if (lastDown != 0L && now - lastDown in 201..700) { menu = true; lastDown = 0 } else lastDown = now
                }
                0x09 -> helper?.mediaAction(1)
                0x0a -> helper?.mediaAction(2)
                0x14 -> if (menu) menu = false
                0x13 -> if (menu) {
                    when (menuIndex) {
                        0 -> helper?.mediaAction(3)
                        1 -> helper?.mediaAction(1)
                        2 -> helper?.mediaAction(2)
                        3 -> {
                            val desired = !panelOff
                            if (helper?.setPanel(!desired) == true) panelOff = desired else panelNoticeUntil = SystemClock.elapsedRealtime() + 5000
                        }
                        4 -> menu = false
                    }
                }
            }
        }
    }

    override fun setFrameRate(fps: Int) { this.fps = fps.coerceIn(4, 12) }

    override fun startSurface(surface: Surface, onFailure: (Throwable) -> Unit) {
        output = surface; failure = onFailure
        check(Shizuku.pingBinder() && Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED) { "Start Shizuku and grant permission" }
        androidx.core.content.ContextCompat.registerReceiver(context, powerReceiver,
            IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
        context.getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, handler)
        displayListenerRegistered = true
        mainHandler.postDelayed(bindTimeout, 15_000)
        Shizuku.bindUserService(args, connection); bound = true
    }

    override fun start(onFrame: (Bitmap) -> Unit, onFailure: (Throwable) -> Unit) = error("Maps requires a hardware encoder surface")

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        mainHandler.removeCallbacks(bindTimeout)
        feedThread?.interrupt(); feedThread = null
        handler.removeCallbacksAndMessages(null)
        if (receiverRegistered) runCatching { context.unregisterReceiver(powerReceiver) }
        receiverRegistered = false
        if (displayListenerRegistered) runCatching { context.getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener) }
        displayListenerRegistered = false
        if (panelOff) runCatching { helper?.setPanel(true) }
        panelOff = false; fallbackActive = false
        runCatching { helper?.release() }; helper = null
        val cleanupDone = java.util.concurrent.CountDownLatch(1)
        handler.post {
            try {
                discardHeld()
                runCatching { previewRenderer?.destroy() }; previewRenderer = null; previewNode = null
                runCatching { previewReader?.close() }; previewReader = null
                runCatching { reader?.close() }; reader = null
                (context as? RideSyncApp)?.publishPreview(null)
            } finally { cleanupDone.countDown() }
        }
        runCatching { cleanupDone.await(2, java.util.concurrent.TimeUnit.SECONDS) }
        if (bound) runCatching { Shizuku.unbindUserService(args, connection, true) }
        bound = false; thread.quitSafely()
    }
}
