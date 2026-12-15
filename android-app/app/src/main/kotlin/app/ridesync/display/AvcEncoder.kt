package app.ridesync.display

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import android.view.Surface
import app.ridesync.core.Avc
import app.ridesync.diagnostics.FlightRecorder

/** One synchronous render/drain path: no stale-frame queue. Use on a dedicated worker. */
class AvcEncoder(private val log:FlightRecorder,private val onUnit:(List<ByteArray>,Long)->Unit):AutoCloseable {
    private var codec=MediaCodec.createEncoderByType("video/avc")
    private var asyncMode=false
    @Volatile var onError: ((Throwable)->Unit)? = null
    private val closed=AtomicBoolean(false)
    private val failed=AtomicBoolean(false)
    private var callbackThread:HandlerThread?=null
    private var callbackHandler:Handler?=null
    val inputSurface: Surface get() = surface ?: error("Encoder not started")
    private val info=MediaCodec.BufferInfo()
    private var parameters=listOf<ByteArray>()
    private var configured=false
    private var egl:EncoderSurface?=null
    private var surface:android.view.Surface?=null
    fun start(async: Boolean = false) {
        check(!closed.get() && !configured) { "Encoder already started or closed" }
        asyncMode=async
        if(async) {
            callbackThread=HandlerThread("ridesync-avc-callback").apply { start() }
            callbackHandler=Handler(callbackThread!!.looper)
        }
        try {
            fun format(hints:Boolean)=MediaFormat.createVideoFormat("video/avc",526,300).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE,if(async) 540_000 else 800_000)
                setInteger(MediaFormat.KEY_FRAME_RATE,if(async) 12 else 4)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
                setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                if(async) setInteger(MediaFormat.KEY_LEVEL,MediaCodecInfo.CodecProfileLevel.AVCLevel41)
                if(async && hints) {
                    setInteger(MediaFormat.KEY_BITRATE_MODE,MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                    setInteger(MediaFormat.KEY_LATENCY,1)
                    setInteger(MediaFormat.KEY_PRIORITY,0)
                }
            }
            fun configure(hints:Boolean) {
                if(async) codec.setCallback(object:MediaCodec.Callback() {
                    override fun onInputBufferAvailable(codec:MediaCodec,index:Int) = Unit
                    override fun onOutputBufferAvailable(codec:MediaCodec,index:Int,info:MediaCodec.BufferInfo) { if(codec === this@AvcEncoder.codec) callback { output(index,info) } }
                    override fun onOutputFormatChanged(codec:MediaCodec,format:MediaFormat) { if(codec === this@AvcEncoder.codec) callback { outputFormat(format) } }
                    override fun onError(codec:MediaCodec,e:MediaCodec.CodecException) { if(codec === this@AvcEncoder.codec) reportFailure(e) }
                }, callbackHandler)
                codec.configure(format(hints),null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            try { configure(true) } catch (e:Exception) {
                if(!async) throw e
                codec.release(); codec=MediaCodec.createEncoderByType("video/avc"); configure(false)
            }
            surface=codec.createInputSurface()
            if(!async) egl=EncoderSurface(surface!!)
            codec.start();configured=true
            log.event("encoder.started",mapOf("codec" to codec.name,"width" to 526,"height" to 300,"fps" to if(async) 12 else 4,"bitrate" to if(async) 540_000 else 800_000))
        } catch (t:Throwable) { close();throw t }
    }
    fun updateBitrate(fps:Int) {
        codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, (fps.toLong()*45_000).coerceIn(200_000,600_000).toInt()) })
    }
    fun requestKeyframe() {
        codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0) })
    }
    fun render(bitmap:Bitmap) {
        (egl ?: error("Encoder EGL surface missing")).draw(bitmap)
        drain(50_000)
    }
    fun drain(waitUs:Long=0) {
        check(!asyncMode) { "Cannot synchronously drain an async encoder" }
        var wait=waitUs
        while (true) {
            when(val index=codec.dequeueOutputBuffer(info,wait)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outputFormat(codec.outputFormat)
                else -> if(index>=0) output(index,info)

            }
            wait=0
        }
    }
    private fun outputFormat(format:MediaFormat) {
        parameters=(0..1).mapNotNull { i -> format.getByteBuffer("csd-$i")?.duplicate()?.let { b -> ByteArray(b.remaining()).also(b::get) } }.flatMap(Avc::nals)
        log.event("encoder.format_changed",mapOf("count" to parameters.size))
    }
    private fun output(index:Int, info:MediaCodec.BufferInfo) {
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
    private fun callback(block:()->Unit) {
        if(closed.get() || failed.get()) return
        try { block() } catch (t:Throwable) { reportFailure(t) }
    }
    private fun reportFailure(t:Throwable) {
        if(closed.get() || !failed.compareAndSet(false,true)) return
        runCatching { log.error("encoder.callback",t) }
        runCatching { onError?.invoke(t) }
    }
    override fun close() {
        if(!closed.compareAndSet(false,true)) return
        fun release() {
            runCatching { egl?.close() };egl=null
            if(configured) runCatching { codec.stop() }
            configured=false;runCatching { surface?.release() };surface=null;runCatching { codec.release() }
            callbackThread?.quitSafely()
        }
        val handler=callbackHandler
        if(handler == null || Looper.myLooper() == handler.looper) release()
        else {
            val done=CountDownLatch(1)
            if(handler.post { try { release() } finally { done.countDown() } }) done.await(5,TimeUnit.SECONDS)
            else release()
        }
    }
}
