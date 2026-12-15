package app.ridesync

import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import app.ridesync.core.SessionPhase
import app.ridesync.core.SessionState
import app.ridesync.session.RideService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=RideSyncApp::class)
class RideServiceLifetimeTest {
    private lateinit var controller: ServiceController<RideService>
    private lateinit var service: RideService
    private lateinit var app: RideSyncApp
    private lateinit var wake: PowerManager.WakeLock
    private var destroyed=false
    private var frameCount=1L

    @Before fun prepareRunningSessionWithoutStartingTheEncoder() {
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        app=RuntimeEnvironment.getApplication() as RideSyncApp
        controller=Robolectric.buildService(RideService::class.java).create()
        service=controller.get()
        val now=SystemClock.elapsedRealtime()
        app.recorder.begin("DEMO","SIMULATOR")
        app.session.value=SessionState(phase=SessionPhase.STREAMING,startedElapsedMs=now)
        wake=service.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"RideSync:lifetime-test").apply {
                setReferenceCounted(false);acquire(600_000)
            }
        set("wake",wake);set("started",true);set("startedAt",now)
        set("pipelineStartedAt",now);set("lastSampleAt",now);set("renewAt",now+300_000)
        healthyFrame()
    }

    @After fun destroyService() { if(!destroyed) controller.destroy() }

    private fun set(name: String, value: Any) {
        RideService::class.java.getDeclaredField(name).apply { isAccessible=true }.set(service,value)
    }
    private fun healthyFrame() { set("lastFrame",SystemClock.elapsedRealtime());set("frames",frameCount) }
    private fun advance(milliseconds: Long) { ShadowSystemClock.advanceBy(Duration.ofMillis(milliseconds)) }

    @Test fun healthySessionContinuesAcrossTwoHours() {
        advance(7_199_999);healthyFrame();service.maintenanceTick()
        assertFalse(shadowOf(service).isStoppedBySelf)
        advance(1);healthyFrame();service.maintenanceTick()
        assertFalse("A healthy ride must not stop at two hours",shadowOf(service).isStoppedBySelf)
        advance(1);healthyFrame();service.maintenanceTick()
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertEquals(SessionPhase.STREAMING,app.session.value.phase)
    }

    @Test fun noFramesStillStopAfterTheStartupGracePeriod() {
        set("lastFrame",0L)
        advance(20_000);service.maintenanceTick()
        assertFalse(shadowOf(service).isStoppedBySelf)
        advance(1);service.maintenanceTick()
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(SessionPhase.ERROR,app.session.value.phase)
        assertTrue(app.session.value.message.contains("frame_stall"))
    }

    @Test fun staleFramesStillStopBeyondTheFreshnessLimit() {
        advance(30_000)
        set("lastFrame",SystemClock.elapsedRealtime()-10_000)
        service.maintenanceTick()
        assertFalse(shadowOf(service).isStoppedBySelf)
        advance(1);service.maintenanceTick()
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(SessionPhase.ERROR,app.session.value.phase)
    }

    @Test fun assistedRecoveryRetainsTheForegroundSessionWhileFramesArePaused() {
        app.session.value=app.session.value.copy(phase=SessionPhase.RECONNECTING)
        advance(31_000)
        service.maintenanceTick()
        assertTrue(wake.isHeld)
        assertFalse(shadowOf(service).isStoppedBySelf)
        assertTrue(app.session.value.active)
        assertEquals(SessionPhase.RECONNECTING,app.session.value.phase)
    }

    @Test fun wakeLockRenewsButStillExpiresWithoutMaintenance() {
        assertEquals(1,shadowOf(wake).timesHeld)
        advance(300_000);healthyFrame();service.maintenanceTick()
        assertEquals(2,shadowOf(wake).timesHeld)
        assertTrue(wake.isHeld)
        advance(599_999);assertTrue(wake.isHeld)
        advance(2)
        assertFalse("Each acquisition must retain its finite timeout",wake.isHeld)
    }

    @Test fun explicitStopStillStopsAndCleanupCancelsWorkAndReleasesWakeLock() {
        service.onStartCommand(Intent(service,RideService::class.java).setAction(RideService.STOP),0,1)
        assertTrue(shadowOf(service).isStoppedBySelf)
        val scope=RideService::class.java.getDeclaredField("scope").apply { isAccessible=true }.get(service) as CoroutineScope
        controller.destroy();destroyed=true
        assertFalse(wake.isHeld)
        assertTrue(scope.coroutineContext[Job]!!.isCancelled)
        assertEquals(SessionPhase.IDLE,app.session.value.phase)
    }

    @Test fun stressEightHoursOfHealthyMaintenanceKeepsSessionAndDiagnosticsBounded() {
        repeat(5760) {
            advance(5000);frameCount+=20;healthyFrame();service.maintenanceTick()
            assertFalse("Healthy virtual-time tick ${it+1} stopped the ride",shadowOf(service).isStoppedBySelf)
            assertTrue(wake.isHeld)
        }
        assertEquals(SessionPhase.STREAMING,app.session.value.phase)
        assertEquals(frameCount,app.session.value.frames)
        assertEquals(0L,app.session.value.lastFrameAgeMs)
        assertEquals(97,shadowOf(wake).timesHeld)
        val files=java.io.File(app.filesDir,"diagnostics").listFiles()!!.filter { it.extension=="jsonl" }
        assertTrue(files.isNotEmpty() && files.size<=8)
        assertTrue(files.sumOf { it.length() }<=8L*1_048_576)
        assertTrue(files.none { it.readText().contains("session.time_limit") })
        println("Session lifetime stress: 8 simulated hours, 5760 maintenance ticks, healthy frame timestamps; no physical encoder or TFT exercised")
    }
}
