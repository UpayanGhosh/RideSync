package app.ridesync.core

import org.junit.Assert.*
import org.junit.Test

class AvcRtpTripperTest {
    @Test fun gateCachesAndNormalizesParametersAndFragments() {
        val rtp = RtpPacketizer(1, tripper = true)
        val sps = byteArrayOf(0x67, 0x42, 0x40, 0x29)
        val pps = byteArrayOf(0x68, 1)
        assertTrue(rtp.accessUnit(listOf(sps, pps, byteArrayOf(6), byteArrayOf(9), byteArrayOf(0x41, 2)), 0).isEmpty())
        val idr = ByteArray(3000) { 3 }.also { it[0] = 0x65 }
        val packets = rtp.accessUnit(listOf(idr), 1000)
        assertTrue(packets.size > 1)
        assertTrue(packets.all { it.size <= 1392 })
        assertEquals(0, packets.first()[13].toInt() and 0x40)
        assertEquals(0x80, packets.first()[13].toInt() and 0x80)
        val reconstructed = byteArrayOf(0x67) + packets.flatMap { it.copyOfRange(14, it.size).toList() }.toByteArray()
        assertArrayEquals(byteArrayOf(0x67, 0x42, 0, 0x29) + byteArrayOf(0, 0, 0, 1) + pps + byteArrayOf(0, 0, 0, 1) + idr, reconstructed)
        assertEquals(0x40, packets.last()[13].toInt() and 0x40)
        assertEquals(1L, rtp.keyframes.get())
        rtp.waitForKeyframe()
        assertTrue(rtp.accessUnit(listOf(byteArrayOf(0x41, 2)), 2000).isEmpty())
        assertEquals(0x40.toByte(), sps[2])
    }
}
