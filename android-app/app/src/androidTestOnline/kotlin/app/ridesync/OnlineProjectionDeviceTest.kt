package app.ridesync

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ridesync.core.ImportResult
import app.ridesync.core.MapsImport
import app.ridesync.core.RoutePoint
import app.ridesync.core.RtpPacketizer
import app.ridesync.diagnostics.FlightRecorder
import app.ridesync.display.AvcEncoder
import app.ridesync.navigation.FRAME_HEIGHT
import app.ridesync.navigation.FRAME_WIDTH
import app.ridesync.navigation.OnlineMapFrame
import app.ridesync.navigation.OnlineMaps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

@RunWith(AndroidJUnit4::class)
class OnlineProjectionDeviceTest {
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()

    @Test fun sharedDestinationRendersMovingMapThatDecodesFromRtp() {
        val link="https://www.google.com/maps/dir/?api=1&destination=0%2C0.001"
        val imported=(MapsImport.parse(link) as ImportResult.Ready).route.destination
        val origin=RoutePoint(0.0,0.0)
        val destination=RoutePoint(requireNotNull(imported.latitude),requireNotNull(imported.longitude))
        val positions=listOf(origin,RoutePoint(0.0,0.0005))
        val tileColor=Color.rgb(219,212,180)
        val png=ByteArrayOutputStream().also { bytes ->
            Bitmap.createBitmap(256,256,Bitmap.Config.ARGB_8888).apply {
                eraseColor(tileColor)
                compress(Bitmap.CompressFormat.PNG,100,bytes)
                recycle()
            }
        }.toByteArray()
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            val body=when(request.url.host) {
                "route.fixture" -> {
                    assertEquals("POST",request.method)
                    val json=JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                    assertEquals("motorcycle",json.getString("costing"))
                    assertEquals(destination.longitude,json.getJSONArray("locations").getJSONObject(1).getDouble("lon"),0.0)
                    """{"trip":{"status":0,"legs":[{"shape":"???o}@","maneuvers":[]}]}}""".toResponseBody("application/json".toMediaType())
                }
                "tiles.fixture" -> png.toResponseBody("image/png".toMediaType())
                else -> error("Unexpected fixture request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(body).build()
        }.build()
        val maps=OnlineMaps(client,"https://route.fixture/route".toHttpUrl(),"https://tiles.fixture/".toHttpUrl())
        val route=runBlocking { maps.route(listOf(origin,destination)) }
        assertEquals(destination,route.points.last())
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
        val map=OnlineMapFrame(maps,scope)
        val bitmap=Bitmap.createBitmap(FRAME_WIDTH,FRAME_HEIGHT,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        val rtp=RtpPacketizer(123)
        val accessUnits=mutableListOf<Pair<Long,List<ByteArray>>>()
        var movedAtUs=0L
        try {
            AvcEncoder(FlightRecorder(instrumentation.targetContext)) { nals,time ->
                accessUnits+=time to reassemble(rtp.accessUnit(nals,time))
            }.use { encoder ->
                encoder.start()
                positions.forEachIndexed { index,position ->
                    var complete=false
                    val deadline=SystemClock.elapsedRealtime()+4000
                    do {
                        instrumentation.runOnMainSync { complete=map.draw(canvas,position,route.points,destination) }
                        if(!complete) Thread.sleep(25)
                    } while(!complete && SystemClock.elapsedRealtime()<deadline)
                    assertTrue("Fixture tiles must fill the viewport",complete)
                    assertEquals(tileColor,bitmap.getPixel(30,30))
                    assertEquals(0xff13a95b.toInt(),bitmap.getPixel(if(index==0) 310 else 286,150))
                    if(index==1) {
                        assertEquals(tileColor,bitmap.getPixel(310,150))
                        movedAtUs=System.nanoTime()/1000
                    }
                    repeat(8) { encoder.render(bitmap);Thread.sleep(80);encoder.drain(10_000) }
                }
            }
            val decoded=decode(accessUnits,movedAtUs)
            assertTrue("Expected decoded frames before and after movement, got ${decoded.toList()} from ${accessUnits.size} access units",decoded.all { it>0 })
        } finally {
            instrumentation.runOnMainSync { scope.cancel();map.close();bitmap.recycle() }
            client.dispatcher.executorService.shutdown()
        }
    }

    private fun reassemble(packets:List<ByteArray>):List<ByteArray> {
        var fragmented:ByteArrayOutputStream?=null
        val nals=mutableListOf<ByteArray>()
        for((index,packet) in packets.withIndex()) {
            assertEquals(index==packets.lastIndex,packet[1].toInt() and 128!=0)
            val nal=packet[12].toInt()
            if(nal and 31!=28) nals+=packet.copyOfRange(12,packet.size) else {
                val fu=packet[13].toInt()
                if(fu and 128!=0) fragmented=ByteArrayOutputStream().apply { write((nal and 0xe0) or (fu and 31)) }
                val assembled=checkNotNull(fragmented)
                assembled.write(packet,14,packet.size-14)
                if(fu and 64!=0) { nals+=assembled.toByteArray();fragmented=null }
            }
        }
        check(fragmented==null)
        return nals
    }

    private fun decode(accessUnits:List<Pair<Long,List<ByteArray>>>,movedAtUs:Long):IntArray {
        fun type(nal:ByteArray)=nal[0].toInt() and 31
        val refresh=accessUnits.indexOfFirst { (_,nals) -> nals.map(::type).containsAll(listOf(5,7,8)) }
        assertTrue("RTP must carry a decoder refresh",refresh>=0)
        val headers=accessUnits[refresh].second
        val startCode=byteArrayOf(0,0,0,1)
        val decoder=MediaCodec.createDecoderByType("video/avc")
        val info=MediaCodec.BufferInfo()
        val decoded=IntArray(2)
        fun drain(waitUs:Long):Boolean {
            var wait=waitUs
            while(true) {
                val index=decoder.dequeueOutputBuffer(info,wait)
                if(index==MediaCodec.INFO_TRY_AGAIN_LATER) return false
                wait=0
                if(index<0) continue
                if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                    val format=decoder.getOutputFormat(index)
                    assertEquals(FRAME_WIDTH,format.getInteger("crop-right",format.getInteger(MediaFormat.KEY_WIDTH)-1)-format.getInteger("crop-left",0)+1)
                    assertEquals(FRAME_HEIGHT,format.getInteger("crop-bottom",format.getInteger(MediaFormat.KEY_HEIGHT)-1)-format.getInteger("crop-top",0)+1)
                    decoded[if(info.presentationTimeUs<movedAtUs) 0 else 1]++
                }
                val end=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                decoder.releaseOutputBuffer(index,false)
                if(end) return true
            }
        }
        try {
            val format=MediaFormat.createVideoFormat("video/avc",FRAME_WIDTH,FRAME_HEIGHT).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setByteBuffer("csd-0",ByteBuffer.wrap(startCode+headers.first { type(it)==7 }))
                setByteBuffer("csd-1",ByteBuffer.wrap(startCode+headers.first { type(it)==8 }))
            }
            decoder.configure(format,null,null,0)
            decoder.start()
            for((time,nals) in accessUnits.drop(refresh)) {
                val input=decoder.dequeueInputBuffer(500_000)
                assertTrue("Decoder input available",input>=0)
                val buffer=checkNotNull(decoder.getInputBuffer(input)).apply { clear() }
                for(nal in nals.filter { type(it)!=7 && type(it)!=8 }) { buffer.put(startCode);buffer.put(nal) }
                decoder.queueInputBuffer(input,0,buffer.position(),time,0)
                drain(20_000)
            }
            val end=decoder.dequeueInputBuffer(500_000)
            assertTrue("Decoder accepts end-of-stream",end>=0)
            decoder.queueInputBuffer(end,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val deadline=SystemClock.elapsedRealtime()+2000
            while(SystemClock.elapsedRealtime()<deadline && !drain(20_000)) { /* Drain delayed frames. */ }
            return decoded
        } finally { decoder.release() }
    }
}
