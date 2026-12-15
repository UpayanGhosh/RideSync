package app.ridesync

import android.content.Intent
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Looper
import app.ridesync.core.ControlCodec
import app.ridesync.core.Segment
import app.ridesync.core.SessionPhase
import app.ridesync.session.RideService
import app.ridesync.tft.DashboardWifi
import app.ridesync.tft.TRIPPER_FACTORY_PASSPHRASE
import app.ridesync.tft.tripperWifiName
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowWifiInfo
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=RideSyncApp::class)
class DashboardPairingTest {
    private val app get()=RuntimeEnvironment.getApplication() as RideSyncApp
    private val manager get()=shadowOf(app.getSystemService(ConnectivityManager::class.java))
    private val main get()=shadowOf(Looper.getMainLooper())
    private val loopback=InetAddress.getByName("127.0.0.1")
    private val selected=ShadowNetwork.newInstance(42)
    private val ssid="RE_TEST_240923"
    private lateinit var controller: ServiceController<RideService>
    private var destroyed=false

    @Before @Suppress("DEPRECATION") fun enableWifiPairing() {
        app.getSystemService(WifiManager::class.java).setWifiEnabled(true)
        shadowOf(app.getSystemService(LocationManager::class.java)).setLocationEnabled(true)
        controller=Robolectric.buildService(RideService::class.java).create()
    }

    @After fun releaseService() { if(!destroyed) controller.destroy() }

    @Test fun acceptsAndroidQuotedDashboardNameAndRejectsUnavailableOrUnrelatedNames() {
        assertEquals(ssid,tripperWifiName("\"$ssid\""))
        assertEquals(ssid,tripperWifiName(ssid))
        listOf(null,"<unknown ssid>","RE_","OtherWiFi","RE_\n","RE_"+"X".repeat(30)).forEach {
            assertNull(tripperWifiName(it))
        }
    }

    @Test fun discoveryAuthenticatesExactAndroidSelectionBeforeRememberingIt() {
        val executor=Executors.newSingleThreadExecutor()
        val callback=startPairing()
        try {
            fixture().use { dash ->
                val ready=executor.submit { answerAuthentication(dash,accepted=true) }
                callback.onAvailable(selected)
                val other=ShadowNetwork.newInstance(43)
                // Simulate redundant and out-of-order callbacks during changes to the phone's networks.
                repeat(500) {
                    callback.onCapabilitiesChanged(other,capabilities("RE_OTHER_240922"))
                    callback.onLinkPropertiesChanged(selected,links())
                }
                main.idle()
                assertNull(app.pairedDash.value)
                assertEquals(SessionPhase.CONNECTING_WIFI,app.session.value.phase)
                callback.onCapabilitiesChanged(selected,capabilities(ssid))
                await { ready.isDone && shadowOf(controller.get()).isStoppedBySelf }
                ready.get(1,TimeUnit.SECONDS)
                assertEquals(ssid,app.pairedDash.value)
                assertEquals(mapOf("ssid" to ssid),app.getSharedPreferences("dashboard",0).all)
                destroy()
                assertTrue(manager.networkCallbacks.isEmpty())
                app.savePairedDash(null)
                assertTrue(app.getSharedPreferences("dashboard",0).all.isEmpty())
            }
        } finally { executor.shutdownNow() }
    }

    @Test fun rejectedAuthenticationDoesNotReplaceSavedDash() {
        val saved="RE_SAVED_240921"
        app.savePairedDash(saved)
        val executor=Executors.newSingleThreadExecutor()
        val callback=startPairing()
        try {
            fixture().use { dash ->
                val ready=executor.submit { answerAuthentication(dash,accepted=false) }
                callback.onAvailable(selected)
                callback.onCapabilitiesChanged(selected,capabilities(ssid))
                callback.onLinkPropertiesChanged(selected,links())
                await { ready.isDone && shadowOf(controller.get()).isStoppedBySelf }
                ready.get(1,TimeUnit.SECONDS)
                assertEquals(saved,app.pairedDash.value)
                assertTrue(app.session.value.message.contains("Could not pair"))
            }
        } finally { executor.shutdownNow() }
    }

    @Test fun cancellationReleasesDiscoveryAndDoesNotRememberUnverifiedNetwork() {
        val callback=startPairing()
        callback.onAvailable(selected)
        callback.onCapabilitiesChanged(selected,capabilities(ssid))
        main.idle()
        destroy()
        callback.onLinkPropertiesChanged(selected,links())
        main.idle()
        assertNull(app.pairedDash.value)
        assertTrue(manager.networkCallbacks.isEmpty())
    }

    @Test fun savedSsidConnectsExactlyWithWifiCapabilities() = runBlocking {
        DashboardWifi(app,app.recorder).use { wifi ->
            val link=async(start=CoroutineStart.UNDISPATCHED) { wifi.connect(ssid,TRIPPER_FACTORY_PASSPHRASE) {} }
            val callback=manager.networkCallbacks.single()
            callback.onAvailable(selected)
            callback.onLinkPropertiesChanged(selected,links())
            callback.onCapabilitiesChanged(selected,capabilities(ssid))
            assertEquals(ssid,link.await().ssid)
        }
        assertTrue(manager.networkCallbacks.isEmpty())
    }

    private fun startPairing(): ConnectivityManager.NetworkCallback {
        controller.get().onStartCommand(Intent(app,RideService::class.java).setAction(RideService.PAIR),0,1)
        main.idle()
        return manager.networkCallbacks.single { it.javaClass.name.startsWith(DashboardWifi::class.java.name+"$") }
    }

    private fun capabilities(name: String): NetworkCapabilities {
        val info=ShadowWifiInfo.newInstance().also { shadowOf(it).setSSID(name) }
        return ShadowNetworkCapabilities.newInstance().also {
            shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            shadowOf(it).setTransportInfo(info)
        }
    }

    private fun links()=LinkProperties().apply {
        val address=ReflectionHelpers.callConstructor(LinkAddress::class.java,
            ClassParameter.from(InetAddress::class.java,loopback),ClassParameter.from(Int::class.javaPrimitiveType!!,32))
        ReflectionHelpers.callInstanceMethod<Boolean>(this,"addLinkAddress",ClassParameter.from(LinkAddress::class.java,address))
    }

    private fun fixture()=DatagramSocket(null).apply {
        reuseAddress=true
        bind(InetSocketAddress(loopback,2000))
        soTimeout=4000
    }

    private fun answerAuthentication(dash: DatagramSocket, accepted: Boolean) {
        val keys=KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
        fun read(): Segment {
            while (true) {
                val packet=DatagramPacket(ByteArray(2048),2048)
                dash.receive(packet)
                ControlCodec.decode(packet.data.copyOf(packet.length)).firstOrNull { it.type==8 }?.let { return it }
            }
        }
        fun send(segments: List<Segment>) {
            val bytes=ControlCodec.encode(segments,0)
            dash.send(DatagramPacket(bytes,bytes.size,loopback,2002))
        }
        assertEquals(4,read().subtype)
        val public=keys.public as RSAPublicKey
        send(listOf(Segment(7,0,public.modulus.toByteArray()),Segment(7,3,public.publicExponent.toByteArray())))
        val wrapped=read()
        assertEquals(0,wrapped.subtype)
        val cipher=Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.DECRYPT_MODE,keys.private) }
        val payload=cipher.doFinal(wrapped.payload)
        assertEquals(ssid.toByteArray().size+32,payload.size)
        assertArrayEquals(ssid.toByteArray(),payload.copyOf(ssid.toByteArray().size))
        send(listOf(Segment(7,1,byteArrayOf(if(accepted) 1 else 0))))
    }

    private fun await(predicate: () -> Boolean) {
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(6)
        while(!predicate() && System.nanoTime()<deadline) { main.idle();Thread.sleep(10) }
        assertTrue("Timed out in ${app.session.value.phase}",predicate())
    }

    private fun destroy() { controller.destroy();destroyed=true }
}
