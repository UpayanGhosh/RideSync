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
data class EndpointConfig(val ctrlHost:String="192.168.1.255", val ctrlPort:Int=2000, val rtpHost:String="192.168.1.1", val rtpPort:Int=5000, val testMode:Boolean=false)
data class DashboardStatus(val batteryPct:Int=0,val charging:Boolean=false,val signal:Boolean=false,val gpsFix:Boolean=false,val tempC:Int=25,val headingDeg:Int=0,val caller:String?=null,val media:DashboardMedia?=null)
data class DashboardMedia(val title:String,val album:String,val artist:String,val playing:Boolean)
class DashboardSession(private val link:DashboardNetwork?,private val log:FlightRecorder, private val endpoint:EndpointConfig=EndpointConfig(), var onButton:(Int)->Unit={}, var onKeyframeRequested:()->Unit={}):AutoCloseable {
    private val control=DatagramSocket(null)
    private val receive=DatagramSocket(null)
    private val video=DatagramSocket(null)
    private val rtp=RtpPacketizer(SecureRandom().nextInt(),SecureRandom().nextInt(65536), tripper=true)
    private var sequence=0
    @Volatile private var projected=false
    @Volatile private var closed=false
    @Volatile var packets=0L
        private set
    val ssid get() = link?.ssid ?: "simulator"
    val bssid get() = link?.bssid
    val acksKey = java.util.concurrent.atomic.AtomicLong()
    val acksFrame = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var firstAckMs=-1L
    @Volatile private var lastRxMs=0L
    @Volatile var navSupplier:()->DashboardMessages.NavFields = { DashboardMessages.NavFields(title="RideSync") }
    @Volatile var statusSupplier:()->DashboardStatus = { DashboardStatus() }
    init {
        try {
            control.reuseAddress=true;control.broadcast=true;control.bind(InetSocketAddress(2000));link?.network?.bindSocket(control)
            receive.reuseAddress=true;receive.bind(InetSocketAddress(2002));link?.network?.bindSocket(receive);receive.soTimeout=50
            video.bind(InetSocketAddress(0));link?.network?.bindSocket(video)
            log.event("dashboard.sockets_bound",mapOf("network" to link?.network?.networkHandle,"host" to "192.168.1.1","port" to 5000))
        } catch(t:Throwable) { close();throw t }
    }
    @Synchronized private fun send(type:Int,sub:Int,payload:ByteArray) = send(listOf(Segment(type,sub,payload)))
    @Synchronized private fun send(fields:List<Segment>) {
        if(closed) throw SocketException("Dashboard session closed")
        val bytes=ControlCodec.encode(fields,sequence)
        sequence=(sequence+1) and 255
        control.send(DatagramPacket(bytes,bytes.size,if(endpoint.testMode) InetAddress.getByName(endpoint.ctrlHost) else requireNotNull(link).broadcast,endpoint.ctrlPort))
        log.event("control.sent",mapOf("count" to fields.size))
    }
    private fun routeCard(on:Boolean=true) = send(DashboardMessages.routeCard(navSupplier(),on))
    private fun read():List<Segment> {
        val buffer=ByteArray(8192);val packet=DatagramPacket(buffer,buffer.size)
        receive.receive(packet)
        // Only accept packets from the selected dashboard subnet; no key/packet payload logging.
        val ip=packet.address.address
        require(ip.size==4) { "Unexpected control address family" }
        val mask=if(link == null || link.prefixLength==0) 0 else -1 shl (32-link.prefixLength)
        val remote=java.nio.ByteBuffer.wrap(ip).int
        val local=link?.let { java.nio.ByteBuffer.wrap(it.local.address).int } ?: 0
        require(if(endpoint.testMode) packet.address.isLoopbackAddress else (remote and mask)==(local and mask)) { "Unexpected control source" }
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
                if(encrypted==null) { DashboardMessages.startBurst("RideSync").forEach { send(it); delay(20) } } else send(8,0,encrypted!!)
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
    fun startProjection() {
        projected=true
        send(DashboardMessages.navContext()); Thread.sleep(40)
        send(DashboardMessages.emptyLists()); Thread.sleep(40)
        repeat(4) { routeCard(false); Thread.sleep(if(it==0) 100 else 500) }
        send(DashboardMessages.projectionFrame()); Thread.sleep(60)
        send(DashboardMessages.navPlaceholder()); send(DashboardMessages.navStart()); routeCard(true)
        rtp.waitForKeyframe(); onKeyframeRequested()
        log.event("projection.requested",mapOf("status" to "candidate_sequence_unverified"),true)
    }
    fun sendAccessUnit(nals:List<ByteArray>,timeUs:Long) {
        val host=InetAddress.getByName(endpoint.rtpHost)
        rtp.accessUnit(nals,timeUs).forEach { bytes -> video.send(DatagramPacket(bytes,bytes.size,host,endpoint.rtpPort));packets++ }
    }
    suspend fun monitor():Unit = withContext(Dispatchers.IO) {
        var nextTick=android.os.SystemClock.elapsedRealtime()
        var tick=0
        var lastMedia:DashboardMedia?=null
        var hadMedia=false
        while(currentCoroutineContext().isActive && !closed) {
            val now=android.os.SystemClock.elapsedRealtime()
            if(projected && now>=nextTick) {
                send(DashboardMessages.projectionFrame()); tick++
                if(tick%4==0) {
                    val nav=navSupplier()
                    send(DashboardMessages.routeCard(nav,true))
                    if(nav.glyph != 0xff) send(DashboardMessages.activeNav(nav))
                    val status=statusSupplier()
                    send(DashboardMessages.heartbeat(status.batteryPct,status.charging,status.signal,status.gpsFix,status.tempC,status.headingDeg))
                    send(status.caller?.let(DashboardMessages::callNotify) ?: DashboardMessages.callClear())
                    if(status.media != lastMedia || tick%20==0 || !hadMedia) {
                        val media=status.media
                        send(DashboardMessages.musicActive(media!=null))
                        if(media!=null) { send(DashboardMessages.musicPlaying(media.playing));send(DashboardMessages.nowPlaying(media.title,media.album,media.artist)) }
                        lastMedia=media;hadMedia=true
                    }
                }
                if(tick%120==0) send(DashboardMessages.time())
                nextTick=now+250
            }
            if(firstAckMs>=0 && now-lastRxMs>6000) throw java.io.IOException("Dash RX watchdog timeout")
            try {
                val incoming=read(); lastRxMs=android.os.SystemClock.elapsedRealtime()
                incoming.forEach { part ->
                    if(part.type==9) when(part.subtype) {
                        6 -> if(part.u8()==0x55) { acksKey.incrementAndGet(); if(firstAckMs<0L) firstAckMs=lastRxMs; send(DashboardMessages.ackKeyframe()) }
                        4 -> if(part.u8()==0x55) { acksFrame.incrementAndGet(); if(firstAckMs<0L) firstAckMs=lastRxMs; send(DashboardMessages.ackFrame()) }
                        0 -> part.payload.lastOrNull()?.toInt()?.and(255)?.let { send(DashboardMessages.buttonAck(it)); onButton(it) }
                    }
                }
            } catch(_:SocketTimeoutException) { }
            catch(e:SocketException) { if (!closed) throw e }
            catch(e:IllegalArgumentException) { log.error("control.decode",e) }
        }
    }

    @Synchronized override fun close() {
        if(closed) return
        if(projected) { runCatching { send(5,86,byteArrayOf(0xaa.toByte()));send(6,5,byteArrayOf(0xaa.toByte())) } }
        projected=false;closed=true;control.close();receive.close();video.close()
    }
}
