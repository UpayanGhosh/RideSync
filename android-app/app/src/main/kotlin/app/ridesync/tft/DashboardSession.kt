package app.ridesync.tft

import app.ridesync.core.*
import app.ridesync.diagnostics.FlightRecorder
import kotlinx.coroutines.*
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.SocketException
import java.security.SecureRandom

/** Experimental observed profile. No firmware mutation; no vehicle control commands. */
class DashboardSession(private val link:DashboardNetwork,private val log:FlightRecorder):AutoCloseable {
    private val control=DatagramSocket(null)
    private val receive=DatagramSocket(null)
    private val video=DatagramSocket(null)
    private val rtp=RtpPacketizer(SecureRandom().nextInt(),SecureRandom().nextInt(65536))
    private var sequence=0
    @Volatile private var projected=false
    @Volatile private var closed=false
    @Volatile var packets=0L
        private set
    val ssid get() = link.ssid
    init {
        try {
            control.reuseAddress=true;control.broadcast=true;control.bind(InetSocketAddress(2000));link.network.bindSocket(control)
            receive.reuseAddress=true;receive.bind(InetSocketAddress(2002));link.network.bindSocket(receive);receive.soTimeout=500
            video.bind(InetSocketAddress(0));link.network.bindSocket(video)
            log.event("dashboard.sockets_bound",mapOf("network" to link.network.networkHandle,"host" to "192.168.1.1","port" to 5000))
        } catch(t:Throwable) { close();throw t }
    }
    @Synchronized private fun send(type:Int,sub:Int,payload:ByteArray) {
        if(closed) throw SocketException("Dashboard session closed")
        val bytes=ControlCodec.encode(listOf(Segment(type,sub,payload)),sequence)
        sequence=(sequence+1) and 255
        control.send(DatagramPacket(bytes,bytes.size,link.broadcast,2000))
        log.event("control.sent",mapOf("type" to type,"subtype" to sub,"size" to payload.size))
    }
    @Synchronized private fun routeCard() {
        if(closed) throw SocketException("Dashboard session closed")
        val fields=listOf(Segment(5,1,"RideSync\u0000".toByteArray()),Segment(6,5,byteArrayOf(0x55)),Segment(6,13,byteArrayOf(0xaa.toByte())))
        val bytes=ControlCodec.encode(fields,sequence);sequence=(sequence+1) and 255
        control.send(DatagramPacket(bytes,bytes.size,link.broadcast,2000))
        log.event("control.route_card_sent",mapOf("status" to "reduced_candidate_metadata"))
    }
    private fun read():List<Segment> {
        val buffer=ByteArray(8192);val packet=DatagramPacket(buffer,buffer.size)
        receive.receive(packet)
        // Only accept packets from the selected dashboard subnet; no key/packet payload logging.
        val ip=packet.address.address
        require(ip.size==4) { "Unexpected control address family" }
        val mask=if(link.prefixLength==0) 0 else -1 shl (32-link.prefixLength)
        val remote=java.nio.ByteBuffer.wrap(ip).int
        val local=java.nio.ByteBuffer.wrap(link.local.address).int
        require((remote and mask)==(local and mask)) { "Unexpected control source" }
        return ControlCodec.decode(buffer.copyOf(packet.length)).also { values ->
            values.forEach { log.event("control.received",mapOf("type" to it.type,"subtype" to it.subtype,"size" to it.payload.size)) }
        }
    }
    suspend fun authenticate(ssid:String) = withContext(Dispatchers.IO) {
        var modulus:ByteArray?=null;var exponent:ByteArray?=null;var encrypted:ByteArray?=null
        try {
            repeat(5) { attempt ->
                currentCoroutineContext().ensureActive()
                log.event("auth.attempt",mapOf("attempt" to attempt+1))
                if(encrypted==null) send(8,4,byteArrayOf(1)) else send(8,0,encrypted!!)
                val until=android.os.SystemClock.elapsedRealtime()+3000
                while(android.os.SystemClock.elapsedRealtime()<until && !closed) {
                    currentCoroutineContext().ensureActive()
                    val incoming=try { read() } catch(_:SocketTimeoutException) { continue }
                    incoming.filter { it.type==7 }.forEach { part -> when(part.subtype) {
                        0 -> { require(part.payload.size in 128..129) { "Unsupported modulus length" };modulus=part.payload }
                        3 -> { require(part.payload.size in 1..4);exponent=part.payload }
                        1 -> {
                            require(encrypted!=null) { "Unexpected authentication status" }
                            if(part.payload.contentEquals(byteArrayOf(1))) {
                                log.event("auth.accepted",critical=true);return@withContext
                            } else error("Dashboard rejected authentication")
                        }
                    } }
                    if(encrypted==null && modulus!=null && exponent!=null) {
                        encrypted=DashboardAuth.response(ssid,modulus!!,exponent!!)
                        send(8,0,encrypted!!)
                    }
                }
            }
            error("Dashboard authentication timed out")
        } finally { modulus?.fill(0);exponent?.fill(0);encrypted?.fill(0) }
    }
    @Synchronized fun startProjection() {
        // Independent reduced metadata candidate. No invented maneuver/distance values.
        // Public better-dash research reports route-card refresh and per-frame 0556 liveness;
        // full original metadata and firmware-specific obligations still require bench tests.
        send(6,11,"RideSync\u0000".toByteArray())
        send(6,128,byteArrayOf(0x0b))
        // Observed u6/u7 order: frame readiness, projection enable, then route metadata.
        // Mark the attempt first so close() also disables a partially started projection.
        projected=true
        send(5,86,byteArrayOf(0x55));send(6,5,byteArrayOf(0x55));routeCard()
        log.event("projection.requested",mapOf("status" to "candidate_sequence_unverified"),true)
    }
    fun sendAccessUnit(nals:List<ByteArray>,timeUs:Long) {
        send(5,86,byteArrayOf(0x55))
        val host=InetAddress.getByName("192.168.1.1")
        rtp.accessUnit(nals,timeUs).forEach { bytes -> video.send(DatagramPacket(bytes,bytes.size,host,5000));packets++ }
    }
    suspend fun monitor():Unit = withContext(Dispatchers.IO) {
        var nextCard=android.os.SystemClock.elapsedRealtime()+1000
        while(currentCoroutineContext().isActive && !closed) {
            if(projected && android.os.SystemClock.elapsedRealtime()>=nextCard) { routeCard();nextCard=android.os.SystemClock.elapsedRealtime()+1000 }
            try { read() } catch(_:SocketTimeoutException) { /* No guessed heartbeat traffic. */ }
            catch(e:IllegalArgumentException) { log.error("control.decode",e) }
        }
    }
    @Synchronized override fun close() {
        if(closed) return
        if(projected) { runCatching { send(5,86,byteArrayOf(0xaa.toByte()));send(6,5,byteArrayOf(0xaa.toByte())) } }
        projected=false;closed=true;control.close();receive.close();video.close()
    }
}
