package app.ridesync

import android.app.Application
import android.os.Looper
import app.ridesync.core.ControlCodec
import app.ridesync.diagnostics.FlightRecorder
import app.ridesync.tft.DashboardNetwork
import app.ridesync.tft.DashboardRecoveryExhausted
import app.ridesync.tft.DashboardSession
import app.ridesync.tft.keepDashboardConnected
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=Application::class)
class DashboardRecoveryTest {
    private val main get()=shadowOf(Looper.getMainLooper())
    private val scope=CoroutineScope(Job()+Dispatchers.Main)
    private val retries=mutableListOf<Int>()
    private val lost=Channel<IOException>(Channel.CONFLATED)
    private var terminal: Throwable?=null

    @After fun stop() { scope.cancel();main.idle() }

    @Test fun firstConnectionFailureReturnsWithoutRetrying() {
        val problem=IOException("Initial Wi-Fi request refused")
        var attempts=0
        start { _,_ -> attempts++;throw problem }
        advance(120_000)
        assertEquals(1,attempts)
        assertSame(problem,terminal)
        assertTrue(retries.isEmpty())
    }

    @Test fun flappingProjectionExhaustsThreeRetriesAtTwoFourAndEightSeconds() {
        var attempts=0
        start { reconnecting,streaming ->
            assertEquals(attempts!=0,reconnecting)
            attempts++
            streaming()
            throw IOException("Simulated flapping network")
        }
        advance(1999);assertEquals(1,attempts)
        advance(1);assertEquals(2,attempts)
        advance(3999);assertEquals(2,attempts)
        advance(1);assertEquals(3,attempts)
        advance(7999);assertEquals(3,attempts)
        advance(1);assertEquals(4,attempts)
        assertEquals(listOf(1,2,3),retries)
        assertTrue(terminal is DashboardRecoveryExhausted)
        advance(120_000);assertEquals(4,attempts)
    }

    @Test fun closesOldUdpProjectionAndCreatesFreshProjectionAfterWifiReturns() {
        val loopback=InetAddress.getByName("127.0.0.1") as Inet4Address
        val log=FlightRecorder(RuntimeEnvironment.getApplication())
        DatagramSocket(null).use { receiver ->
            receiver.reuseAddress=true
            receiver.bind(InetSocketAddress(loopback,2000))
            receiver.soTimeout=1000
            var opened=0
            val job=start { _,streaming ->
                opened++
                val link=DashboardNetwork(ShadowNetwork.newInstance(opened),loopback,loopback,8,"RE_TEST_240923")
                DashboardSession(link,log).use { projection ->
                    projection.startProjection()
                    streaming()
                    throw lost.receive()
                }
            }
            fun packets(count:Int)=List(count) {
                val packet=DatagramPacket(ByteArray(2048),2048)
                receiver.receive(packet)
                packet.data.copyOf(packet.length)
            }
            val before=packets(10)
            disconnect()
            val stopped=packets(2).flatMap(ControlCodec::decode).filter { it.type!=2 }
            assertEquals(listOf(5 to 86,6 to 5),stopped.map { it.type to it.subtype })
            stopped.forEach { assertArrayEquals(byteArrayOf(0xaa.toByte()),it.payload) }
            advance(2000)
            val after=packets(10)
            assertEquals(2,opened)
            before.zip(after).forEach { (first,second)->assertArrayEquals(first,second) }
            disconnect()
            job.cancel();main.idle();advance(120_000)
            assertEquals(2,opened)
        }
    }

    @Test fun stressStableStreamingResetsRecoveryBudgetForLaterOutages() {
        var attempts=0
        start { _,streaming ->
            attempts++
            streaming()
            throw lost.receive()
        }
        repeat(100) {
            advance(30_000);disconnect()
            advance(1999);assertEquals(it+1,attempts)
            advance(1);assertEquals(it+2,attempts)
        }
        assertEquals(List(100) { 1 },retries)
        assertNull(terminal)
    }

    private fun start(attempt: suspend (Boolean,()->Unit)->Nothing):Job = scope.launch {
        try { keepDashboardConnected(onRetry={ count,_->retries+=count },attempt=attempt) }
        catch(error: Exception) { terminal=error }
    }.also { main.idle() }

    private fun disconnect() { assertTrue(lost.trySend(IOException("Simulated Wi-Fi loss")).isSuccess);main.idle() }
    private fun advance(ms:Long) { main.idleFor(Duration.ofMillis(ms)) }
}
