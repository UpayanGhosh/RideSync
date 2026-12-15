package app.ridesync.core

import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

/** Normalize Android AVC buffers without assuming one NAL per codec buffer. */
object Avc {
    fun nals(bytes: ByteArray): List<ByteArray> {
        if (bytes.isEmpty()) return emptyList()
        fun start(i: Int): Int = when {
            i + 4 <= bytes.size && bytes[i] == 0.toByte() && bytes[i+1] == 0.toByte() && bytes[i+2] == 0.toByte() && bytes[i+3] == 1.toByte() -> 4
            i + 3 <= bytes.size && bytes[i] == 0.toByte() && bytes[i+1] == 0.toByte() && bytes[i+2] == 1.toByte() -> 3
            else -> 0
        }
        if (start(0) > 0) {
            val out = mutableListOf<ByteArray>(); var begin = start(0); var i = begin
            while (i < bytes.size) {
                val size = start(i)
                if (size > 0) { if (i > begin) out += bytes.copyOfRange(begin, i); begin = i + size; i = begin } else i++
            }
            if (begin < bytes.size) out += bytes.copyOfRange(begin, bytes.size)
            return out
        }
        // Android AVC's standard four-byte length prefixes. Reject malformed buffers.
        val b = ByteBuffer.wrap(bytes); val out = mutableListOf<ByteArray>()
        while (b.remaining() >= 4) {
            val count = b.int
            require(count > 0 && count <= b.remaining()) { "Invalid AVC NAL length" }
            out += ByteArray(count).also(b::get)
        }
        require(!b.hasRemaining() && out.isNotEmpty()) { "Unsupported AVC buffer framing" }
        return out
    }
}

/** RFC 6184 packetization, with the observed Tripper research payload limits. */
class RtpPacketizer(private val ssrc: Int, initialSequence: Int = 0, private val tripper: Boolean = false) {
    val frames = AtomicLong()
    val keyframes = AtomicLong()
    val packets = AtomicLong()
    val bytes = AtomicLong()
    @Volatile private var waitKey = tripper
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    fun waitForKeyframe() { waitKey = true }
    private var sequence = initialSequence and 65535
    private fun packet(payload: ByteArray, timestamp: Long, marker: Boolean): ByteArray =
        ByteBuffer.allocate(12 + payload.size).apply {
            packets.incrementAndGet(); bytes.addAndGet((12 + payload.size).toLong())
            put(0x80.toByte()); put((96 or if (marker) 128 else 0).toByte())
            putShort(sequence.toShort()); sequence = (sequence + 1) and 65535
            putInt(timestamp.toInt()); putInt(ssrc); put(payload)
        }.array()
    fun accessUnit(nals: List<ByteArray>, presentationTimeUs: Long): List<ByteArray> {
        val timestamp = presentationTimeUs * 90 / 1000
        val filtered = if (tripper) {
            val out = mutableListOf<ByteArray>()
            nals.forEach { nal ->
                require(nal.isNotEmpty() && nal[0].toInt() and 0x80 == 0)
                when (nal[0].toInt() and 31) {
                    7 -> { sps = nal.copyOf().also { if (it.size >= 4 && it[1] == 0x42.toByte() && it[3] == 0x29.toByte()) it[2] = 0 }; }
                    8 -> pps = nal.copyOf()
                    6, 9 -> Unit
                    5 -> {
                        val a = sps; val b = pps
                        if (a != null && b != null) out += a + byteArrayOf(0, 0, 0, 1) + b + byteArrayOf(0, 0, 0, 1) + nal
                        else out += nal
                        waitKey = false
                    }
                    else -> if (!waitKey) out += nal
                }
            }
            out
        } else nals
        if (filtered.isEmpty()) return emptyList()
        frames.incrementAndGet()
        if (nals.any { it.isNotEmpty() && it[0].toInt() and 31 == 5 }) keyframes.incrementAndGet()
        return buildList {
            filtered.forEachIndexed { index, nal ->
                require(nal.isNotEmpty() && nal[0].toInt() and 0x80 == 0)
                val lastNal = index == filtered.lastIndex
                if (nal.size <= if (tripper) 1380 else 1358) add(packet(nal, timestamp, lastNal))
                else {
                    val header = nal[0].toInt() and 255
                    var offset = 1
                    while (offset < nal.size) {
                        val end = minOf(offset + if (tripper) 1378 else 1358, nal.size)
                        val first = offset == 1; val last = end == nal.size
                        val payload = ByteArray(end - offset + 2)
                        payload[0] = ((header and 0xe0) or 28).toByte()
                        payload[1] = ((header and 31) or (if (first) 128 else 0) or (if (last) 64 else 0)).toByte()
                        nal.copyInto(payload, 2, offset, end)
                        add(packet(payload, timestamp, lastNal && last)); offset = end
                    }
                }
            }
        }
    }
}
