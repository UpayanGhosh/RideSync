package app.ridesync.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class Segment(val type: Int, val subtype: Int, val payload: ByteArray) {
    init { require(type in 0..255 && subtype in 0..255 && payload.size <= 65535) }
    fun u8(): Int? = payload.firstOrNull()?.toInt()?.and(255)
}
object ControlCodec {
    fun encode(segments: List<Segment>, sequence: Int): ByteArray {
        require(sequence in 0..255)
        val all = listOf(Segment(2, 1, byteArrayOf(0x4b, 0x31, 0x47, 0x20, sequence.toByte()))) + segments
        val length = 8 + all.sumOf { 4 + it.payload.size }
        require(length <= 65507 && all.size <= 256)
        return ByteBuffer.allocate(length).order(ByteOrder.BIG_ENDIAN).apply {
            putShort(length.toShort()); putShort(all.size.toShort()); putInt(0)
            all.forEach { put(it.type.toByte()); put(it.subtype.toByte()); putShort(it.payload.size.toShort()); put(it.payload) }
        }.array()
    }
    fun decode(packet: ByteArray): List<Segment> {
        require(packet.size in 8..65507) { "Invalid control datagram size" }
        val b = ByteBuffer.wrap(packet).order(ByteOrder.BIG_ENDIAN)
        val declared = b.short.toInt() and 65535
        require(declared in 8..packet.size) { "Control length mismatch" }
        b.limit(declared)
        val count = b.short.toInt() and 65535
        require(count <= 256 && count <= (declared - 8) / 4) { "Invalid segment count" }
        b.int // Dash firmware uses these header bytes.
        val result = List(count) {
            require(b.remaining() >= 4) { "Truncated TLV" }
            val type = b.get().toInt() and 255; val sub = b.get().toInt() and 255
            val size = b.short.toInt() and 65535
            Segment(type, sub, ByteArray(minOf(size, b.remaining())).also(b::get))
        }
        return result
    }
}
