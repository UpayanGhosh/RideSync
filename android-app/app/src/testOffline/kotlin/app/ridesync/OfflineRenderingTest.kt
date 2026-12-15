package app.ridesync

import android.Manifest
import android.graphics.Bitmap
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import app.ridesync.core.*
import app.ridesync.navigation.OfflineFiles
import app.ridesync.navigation.OfflineScene
import app.ridesync.navigation.PreparedNavigation
import app.ridesync.navigation.NavigationProvider
import androidx.activity.ComponentActivity
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=RideSyncApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineRenderingTest {
    private lateinit var scene: OfflineScene
    private val app get()=RuntimeEnvironment.getApplication() as RideSyncApp
    private val main get()=shadowOf(Looper.getMainLooper())
    private val origin=RoutePoint(0.04,0.08)
    private var last: Bitmap?=null
    private var count=0
    private val failures=mutableListOf<Throwable>()

    @Before fun prepareLocalMapAndGps() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app.getSystemService(LocationManager::class.java)).setProviderEnabled(LocationManager.GPS_PROVIDER,true)
        val file=OfflineFiles.map(app)
        javaClass.getResourceAsStream("/fixture.map")!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        val route=OfflineRoute(listOf(origin,RoutePoint(0.0403,0.0803)),emptyList(),listOf(origin,RoutePoint(0.0403,0.0803)))
        scene=OfflineScene(app,PreparedNavigation(route,NavigationFix(origin,5.0,SystemClock.elapsedRealtime()),file,OfflineFiles.segments(app),OfflineFiles.profile(app)))
    }

    private fun start() { scene.start({ bitmap -> count++;last?.recycle();last=bitmap.copy(Bitmap.Config.ARGB_8888,false) },{ failures+=it }) }
    @After fun close() { scene.close();NavigationProvider.stop();last?.recycle() }

    @Test fun rendersActualLocalVectorMapAndStopsCallbacksOnClose() {
        start()
        repeat(20) { Thread.sleep(20);main.idleFor(Duration.ofMillis(250)) }
        assertTrue("Renderer errors: ${failures.map { it.javaClass.simpleName+":"+it.message }}",failures.isEmpty())
        assertTrue(count>0)
        val output=last!!
        assertEquals(526,output.width);assertEquals(300,output.height)
        val colors=mutableSetOf<Int>()
        for(y in 60..270 step 4) for(x in 0 until 526 step 4) {
            if(kotlin.math.abs(x-263)>70 || kotlin.math.abs(y-150)>70) colors+=output.getPixel(x,y)
        }
        assertTrue("Map viewport must contain rendered content",colors.size>4)
        File("build/verification/offline-map.png").apply { parentFile?.mkdirs() }.outputStream().use { output.compress(Bitmap.CompressFormat.PNG,100,it) }
        scene.close();val stopped=count
        main.idleFor(Duration.ofSeconds(2));assertEquals(stopped,count)
    }

    @Test fun poorGpsCannotReplaceTrustedPosition() {
        start();main.idle()
        val bad=Location(LocationManager.GPS_PROVIDER).apply { latitude=0.05;longitude=0.09;accuracy=500f;elapsedRealtimeNanos=SystemClock.elapsedRealtimeNanos() }
        shadowOf(app.getSystemService(LocationManager::class.java)).simulateLocation(bad)
        main.idle()
        val field=OfflineScene::class.java.getDeclaredField("goodFix").apply { isAccessible=true }
        assertEquals(origin,(field.get(scene) as NavigationFix).point)
        assertTrue(failures.isEmpty())
    }

    @Test fun stressRenderingFramesKeepsOneOwnedOutputAndNoCallbacksAfterClose() {
        start()
        repeat(300) { main.idleFor(Duration.ofMillis(250)) }
        assertTrue(failures.map { it.javaClass.simpleName }.toString(),failures.isEmpty())
        assertTrue(count>=250)
        scene.close();val stopped=count
        main.idleFor(Duration.ofSeconds(5));assertEquals(stopped,count)
        println("Offline renderer stress: 300 scheduled frame intervals with native host graphics; no TFT or physical screen-off test")
    }

    @Test fun missingGpsCompletesPreparationWithAnErrorInsteadOfHanging() {
        val controller=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val result=java.util.concurrent.atomic.AtomicReference<Pair<Boolean,String>?>()
        try {
            NavigationProvider.prepare(controller.get(),ImportedRoute(Place(0.0403,0.0803))) { ok,status -> result.set(ok to status) }
            repeat(50) { Thread.sleep(5);main.idle() }
            main.idleFor(Duration.ofSeconds(26))
            repeat(50) { Thread.sleep(5);main.idle() }
            assertNotNull("GPS preparation must complete or time out",result.get())
            assertFalse(result.get()!!.first)
            assertTrue(result.get()!!.second,result.get()!!.second.contains("GPS"))
        } finally { controller.destroy() }
    }

    @Test fun failedLocalRerouteRemainsExplicitAndDoesNotReplaceTheRoute() {
        start();main.idleFor(Duration.ofSeconds(31))
        repeat(3) {
            val fix=Location(LocationManager.GPS_PROVIDER).apply { latitude=0.041;longitude=0.08;accuracy=5f;elapsedRealtimeNanos=SystemClock.elapsedRealtimeNanos() }
            shadowOf(app.getSystemService(LocationManager::class.java)).simulateLocation(fix)
            main.idleFor(Duration.ofSeconds(1))
        }
        val failed=OfflineScene::class.java.getDeclaredField("rerouteFailed").apply { isAccessible=true }
        repeat(50) { if(failed.getBoolean(scene)) return@repeat;Thread.sleep(5);main.idle() }
        assertTrue("Missing routing coverage must report failed recalculation",failed.getBoolean(scene))
        assertTrue(failures.isEmpty())
    }

    @Test @Config(qualifiers="xxhdpi") fun tftMapScaleIsIndependentOfThePhoneDensity() {
        start();main.idle()
        assertTrue(failures.isEmpty())
        val field=OfflineScene::class.java.getDeclaredField("mapView").apply { isAccessible=true }
        val view=field.get(scene) as org.mapsforge.map.android.view.MapView
        assertEquals(1f,view.model.displayModel.scaleFactor,0.0001f)
    }
}
