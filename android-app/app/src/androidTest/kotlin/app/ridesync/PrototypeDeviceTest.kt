package app.ridesync

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ridesync.diagnostics.FlightRecorder
import app.ridesync.display.AvcEncoder
import app.ridesync.core.RtpPacketizer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class PrototypeDeviceTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun diagnosticBundleContainsCorrelatedEvidenceAndHashes() {
        val log=FlightRecorder(context)
        log.begin("DEMO","SIMULATOR");log.markIssue()
        log.error("synthetic_test",IllegalStateException("SECRET_PASSWORD_SHOULD_NOT_APPEAR"))
        log.end("test_finished")
        val archive=log.export()
        ZipFile(archive).use { zip ->
            assertNotNull(zip.getEntry("device.json"));assertNotNull(zip.getEntry("sha256.json"))
            val logs=zip.entries().asSequence().filter { it.name.startsWith("logs/") }.joinToString("\n") { zip.getInputStream(it).bufferedReader().readText() }
            assertTrue(logs.contains("user.issue_marked"));assertTrue(logs.contains("elapsed_ms"))
            assertFalse(logs.contains("SECRET_PASSWORD_SHOULD_NOT_APPEAR"))
            val hashes=JSONObject(zip.getInputStream(zip.getEntry("sha256.json")).bufferedReader().readText())
            hashes.keys().forEach { name ->
                val digest=java.security.MessageDigest.getInstance("SHA-256").digest(zip.getInputStream(zip.getEntry(name)).readBytes()).joinToString("") { "%02x".format(it) }
                assertEquals(digest,hashes.getString(name))
            }
        }
    }
    @Test fun disallowsUnreviewedDiagnosticFields() {
        val log=FlightRecorder(context)
        assertThrows(IllegalArgumentException::class.java) { log.event("test",mapOf("password" to "secret")) }
        assertThrows(IllegalArgumentException::class.java) { log.event("test",mapOf("latitude" to 22.5)) }
    }
    @Test fun eglEncoderProducesAvcAndRtp() {
        val bitmap=Bitmap.createBitmap(526,300,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        var units=0;var packets=0;var parameterSets=false
        val rtp=RtpPacketizer(123)
        val encoder=AvcEncoder(FlightRecorder(context)) { nals,timeUs ->
            units++;parameterSets=parameterSets || nals.any { (it[0].toInt() and 31)==7 }
            val output=rtp.accessUnit(nals,timeUs);packets+=output.size
            assertTrue(output.all { it.size<=1372 })
        }
        try {
            encoder.start()
            repeat(12) { encoder.render(bitmap);Thread.sleep(100);encoder.drain(10_000) }
            assertTrue("No encoded access units",units>0);assertTrue("No parameter sets",parameterSets);assertTrue(packets>0)
        } finally { encoder.close();bitmap.recycle() }
    }

    @Test fun asyncSurfaceProducesAvcOffMainThread() {
        val latch=java.util.concurrent.CountDownLatch(1)
        val error=java.util.concurrent.atomic.AtomicReference<Throwable>()
        val callbackThread=java.util.concurrent.atomic.AtomicReference<Thread>()
        val encoder=AvcEncoder(FlightRecorder(context)) { nals,_ ->
            if(nals.any { (it[0].toInt() and 31)==5 }) {
                callbackThread.set(Thread.currentThread()); latch.countDown()
            }
        }
        encoder.onError = { error.set(it); latch.countDown() }
        try {
            encoder.start(async=true)
            encoder.updateBitrate(8)
            encoder.requestKeyframe()
            repeat(8) {
                val canvas=encoder.inputSurface.lockHardwareCanvas()
                try { canvas.drawColor(Color.CYAN) } finally { encoder.inputSurface.unlockCanvasAndPost(canvas) }
                Thread.sleep(100)
            }
            assertTrue("No async output",latch.await(10,java.util.concurrent.TimeUnit.SECONDS))
            error.get()?.let { throw AssertionError("Async encoder failed",it) }
            assertNotNull(callbackThread.get())
            assertNotEquals(android.os.Looper.getMainLooper().thread,callbackThread.get())
        } finally { encoder.close() }
        encoder.close()
    }

    @Test fun replacementEncoderProducesAnIndependentDecoderRefresh() {
        val bitmap=Bitmap.createBitmap(526,300,Bitmap.Config.ARGB_8888)
        val log=FlightRecorder(context)
        try {
            for(color in listOf(Color.GREEN,Color.BLUE)) {
                bitmap.eraseColor(color)
                var decoderRefresh=false
                AvcEncoder(log) { nals,_ ->
                    val types=nals.map { it[0].toInt() and 31 }.toSet()
                    if(types.containsAll(listOf(5,7,8))) decoderRefresh=true
                }.use { encoder ->
                    encoder.start()
                    repeat(12) {
                        encoder.render(bitmap)
                        Thread.sleep(75)
                        encoder.drain(10_000)
                    }
                }
                assertTrue("Each replacement codec must emit SPS/PPS with an IDR",decoderRefresh)
            }
        } finally { bitmap.recycle() }
    }
}
