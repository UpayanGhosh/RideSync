package app.ridesync.display

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import app.ridesync.core.Avc
import app.ridesync.diagnostics.FlightRecorder

/** One synchronous render/drain path: no stale-frame queue. Use on a dedicated worker. */
class AvcEncoder(private val log:FlightRecorder,private val onUnit:(List<ByteArray>,Long)->Unit):AutoCloseable {
    private val codec=MediaCodec.createEncoderByType("video/avc")
    private val info=MediaCodec.BufferInfo()
    private var parameters=listOf<ByteArray>()
    private var configured=false
    private var egl:EncoderSurface?=null
    private var surface:android.view.Surface?=null
    fun start() {
        try {
            val format=MediaFormat.createVideoFormat("video/avc",526,300).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE,800_000)
                setInteger(MediaFormat.KEY_FRAME_RATE,4)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
                setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            }
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface=codec.createInputSurface();egl=EncoderSurface(surface!!);codec.start();configured=true
            log.event("encoder.started",mapOf("codec" to codec.name,"width" to 526,"height" to 300,"fps" to 4,"bitrate" to 800_000))
        } catch (t:Throwable) { close();throw t }
    }
    fun render(bitmap:Bitmap) {
        (egl ?: error("Encoder EGL surface missing")).draw(bitmap)
        drain(50_000)
    }
    fun drain(waitUs:Long=0) {
        var wait=waitUs
        while (true) {
            when(val index=codec.dequeueOutputBuffer(info,wait)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format=codec.outputFormat
                    parameters=(0..1).mapNotNull { i -> format.getByteBuffer("csd-$i")?.duplicate()?.let { b -> ByteArray(b.remaining()).also(b::get) } }.flatMap(Avc::nals)
                    log.event("encoder.format_changed",mapOf("count" to parameters.size))
                }
                else -> if(index>=0) {
                    try {
                        if(info.size>0) {
                            val buffer=codec.getOutputBuffer(index) ?: error("Missing codec buffer")
                            buffer.position(info.offset);buffer.limit(info.offset+info.size)
                            val nals=Avc.nals(ByteArray(info.size).also(buffer::get))
                            if(info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                parameters=nals.filter { (it[0].toInt() and 31) in setOf(7,8) }
                            } else {
                                val idr=nals.any { (it[0].toInt() and 31)==5 }
                                val types=nals.map { it[0].toInt() and 31 }.toSet()
                                val prefix=if(idr) parameters.filter { (it[0].toInt() and 31) !in types } else emptyList()
                                onUnit(prefix+nals,info.presentationTimeUs)
                            }
                        }
                    } finally { codec.releaseOutputBuffer(index,false) }
                }
            }
            wait=0
        }
    }
    override fun close() {
        runCatching { egl?.close() };egl=null
        if(configured) runCatching { codec.stop() }
        configured=false;runCatching { surface?.release() };surface=null;runCatching { codec.release() }
    }
}
