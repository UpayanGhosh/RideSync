package app.ridesync

import android.app.Application
import app.ridesync.diagnostics.FlightRecorder
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=Application::class)
class RecorderTest {
    @Test fun exportContainsIssueCrashCorrelationAndValidHashes() {
        val log=FlightRecorder(RuntimeEnvironment.getApplication())
        log.begin("DEMO","SIMULATOR");log.markIssue()
        log.error("synthetic",IllegalStateException("DO_NOT_LOG_THIS_PASSWORD"))
        log.end("test")
        val exported=log.export()
        val evidence=java.io.File("build/verification/recorder-test.zip").apply { parentFile?.mkdirs() }
        exported.copyTo(evidence,overwrite=true)
        ZipFile(exported).use { zip ->
            val entries=zip.entries().asSequence().toList()
            val records=entries.filter { it.name.startsWith("logs/") }.flatMap {
                zip.getInputStream(it).bufferedReader().readLines().filter(String::isNotBlank).map(::JSONObject)
            }
            val started=records.last { it.getString("event")=="session.started" }
            val marked=records.last { it.getString("event")=="user.issue_marked" }
            assertEquals(started.getString("session"),marked.getString("session"))
            assertTrue(marked.has("at") && marked.has("elapsed_ms"))
            assertFalse(records.toString().contains("DO_NOT_LOG_THIS_PASSWORD"))
            val hashes=JSONObject(zip.getInputStream(zip.getEntry("sha256.json")).bufferedReader().readText())
            hashes.keys().forEach { name ->
                val bytes=zip.getInputStream(zip.getEntry(name)).readBytes()
                val digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                assertEquals(digest,hashes.getString(name))
            }
        }
    }
    @Test fun acceptsReviewedPipelineMetrics() {
        val log=FlightRecorder(RuntimeEnvironment.getApplication())
        log.event("pipeline.sample",mapOf("acks_key" to 2L,"acks_frame" to 40L,"maps_source_age_ms" to 1200L))
    }
    @Test fun rejectsSensitiveAndUnreviewedFields() {
        val log=FlightRecorder(RuntimeEnvironment.getApplication())
        listOf("password","ssid","latitude","longitude","key","url","payload").forEach { field ->
            assertThrows(IllegalArgumentException::class.java) { log.event("test",mapOf(field to "secret")) }
        }
    }
    @Test fun pairingHistorySurvivesRestartAfterTwoDaysButExpiresAfterSeven() {
        val context = RuntimeEnvironment.getApplication()
        val log = FlightRecorder(context)
        log.clear()
        log.event("ui.pair_requested", critical = true)
        val file = java.io.File(context.filesDir, "diagnostics").listFiles()!!.single()
        val day = 86_400_000L
        assertTrue(file.setLastModified(System.currentTimeMillis() - 2 * day))
        val restarted = FlightRecorder(context)
        ZipFile(restarted.export()).use { zip ->
            val entry = zip.getEntry("logs/${file.name}")
            assertTrue(zip.getInputStream(entry).bufferedReader().readText().contains("ui.pair_requested"))
        }
        assertTrue(file.setLastModified(System.currentTimeMillis() - 8 * day))
        FlightRecorder(context)
        assertFalse(file.exists())
    }

    @Test fun logRotationIsBounded() {
        val context=RuntimeEnvironment.getApplication()
        val log=FlightRecorder(context)
        repeat(2400) { log.event("synthetic.load",mapOf("stack" to "x".repeat(4000))) }
        val files=java.io.File(context.filesDir,"diagnostics").listFiles()!!.filter { it.extension=="jsonl" }
        assertTrue(files.size<=8)
        assertTrue(files.sumOf { it.length() }<=8L*1_048_576)
    }
}
