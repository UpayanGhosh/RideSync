package app.ridesync

import android.app.Application
import app.ridesync.core.ControlCodec
import app.ridesync.diagnostics.FlightRecorder
import app.ridesync.tft.DashboardNetwork
import app.ridesync.tft.DashboardSession
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import kotlinx.coroutines.*
import app.ridesync.core.Segment
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.SocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=Application::class)
class DashboardProjectionTest {
    private lateinit var receiver: DatagramSocket
    private lateinit var session: DashboardSession

    @Before fun connectLocalDashboardFixture() {
        val loopback=InetAddress.getByName("127.0.0.1") as Inet4Address
        receiver=DatagramSocket(null).apply {
            reuseAddress=true;bind(InetSocketAddress(loopback,2000));soTimeout=2000
        }
        val link=DashboardNetwork(ShadowNetwork.newInstance(17),loopback,loopback,8,"RE_TEST_240923")
        session=DashboardSession(link,FlightRecorder(RuntimeEnvironment.getApplication()))
    }

    @After fun closeFixture() {
        if(::session.isInitialized) session.close()
        if(::receiver.isInitialized) receiver.close()
    }

    private fun packet(): ByteArray {
        val bytes=ByteArray(8192)
        val packet=DatagramPacket(bytes,bytes.size)
        receiver.receive(packet)
        return bytes.copyOf(packet.length)
    }

    private fun signals(bytes: ByteArray)=ControlCodec.decode(bytes).filter { it.type!=2 }

    @Test fun observedWireVectorsIdentifyTheProjectionPair() {
        fun decode(hex: String)=signals(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()).single()
        val ready=decode("0016000200000000020100054B314720000556000155")
        val enabled=decode("0016000200000000020100054B314720000605000155")
        assertEquals(5,ready.type);assertEquals(86,ready.subtype)
        assertEquals(6,enabled.type);assertEquals(5,enabled.subtype)
        assertArrayEquals(byteArrayOf(0x55),ready.payload)
        assertArrayEquals(byteArrayOf(0x55),enabled.payload)
    }

    @Test fun startEmitsReadyBeforeAnyProjectionEnableAndStopDisablesIt() {
        session.startProjection()
        val packets=List(10) { packet() }
        val commands=packets.flatMap(::signals)
        val ready=commands.indexOfFirst { it.type==5 && it.subtype==86 }
        val enabled=commands.indexOfFirst { it.type==6 && it.subtype==5 && it.u8()==0x55 }
        assertTrue("Frame readiness must precede projection enable, including route-card flags",ready>=0 && enabled>ready)
        assertArrayEquals(byteArrayOf(0x55),commands[ready].payload)
        assertArrayEquals(byteArrayOf(0x55),commands[enabled].payload)
        assertEquals((0 until 10).toList(),packets.map { it[16].toInt() and 255 })
        session.close()
        val stopped=signals(packet()).single()
        val disabled=signals(packet()).single()
        assertEquals(5,stopped.type);assertEquals(86,stopped.subtype)
        assertEquals(6,disabled.type);assertEquals(5,disabled.subtype)
        assertArrayEquals(byteArrayOf(0xaa.toByte()),stopped.payload)
        assertArrayEquals(byteArrayOf(0xaa.toByte()),disabled.payload)
    }

    @Test fun stressRepeatedProjectionStartsPreserveOrderingAndSequenceWrap() {
        var expectedSequence=0
        repeat(3) { cycle ->
            session.startProjection()
            val packets=List(10) { packet() }
            packets.forEach {
                assertEquals(expectedSequence,it[16].toInt() and 255)
                expectedSequence=(expectedSequence+1) and 255
            }
            val commands=packets.flatMap(::signals)
            val ready=commands.indexOfFirst { it.type==5 && it.subtype==86 }
            val enabled=commands.indexOfFirst { it.type==6 && it.subtype==5 && it.u8()==0x55 }
            assertTrue("Incorrect start ordering at cycle $cycle",ready>=0 && enabled>ready)
        }
        println("Projection signaling stress: 3 start sequences, 30 local UDP datagrams, sequence wrap verified; no TFT exercised")
    }

    @Test fun failedEnableAttemptStillSendsStopAndDisableOnClose() {
        val sent=mutableListOf<ByteArray>()
        val failing=object : DatagramSocket(null as SocketAddress?) {
            var attempts=0
            override fun send(packet: DatagramPacket) {
                attempts++
                if(attempts==4) throw SocketException("Synthetic projection-enable send failure")
                sent+=packet.data.copyOfRange(packet.offset,packet.offset+packet.length)
            }
        }
        val field=DashboardSession::class.java.getDeclaredField("control").apply { isAccessible=true }
        (field.get(session) as DatagramSocket).close()
        field.set(session,failing)
        assertThrows(SocketException::class.java) { session.startProjection() }
        session.close()
        val cleanup=sent.flatMap(::signals).takeLast(2)
        assertEquals(5,cleanup[0].type);assertEquals(86,cleanup[0].subtype)
        assertEquals(6,cleanup[1].type);assertEquals(5,cleanup[1].subtype)
        cleanup.forEach { assertArrayEquals(byteArrayOf(0xaa.toByte()),it.payload) }
    }

    @Test fun monitorRepliesToFrameAndButtonOverUdp() = runBlocking {
        val buttons=java.util.concurrent.LinkedBlockingQueue<Int>()
        session.onButton={ buttons.offer(it) }
        val job=launch(Dispatchers.IO) { session.monitor() }
        try {
            val incoming=ControlCodec.encode(listOf(Segment(9,4,byteArrayOf(0x55)),Segment(9,0,byteArrayOf(9))),0)
            receiver.send(DatagramPacket(incoming,incoming.size,InetAddress.getByName("127.0.0.1"),2002))
            val replies=List(2) { signals(packet()).single() }
            assertTrue(replies.any { it.type==6 && it.subtype==0x12 && it.u8()==0x55 })
            assertTrue(replies.any { it.type==6 && it.subtype==0x80 && it.u8()==9 })
            assertEquals(9,buttons.poll(2,java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(1L,session.acksFrame.get())
            val prefixed=ControlCodec.encode(listOf(Segment(9,6,byteArrayOf(0x55)),Segment(9,0,byteArrayOf(1,0x15))),1)
            receiver.send(DatagramPacket(prefixed,prefixed.size,InetAddress.getByName("127.0.0.1"),2002))
            val next=List(2) { signals(packet()).single() }
            assertTrue(next.any { it.type==6 && it.subtype==0x11 && it.u8()==0x55 })
            assertTrue(next.any { it.type==6 && it.subtype==0x80 && it.u8()==0x15 })
            assertEquals(0x15,buttons.poll(2,java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(1L,session.acksKey.get())
        } finally { session.close(); job.cancelAndJoin() }
    }

    @Test fun monitorTimesOutAfterAcknowledgedLinkStopsReceiving() = runBlocking {
        val job=async(Dispatchers.IO) { runCatching { session.monitor() }.exceptionOrNull() }
        try {
            val incoming=ControlCodec.encode(listOf(Segment(9,6,byteArrayOf(0x55))),0)
            receiver.send(DatagramPacket(incoming,incoming.size,InetAddress.getByName("127.0.0.1"),2002))
            assertEquals(0x11,signals(packet()).single().subtype)
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(7))
            val failure=withTimeout(3000) { job.await() }
            assertTrue(failure is java.io.IOException)
            assertEquals("Dash RX watchdog timeout",failure?.message)
        } finally { session.close(); job.cancelAndJoin() }
    }
}
