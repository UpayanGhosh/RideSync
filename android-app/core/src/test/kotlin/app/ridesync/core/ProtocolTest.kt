package app.ridesync.core

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class ProtocolTest {
    @Test fun authWrapsOnlyUserSsidAndFreshSessionKey() {
        val generator=java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }
        val pair=generator.generateKeyPair()
        val public=pair.public as java.security.interfaces.RSAPublicKey
        fun unwrap():ByteArray {
            val ciphertext=DashboardAuth.response("TestDash",public.modulus.toByteArray(),public.publicExponent.toByteArray())
            assertEquals(128,ciphertext.size)
            return javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding").run {
                init(javax.crypto.Cipher.DECRYPT_MODE,pair.private);doFinal(ciphertext)
            }
        }
        val first=unwrap();val second=unwrap()
        assertEquals(8+32,first.size)
        assertEquals("TestDash",first.copyOfRange(0,8).toString(Charsets.UTF_8))
        assertFalse(first.copyOfRange(8,40).contentEquals(second.copyOfRange(8,40)))
        assertThrows(IllegalArgumentException::class.java) { DashboardAuth.response("TestDash",byteArrayOf(3),byteArrayOf(3)) }
    }
    @Test fun observedAuthVector() {
        val bytes = ControlCodec.encode(listOf(Segment(8, 4, byteArrayOf(1))), 0)
        assertEquals("0016000200000000020100054b314720000804000101", bytes.joinToString("") { "%02x".format(it) })
        assertEquals(8, ControlCodec.decode(bytes).last().type)
    }
    @Test fun acceptsIncomingWithoutIdentity() {
        val packet = byteArrayOf(0,13,0,1,0,0,0,0,7,1,0,1,1)
        assertArrayEquals(byteArrayOf(1), ControlCodec.decode(packet).single().payload)
    }
    @Test fun rejectsMalformedControl() {
        val good = ControlCodec.encode(listOf(Segment(8,4,byteArrayOf(1))),255)
        listOf(good.dropLast(1).toByteArray(),good.copyOf().also { it[3]=99 }).forEach {
            assertThrows(IllegalArgumentException::class.java) { ControlCodec.decode(it) }
        }
        assertEquals(255, good[16].toInt() and 255)
    }
    @Test fun acceptsFirmwareHeaderAndTrailingBytes() {
        val packet=ControlCodec.encode(listOf(Segment(9,4,byteArrayOf(0x55))),0)
        packet[4]=1; packet[7]=2
        assertEquals(0x55,ControlCodec.decode(packet+byteArrayOf(1,2)).last().u8())
    }
    @Test fun repeatedControlMessagesStayBounded() {
        repeat(10000) { i ->
            val fields=DashboardMessages.routeCard(DashboardMessages.NavFields(title="Main",totalDist=i,eta="1234"),true)
            val result=ControlCodec.decode(ControlCodec.encode(fields,i and 255))
            assertEquals(0x55,result.single { it.type==6 && it.subtype==5 }.u8())
        }
    }
    @Test fun activeNavigationCarriesTurnDistanceInObservedField() {
        val nav=DashboardMessages.NavFields(glyph=4,turnDist=1234,turnUnit=0x30,totalDist=100)
        val values=ControlCodec.decode(ControlCodec.encode(DashboardMessages.activeNav(nav),0))
        assertArrayEquals(byteArrayOf(0x04,0xd2.toByte()),values.single { it.type==5 && it.subtype==4 }.payload)
        assertEquals(0x30,values.single { it.type==5 && it.subtype==6 }.u8())
        assertFalse(DashboardMessages.routeCard(nav,true).any { it.type==5 && it.subtype==4 })
    }
    @Test fun annexBAndAvccNormalize() {
        val nals = listOf(byteArrayOf(0x67,2),byteArrayOf(0x65,3,4))
        val annex = byteArrayOf(0,0,0,1)+nals[0]+byteArrayOf(0,0,1)+nals[1]
        val avcc = ByteBuffer.allocate(13).putInt(2).put(nals[0]).putInt(3).put(nals[1]).array()
        listOf(annex,avcc).forEach { bytes ->
            val decoded=Avc.nals(bytes); assertEquals(2,decoded.size); nals.indices.forEach { assertArrayEquals(nals[it], decoded[it]) }
        }
        assertThrows(IllegalArgumentException::class.java) { Avc.nals(byteArrayOf(0,0,0,99,0x65)) }
    }
    @Test fun fuaReassemblesAndMarksOnlyLastPacket() {
        val nal = ByteArray(5000) { (it % 127).toByte() }.also { it[0]=0x65 }
        val packets = RtpPacketizer(42,65535).accessUnit(listOf(byteArrayOf(0x67,1),nal),1_000_000)
        assertTrue(packets.all { it.size <= 1372 })
        assertEquals(65535,ByteBuffer.wrap(packets.first(),2,2).short.toInt() and 65535)
        assertEquals(0,ByteBuffer.wrap(packets[1],2,2).short.toInt() and 65535)
        assertEquals(90000,ByteBuffer.wrap(packets.last(),4,4).int)
        assertTrue(packets.dropLast(1).all { it[1].toInt() and 128 == 0 })
        assertEquals(128,packets.last()[1].toInt() and 128)
        val fragments=packets.drop(1)
        assertEquals(128,fragments.first()[13].toInt() and 128)
        assertEquals(64,fragments.last()[13].toInt() and 64)
        assertArrayEquals(nal, byteArrayOf(0x65)+fragments.flatMap { it.drop(14) }.toByteArray())
    }
}
