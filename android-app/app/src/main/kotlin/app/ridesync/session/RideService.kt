package app.ridesync.session

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.net.*
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.ridesync.*
import app.ridesync.R
import app.ridesync.core.*
import app.ridesync.display.*
import app.ridesync.navigation.*
import app.ridesync.tft.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.select
import java.io.IOException

class RideService:Service() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val worker=java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it,"RideSyncEncoder") }.asCoroutineDispatcher()
    private var encoderJob:Job?=null
    private val app get()=application as RideSyncApp
    private val log get()=app.recorder
    private var source:FrameSource?=null
    private var wifi:DashboardWifi?=null
    private var dash:DashboardSession?=null
    private var wake:PowerManager.WakeLock?=null
    private var finished=false
    private var failure=false
    private var started=false
    private var paired=false
    private var requestedDestination:String?=null
    private var connectedBssid:String?=null
    private var connectionAttempt=1
    private var retiredPackets=0L
    @Volatile private var frames=0L
    private var dropped=0L
    @Volatile private var units=0L
    @Volatile private var lastFrame=0L
    private var pipelineStartedAt=0L
    private var renewAt=0L
    private var startedAt=0L
    private var lastSampleAt=0L
    private var previousFrames=0L
    private var lastFixLog=0L
    @Volatile private var lastGoodFix=0L
    private val locationListener=android.location.LocationListener { fix ->
        val now=SystemClock.elapsedRealtime()
        if(fix.hasAccuracy() && fix.accuracy<=50f && (SystemClock.elapsedRealtimeNanos()-fix.elapsedRealtimeNanos) in 0..10_000_000_000L) lastGoodFix=now
        if(now-lastFixLog>=5000) {
            log.event("location.quality",mapOf("accuracy_m" to fix.accuracy,"fix_age_ms" to maxOf(0,(SystemClock.elapsedRealtimeNanos()-fix.elapsedRealtimeNanos)/1_000_000)))
            lastFixLog=now
        }
    }
    private val pending=Channel<Bitmap>(Channel.CONFLATED,onUndeliveredElement={ it.recycle();dropped++ })
    private val powerReceiver=object:BroadcastReceiver() {
        override fun onReceive(c:Context,i:Intent) { log.event("power.changed",mapOf("operation" to i.action.orEmpty(),"interactive" to getSystemService(PowerManager::class.java).isInteractive)) }
    }
    private val networkCallback=object:ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n:Network,c:NetworkCapabilities) {
            log.event("internet.capabilities",mapOf("network" to n.networkHandle,"validated" to c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),"wifi" to c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),"cellular" to c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)))
        }
        override fun onLost(n:Network) { log.event("internet.lost",mapOf("network" to n.networkHandle)) }
    }
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("ride","Active TFT session",NotificationManager.IMPORTANCE_LOW))
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action==MARK) { log.markIssue();if(!started) stopSelf();return START_NOT_STICKY }
        if(intent?.action==STOP) { stopSelf();return START_NOT_STICKY }
        if(started || intent==null) return START_NOT_STICKY
        started=true
        val pairing=intent.action==PAIR
        val selected=if(pairing) SceneSource.DEMO else runCatching { SceneSource.valueOf(intent.getStringExtra("source") ?: "DEMO") }.getOrDefault(SceneSource.DEMO)
        val target=if(pairing) OutputTarget.TRIPPER else runCatching { OutputTarget.valueOf(intent.getStringExtra("output") ?: "SIMULATOR") }.getOrDefault(OutputTarget.SIMULATOR)
        try {
            val type=ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or if(selected==SceneSource.NAVIGATION) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            startForeground(1,notification(),type)
            startedAt=SystemClock.elapsedRealtime()
            lastSampleAt=startedAt
            renewAt=startedAt+300_000
            log.begin(selected.name,target.name)
            listOf(android.Manifest.permission.ACCESS_FINE_LOCATION,android.Manifest.permission.ACCESS_COARSE_LOCATION,android.Manifest.permission.NEARBY_WIFI_DEVICES,android.Manifest.permission.POST_NOTIFICATIONS).forEach {
                log.event("permission.snapshot",mapOf("permission" to it,"granted" to (ContextCompat.checkSelfPermission(this,it)==android.content.pm.PackageManager.PERMISSION_GRANTED)))
            }
            app.session.value=SessionState(SessionPhase.STARTING,"Preparing display",selected,target,startedElapsedMs=startedAt)
            ContextCompat.registerReceiver(this,powerReceiver,IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_USER_PRESENT);addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) },ContextCompat.RECEIVER_NOT_EXPORTED)
            if(selected==SceneSource.NAVIGATION && ContextCompat.checkSelfPermission(this,android.Manifest.permission.ACCESS_FINE_LOCATION)==android.content.pm.PackageManager.PERMISSION_GRANTED) {
                getSystemService(android.location.LocationManager::class.java).requestLocationUpdates(android.location.LocationManager.PASSIVE_PROVIDER,5000,0f,locationListener,Looper.getMainLooper())
            }
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
            @Suppress("DEPRECATION")
            val wakeLevel=if(BuildConfig.FLAVOR=="gmaps" && selected==SceneSource.NAVIGATION) PowerManager.SCREEN_DIM_WAKE_LOCK else PowerManager.PARTIAL_WAKE_LOCK
            wake=getSystemService(PowerManager::class.java).newWakeLock(wakeLevel,"RideSync:stream").apply { setReferenceCounted(false);acquire(10*60*1000L) }
            val ssid=intent.getStringExtra("ssid")
            val password=if(pairing) TRIPPER_FACTORY_PASSPHRASE else intent.getStringExtra("password").orEmpty()
            // Remove credentials immediately; never persist or include the Intent in diagnostics.
            requestedDestination=intent.getStringExtra("destination")
            intent.removeExtra("password");intent.removeExtra("ssid");intent.removeExtra("destination")
            scope.launch {
                try {
                    when {
                        pairing -> {
                            phase(SessionPhase.CONNECTING_WIFI,"Choose your dash in Android’s Wi-Fi picker")
                            val session=openDashboard(null,password,45_000,CompletableDeferred())
                            app.savePairedDash(session.ssid,connectedBssid)
                            paired=true
                            log.event("dashboard.paired",critical=true)
                            stopSelf()
                        }
                        target==OutputTarget.VDASH -> runVdash(selected)
                        target==OutputTarget.TRIPPER -> {
                            check(!ssid.isNullOrBlank()) { "Pair your dash before starting" }
                            runDashboardRide(ssid,password,selected)
                        }
                        else -> {
                            startRenderer(selected)
                            if(!failure) {
                                startEncoder()
                                phase(SessionPhase.STREAMING,if(selected==SceneSource.NAVIGATION) "Route calculated. Rendering map…" else "Generating a moving pattern")
                            }
                        }
                    }
                } catch(e:CancellationException) { throw e }
                catch(e:WifiUserCancelledException) { phase(SessionPhase.IDLE,"Wi-Fi selection cancelled");stopSelf() }
                catch(e:DashboardRecoveryExhausted) { fail(e,"wifi_recovery") }
                catch(t:Throwable) { fail(t,if(pairing) "pairing" else "session_start") }
            }
            scope.launch {
                while(isActive) {
                    delay(5000)
                    maintenanceTick()
                }
            }
        } catch(t:Throwable) { log.error("service.start",t);failure=true;app.session.update { it.copy(phase=SessionPhase.ERROR,message="Could not start session; export diagnostics") };stopSelf() }
        return START_NOT_STICKY
    }
    internal fun maintenanceTick() {
        sample()
        if(wake?.isHeld != true || SystemClock.elapsedRealtime()>=renewAt) { wake?.acquire(10*60*1000L);renewAt=SystemClock.elapsedRealtime()+300_000 }
    }
    private suspend fun openDashboard(ssid:String?,password:String,timeoutMs:Int,disconnected:CompletableDeferred<IOException>):DashboardSession {
        val wifiConnection=DashboardWifi(this,log).also { wifi=it }
        val link=wifiConnection.connect(ssid,password,timeoutMs,app.pairedBssid,connectionAttempt) { disconnected.complete(IOException("Dashboard Wi-Fi lost")) }
        connectedBssid=link.bssid
        phase(SessionPhase.AUTHENTICATING,"Authenticating with dashboard")
        val session=DashboardSession(link,log).also { dash=it }
        coroutineScope {
            val authentication=async { session.authenticate(link.ssid) }
            select<Unit> {
                disconnected.onAwait { throw it }
                authentication.onAwait { }
            }
        }
        return session
    }
    private suspend fun runDashboardRide(ssid:String,password:String,selected:SceneSource):Nothing = keepDashboardConnected(
        onRetry={ attempt,error ->
            connectionAttempt=attempt+1
            log.error("dashboard.connection_interrupted",error)
            log.event("dashboard.reconnecting",mapOf("attempt" to attempt),true)
            phase(SessionPhase.RECONNECTING,"Reconnecting to dashboard ($attempt/$DASHBOARD_RETRY_LIMIT). Approve Wi-Fi if Android asks.")
        }
    ) { reconnecting,onStreaming ->
        val disconnected=CompletableDeferred<IOException>()
        var monitor:Job?=null
        var streaming=false
        try {
            if(!reconnecting) phase(SessionPhase.CONNECTING_WIFI,"Connecting to dashboard Wi-Fi")
            val session=openDashboard(ssid,password,if(reconnecting) 12_000 else 45_000,disconnected)
            withContext(worker) { session.startProjection() }
            if(disconnected.isCompleted) throw disconnected.await()
            if(source==null) startRenderer(selected)
            if(failure) awaitCancellation()
            startEncoder(session,disconnected)
            streaming=true
            onStreaming()
            phase(SessionPhase.STREAMING,"Sending frames · TFT reception unverified")
            if(reconnecting) log.event("dashboard.projection_restarted",critical=true)
            monitor=scope.launch {
                try { session.monitor() }
                catch(e:CancellationException) { throw e }
                catch(e:IOException) { disconnected.complete(e) }
                catch(e:Exception) { if(isActive) fail(e,"control_monitor") }
            }
            throw disconnected.await()
        } finally {
            monitor?.cancel()
            if(currentCoroutineContext().isActive) {
                if(streaming && !failure) phase(SessionPhase.RECONNECTING,"Dashboard connection interrupted")
                encoderJob?.cancelAndJoin()
                encoderJob=null
                dash?.let { session ->
                    withContext(worker) { session.close() }
                    retiredPackets+=session.packets
                }
                dash=null
                wifi?.close();wifi=null
            }
        }
    }
    private suspend fun runVdash(selected:SceneSource) = coroutineScope {
        val disconnected=CompletableDeferred<IOException>()
        val session=DashboardSession(null,log,EndpointConfig("127.0.0.1",2100,"127.0.0.1",5100,true))
        dash=session
        try {
            phase(SessionPhase.AUTHENTICATING,"Connecting to vdash")
            session.authenticate("RE_TEST_000000")
            withContext(worker) { session.startProjection() }
            startRenderer(selected)
            if(failure) return@coroutineScope
            startEncoder(session,disconnected)
            phase(SessionPhase.STREAMING,"Sending frames to vdash")
            val monitor=launch {
                try { session.monitor() } catch(e:CancellationException) { throw e }
                catch(e:IOException) { disconnected.complete(e) }
            }
            try { throw disconnected.await() } finally { monitor.cancel() }
        } finally {
            encoderJob?.cancelAndJoin();encoderJob=null
            session.close();retiredPackets+=session.packets;dash=null
        }
    }
    private fun startEncoder(session:DashboardSession?=null,disconnected:CompletableDeferred<IOException>?=null) {
        pipelineStartedAt=SystemClock.elapsedRealtime()
        lastFrame=0
        encoderJob=scope.launch(worker) {
            try {
                AvcEncoder(log) frame@{ nals,timeUs ->
                    if(disconnected?.isCompleted==true) return@frame
                    try { session?.sendAccessUnit(nals,timeUs) }
                    catch(e:IOException) { checkNotNull(disconnected).complete(e);return@frame }
                    units++;frames++;lastFrame=SystemClock.elapsedRealtime()
                }.use { encoder ->
                    val surfaceSource=source as? SurfaceFrameSource
                    encoder.onError={ error -> scope.launch { fail(error,"video_pipeline") } }
                    encoder.start(async=surfaceSource!=null)
                    session?.onKeyframeRequested={ runCatching { encoder.requestKeyframe() } }
                        session?.statusSupplier={
                            val data=surfaceSource?.snapshot() ?: Bundle()
                            val prefs=getSharedPreferences("gmaps_privacy",MODE_PRIVATE)
                            val caller=if(prefs.getBoolean("caller",false) && data.getInt("callState",0)!=0) data.getString("caller") ?: data.getString("number") else null
                            val media=if(prefs.getBoolean("media",false) && data.containsKey("mediaPkg")) DashboardMedia(data.getString("song", ""),data.getString("album", ""),data.getString("artist", ""),data.getBoolean("playing")) else null
                            val battery=registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                            val level=battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
                            val scale=battery?.getIntExtra(BatteryManager.EXTRA_SCALE,100) ?: 100
                            val status=battery?.getIntExtra(BatteryManager.EXTRA_STATUS,-1) ?: -1
                            val temp=battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,250) ?: 250
                            DashboardStatus(batteryPct=if(level>=0 && scale>0) level*100/scale else 0,
                                charging=status==BatteryManager.BATTERY_STATUS_CHARGING || status==BatteryManager.BATTERY_STATUS_FULL,
                                tempC=temp/10, gpsFix=lastGoodFix>0 && SystemClock.elapsedRealtime()-lastGoodFix<=10_000,
                                caller=caller,media=media)
                        }
                    if(surfaceSource!=null) {
                        session?.onButton={ surfaceSource.button(it) }
                        session?.navSupplier={
                            val data=surfaceSource.snapshot()
                            DashboardMessages.NavFields(title=data.getString("street", ""), totalDist=metersToDashboardTenths(data.getInt("remainingMeters",0)), eta=dashboardEta(data.getString("arriveHHMM", "")), turnDist=turnDistanceMeters(data.getString("turnDist", "")) ?: 0)
                        }
                        try {
                            surfaceSource.startSurface(encoder.inputSurface) { error -> scope.launch { fail(error,"renderer") } }
                            encoder.requestKeyframe()
                            var fps=6
                            var lastUnits=units
                            var lastAcks=(session?.acksKey?.get() ?: 0)+(session?.acksFrame?.get() ?: 0)
                            while (isActive) {
                                delay(3000)
                                if (session != null) {
                                    val sent=units-lastUnits
                                    val acks=session.acksKey.get()+session.acksFrame.get()
                                    if (sent>0) {
                                        fps=adaptiveFrameRate(fps,sent,acks-lastAcks)
                                        surfaceSource.setFrameRate(fps); encoder.updateBitrate(fps)
                                    }
                                    lastUnits=units;lastAcks=acks
                                }
                            }
                        } finally { surfaceSource.close(); if(source === surfaceSource) source=null }
                    } else for(bitmap in pending) try { encoder.render(bitmap) } finally { bitmap.recycle() }
                }
            } catch(e:CancellationException) { throw e }
            catch(t:Throwable) { withContext(Dispatchers.Main) { fail(t,"video_pipeline") } }
        }
    }
    private fun startRenderer(selected:SceneSource) {
        source=if(selected==SceneSource.DEMO) DemoScene() else NavigationProvider.renderer(this, requestedDestination)
        if(source is SurfaceFrameSource) return
        source!!.start({ bitmap ->
            if(!finished) {
                val owned=bitmap.copy(Bitmap.Config.ARGB_8888,false)
                if(owned!=null && pending.trySend(owned).isFailure) owned.recycle()
            }
        },{ error -> scope.launch { fail(error,"renderer") } })
    }
    private fun phase(value:SessionPhase,message:String) {
        app.session.update { it.copy(phase=value,message=message) }
        log.event("session.phase",mapOf("phase" to value.name),true)
    }
    private fun fail(error:Throwable,operation:String) {
        if(finished || failure) return
        failure=true;log.error(operation,error)
        val message=when(operation) {
            "pairing" -> "Could not pair. Check the dash is in phone setup, Wi-Fi and Location are on, then try again."
            "wifi_recovery" -> "Could not reconnect to the dashboard. Start navigation again when the dash is ready."
            else -> "Session stopped: $operation. Export diagnostics."
        }
        app.session.update { it.copy(phase=SessionPhase.ERROR,message=message) }
        stopSelf()
    }
    private fun sample() {
        val now=SystemClock.elapsedRealtime();val age=if(lastFrame==0L) null else now-lastFrame
        val packets=retiredPackets+(dash?.packets ?: 0)
        val power=getSystemService(PowerManager::class.java)
        val battery=registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level=battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
        app.session.update { it.copy(frames=frames,packets=packets,lastFrameAgeMs=age) }
        val fps=(frames-previousFrames)*1000.0/maxOf(1,now-lastSampleAt)
        log.event("pipeline.sample",mapOf("frames" to frames,"count" to units,"packets" to packets,"acks_frame" to (dash?.acksFrame?.get() ?: 0),"acks_key" to (dash?.acksKey?.get() ?: 0),"fps" to fps,"dropped" to dropped,"age_ms" to age,"maps_source_age_ms" to (source as? SurfaceFrameSource)?.sourceFrameAgeMs(),"session_ms" to now-startedAt,"interactive" to power.isInteractive,"locked" to getSystemService(KeyguardManager::class.java).isDeviceLocked,"power_save" to power.isPowerSaveMode,"thermal" to power.currentThermalStatus,"battery_pct" to level,"memory_mb" to (Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/1_048_576))
        previousFrames=frames;lastSampleAt=now
        if(app.session.value.phase==SessionPhase.STREAMING && now-pipelineStartedAt>20_000 && (age==null || age>10_000)) fail(IllegalStateException("No fresh encoded frames"),"frame_stall")
    }
    private fun notification():Notification {
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop=PendingIntent.getService(this,1,Intent(this,RideService::class.java).setAction(STOP),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val mark=PendingIntent.getService(this,2,Intent(this,RideService::class.java).setAction(MARK),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this,"ride").setSmallIcon(R.drawable.ic_ridesync).setContentTitle("RideSync TFT session")
            .setContentText("Phone processing active. Open app for diagnostics.").setContentIntent(open).setOngoing(true)
            .addAction(0,"Mark issue",mark).addAction(0,"Stop",stop).build()
    }
    override fun onDestroy() {
        finished=true
        if(started) log.event("pipeline.final",mapOf("frames" to frames,"packets" to (retiredPackets+(dash?.packets ?: 0)),"dropped" to dropped),true)
        runCatching { source?.close() }.onFailure { log.error("renderer.close",it) };source=null
        runCatching { NavigationProvider.stop() }.onFailure { log.error("navigation.stop",it) }
        pending.cancel();scope.cancel()
        encoderJob?.invokeOnCompletion { worker.close() } ?: worker.close()
        dash?.close();dash=null;wifi?.close();wifi=null
        runCatching { unregisterReceiver(powerReceiver) }
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
        runCatching { getSystemService(android.location.LocationManager::class.java).removeUpdates(locationListener) }
        runCatching { if(wake?.isHeld==true) wake?.release() };wake=null
        if(started) log.end(if(failure) "error" else if(paired) "dash_paired" else "user_or_system_stop")
        if(!failure) app.session.update { it.copy(phase=SessionPhase.IDLE,message=if(paired) "Dash paired. Ready for navigation or a display test." else "Session stopped") }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    override fun onBind(intent:Intent?)=null
    companion object { const val STOP="app.ridesync.STOP";const val MARK="app.ridesync.MARK";const val PAIR="app.ridesync.PAIR" }
}
