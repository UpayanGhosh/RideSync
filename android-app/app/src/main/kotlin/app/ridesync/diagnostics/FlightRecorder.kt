package app.ridesync.diagnostics

import android.content.Context
import android.os.Build
import android.os.SystemClock
import app.ridesync.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Local bounded recorder. Never pass URLs, coordinates, SSIDs, credentials or packet bytes. */
class FlightRecorder(private val context: Context) {
    private val directory = File(context.filesDir, "diagnostics").apply { mkdirs() }
    private fun newFile() = File(directory, "events-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(6)}.jsonl")
    private var file = newFile()
    private val recent = MutableStateFlow<List<String>>(emptyList())
    val lines = recent.asStateFlow()
    private var createdAt=System.currentTimeMillis()
    private var session = "application"
    private val prefs = context.getSharedPreferences("recorder", Context.MODE_PRIVATE)
    private val allowedFields = setOf("phase", "source", "output", "reason", "count", "bytes", "frames", "packets", "acks_key", "acks_frame", "maps_source_age_ms", "duration_ms", "age_ms", "width", "height", "fps", "bitrate", "codec", "sdk", "network", "validated", "wifi", "cellular", "screen_on", "interactive", "locked", "power_save", "thermal", "battery_pct", "memory_mb", "accuracy_m", "fix_age_ms", "type", "subtype", "size", "attempt", "port", "host", "operation", "status", "dropped", "session_ms", "permission", "granted", "error_class", "stack", "event_id")
    init {
        prune()
        event("application.started", mapOf("sdk" to Build.VERSION.SDK_INT))
        if (prefs.getBoolean("session_active", false)) event("session.previous_end_unobserved", mapOf("reason" to "process_exit_or_system_termination"), true)
        prefs.edit().putBoolean("session_active", false).apply()
    }
    @Synchronized fun begin(source: String, output: String) {
        session = UUID.randomUUID().toString()
        prefs.edit().putBoolean("session_active", true).commit()
        event("session.started", mapOf("source" to source, "output" to output), true)
    }
    @Synchronized fun end(reason: String) {
        event("session.ended", mapOf("reason" to reason), true)
        prefs.edit().putBoolean("session_active", false).commit()
        session = "application"
    }
    @Synchronized fun event(name: String, fields: Map<String, Any?> = emptyMap(), critical: Boolean = false) {
        require(name.matches(Regex("[a-z0-9_.]+")))
        require(fields.keys.all { it in allowedFields }) { "Unapproved diagnostic field" }
        val obj = JSONObject().put("schema", 1).put("at", Instant.now().toString())
            .put("elapsed_ms", SystemClock.elapsedRealtime()).put("session", session).put("event", name)
        val data = JSONObject()
        fields.forEach { (k,v) -> data.put(k, v?.let { if (it is String) it.take(4000) else it } ?: JSONObject.NULL) }
        obj.put("data", data)
        val encoded = (obj.toString()+"\n").toByteArray()
        try {
            if (file.length()+encoded.size > 1_048_576 || System.currentTimeMillis()-createdAt > 24*60*60*1000L) {
                file = newFile()
                createdAt=System.currentTimeMillis()
                prune()
            }
            FileOutputStream(file, true).use { stream -> stream.write(encoded); if (critical) stream.fd.sync() }
        } catch (_: java.io.IOException) {
            recent.value = (recent.value + "Recorder storage unavailable").takeLast(80)
        }
        recent.value = (recent.value + "${Instant.now().toString().substring(11,19)}  $name ${data}").takeLast(80)
    }
    fun error(operation: String, error: Throwable) {
        if(error is android.media.MediaCodec.CodecException) event("encoder.codec_exception",mapOf("status" to error.diagnosticInfo,"reason" to "recoverable=${error.isRecoverable},transient=${error.isTransient}"),true)
        // Exception messages may contain a route, SSID, URL or credential. Record types and frames only.
        event("error", mapOf("operation" to operation, "error_class" to error.javaClass.name,
            "stack" to generateSequence(error) { it.cause }.take(4).joinToString("\nCaused by ") {
                it.javaClass.name + "\n" + it.stackTrace.take(16).joinToString("\n")
            }), true)
    }
    fun markIssue() = event("user.issue_marked", mapOf("event_id" to UUID.randomUUID().toString()), true)
    private fun prune() {
        val files = directory.listFiles()?.filter { it.extension == "jsonl" }?.sortedByDescending { it.lastModified() }.orEmpty()
        files.forEachIndexed { index, f -> if (index >= 7 || System.currentTimeMillis()-f.lastModified() > 7*24*60*60*1000L) if (f != file) f.delete() }
    }
    @Synchronized fun export(): File {
        event("diagnostics.export_requested")
        val outputDir = File(context.cacheDir,"exports").apply { mkdirs() }
        outputDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(2)?.forEach { it.delete() }
        val out = File(outputDir,"ridesync-diagnostics-${System.currentTimeMillis()}.zip")
        val device = JSONObject().put("schema",1).put("app_version",BuildConfig.VERSION_NAME)
            .put("flavor",BuildConfig.FLAVOR).put("sdk",Build.VERSION.SDK_INT).put("release",Build.VERSION.RELEASE)
            .put("manufacturer",Build.MANUFACTURER).put("model",Build.MODEL).put("abis",Build.SUPPORTED_ABIS.joinToString())
            .put("security_patch",Build.VERSION.SECURITY_PATCH).put("hardware_verified",false)
            .put("apk_sha256",runCatching {
                val digest=MessageDigest.getInstance("SHA-256")
                File(context.applicationInfo.sourceDir).inputStream().use { input ->
                    val buffer=ByteArray(65_536)
                    while(true) { val count=input.read(buffer);if(count<0) break;digest.update(buffer,0,count) }
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            }.getOrDefault("unavailable"))
        val hashes = JSONObject()
        ZipOutputStream(FileOutputStream(out)).use { zip ->
            fun add(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
                hashes.put(name, MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
            }
            add("device.json",device.toString(2).toByteArray())
            directory.listFiles()?.filter { it.extension == "jsonl" }?.sortedBy { it.name }?.forEach { add("logs/${it.name}",it.readBytes()) }
            add("README.txt", "RideSync Prototype 1 diagnostic bundle\nUTC timestamps and monotonic elapsed_ms correlate events.\nSocket sends are not proof of TFT reception or decoded frames.\nLogs omit map links, exact locations, SSIDs/passwords, keys and packet payloads.\nUnobserved session endings can indicate process kill, crash or power loss; inspect evidence before assigning a cause.\nNo automatic upload. Share this ZIP with the developer after testing.\n".toByteArray())
            zip.putNextEntry(ZipEntry("sha256.json"));zip.write(hashes.toString(2).toByteArray());zip.closeEntry()
        }
        return out
    }
    @Synchronized fun clear() {
        directory.listFiles()?.forEach { it.delete() }
        File(context.cacheDir,"exports").listFiles()?.forEach { it.delete() }
        recent.value=emptyList()
        event("diagnostics.cleared")
    }
}
