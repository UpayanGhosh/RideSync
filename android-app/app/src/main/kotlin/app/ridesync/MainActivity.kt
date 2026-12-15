package app.ridesync

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import app.ridesync.core.*
import app.ridesync.navigation.ShortLinkResolver
import app.ridesync.session.RideService
import app.ridesync.tft.TRIPPER_FACTORY_PASSPHRASE
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

private val Background = Color(0xff101418)
private val Accent = Color(0xff72d5e6)
private val Muted = Color(0xffa5b2ba)

internal fun Intent.sharedLocation(): String? = when (action) {
    Intent.ACTION_SEND -> {
        val text = getCharSequenceExtra(Intent.EXTRA_TEXT)
        val clip = clipData
        val value = if (!text.isNullOrBlank()) text else if (clip?.itemCount == 1) {
            val item = clip.getItemAt(0)
            item.text ?: item.uri?.toString()
        } else null
        value?.take(16_385)?.toString()
    }
    Intent.ACTION_VIEW -> dataString?.take(16_385)
    else -> null
}

class MainActivity : ComponentActivity() {
    private val app get() = application as RideSyncApp
    private val shared = MutableStateFlow("")
    private var exportMessage by mutableStateOf("")
    private var onPermissionReady: (() -> Unit)? = null
    private var requiredPermissions = emptyList<String>()

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        results.forEach { (permission, granted) -> app.recorder.event("permission.result", mapOf("permission" to permission, "granted" to granted)) }
        val ready = onPermissionReady
        onPermissionReady = null
        if (requiredPermissions.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }) {
            if (ready != null) lifecycleScope.launch { lifecycle.withResumed { ready() } }
        } else exportMessage = "Grant precise location and nearby Wi-Fi permissions to continue."
        requiredPermissions = emptyList()
    }

    private val saveZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val archive = app.recorder.export()
                    contentResolver.openOutputStream(uri)?.use { out -> archive.inputStream().use { it.copyTo(out) } } ?: error("No export destination")
                }
                exportMessage = "Diagnostic ZIP saved"
            } catch (t: Throwable) { app.recorder.error("diagnostics.save", t); exportMessage = "Could not save ZIP" }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge(); receive(intent)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Accent, onPrimary = Background, background = Background, surface = Color(0xff192127), onSurface = Color(0xffedf3f5), outline = Color(0xff3a464e))) {
                Surface(Modifier.fillMaxSize()) { App() }
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receive(intent) }
    private fun receive(intent: Intent?) {
        val value = intent?.sharedLocation()
        if (!value.isNullOrBlank()) shared.value = value
    }

    private fun withSessionPermissions(real: Boolean, navigation: Boolean, ready: () -> Unit) {
        val required = mutableListOf<String>()
        if (real || navigation) { required += Manifest.permission.ACCESS_FINE_LOCATION; required += Manifest.permission.ACCESS_COARSE_LOCATION }
        if (real && Build.VERSION.SDK_INT >= 33) required += Manifest.permission.NEARBY_WIFI_DEVICES
        val candidates = required.toMutableList()
        if (Build.VERSION.SDK_INT >= 33) candidates += Manifest.permission.POST_NOTIFICATIONS
        val missing = candidates.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) ready() else {
            missing.forEach { app.recorder.event("permission.requested", mapOf("permission" to it)) }
            onPermissionReady = ready
            requiredPermissions = required
            permissions.launch(missing.toTypedArray())
        }
    }

    private fun launchSession(
        source: SceneSource,
        target: OutputTarget,
        ssid: String?,
        password: String,
        action: String? = null,
        destination: String? = null
    ) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) { exportMessage = "Return to RideSync and tap Start again"; return }
        try {
            val intent = Intent(this, RideService::class.java)
                .setAction(action)
                .putExtra("source", source.name)
                .putExtra("output", target.name)
                .putExtra("ssid", ssid)
                .putExtra("password", password)
            if (!destination.isNullOrBlank()) intent.putExtra("destination", destination.trim())
            ContextCompat.startForegroundService(this, intent)
        } catch (t: Throwable) { app.recorder.error("ui.start_service", t); exportMessage = "Could not start session; export diagnostics" }
    }

    @Composable private fun App() {
        val owner = LocalLifecycleOwner.current
        DisposableEffect(owner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) app.previewEnabled = true
                else if (event == Lifecycle.Event.ON_PAUSE) app.previewEnabled = false
            }
            owner.lifecycle.addObserver(observer)
            onDispose { app.previewEnabled = false; owner.lifecycle.removeObserver(observer) }
        }
        var diagnostics by rememberSaveable { mutableStateOf(false) }
        val session by app.session.collectAsStateWithLifecycle()
        val livePreview by app.livePreview.collectAsStateWithLifecycle()
        val pairedDash by app.pairedDash.collectAsStateWithLifecycle()
        var destination by rememberSaveable { mutableStateOf("") }
        var resolvingLink by remember { mutableStateOf(false) }
        var manualWifi by rememberSaveable { mutableStateOf(false) }
        var ssid by rememberSaveable { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()

        LaunchedEffect(Unit) {
            shared.collect { incoming ->
                if (incoming.isNotBlank()) {
                    diagnostics = false
                    val raw = incoming
                    shared.value = ""
                    var parsed = MapsImport.parse(raw)
                    if (parsed is ImportResult.Expand) {
                        resolvingLink = true
                        exportMessage = "Resolving shared Maps link…"
                        try {
                            app.recorder.event("import.short_link")
                            parsed = ShortLinkResolver.resolve(parsed.url) { status ->
                                app.recorder.event("import.resolver", mapOf("status" to status))
                            }
                        } finally { resolvingLink = false }
                    }
                    destination = when (val value = parsed) {
                        is ImportResult.Ready -> {
                            exportMessage = ""
                            val place = value.route.destination
                            if (place.latitude != null && place.longitude != null) "${place.latitude},${place.longitude}" else place.display
                        }
                        is ImportResult.Unsupported -> {
                            exportMessage = value.reason
                            raw.trim()
                        }
                        is ImportResult.Expand -> raw.trim()
                    }
                }
            }
        }

        val dashName = if (manualWifi) ssid else pairedDash
        val canStart = !session.active && !resolvingLink
        fun startDemo(target: OutputTarget) {
            val bike = target == OutputTarget.TRIPPER
            if (!canStart || (bike && dashName.isNullOrBlank())) return
            val key = if (manualWifi) password else TRIPPER_FACTORY_PASSPHRASE
            app.recorder.event("ui.start_requested", mapOf("source" to SceneSource.DEMO.name, "output" to target.name))
            diagnostics = false; exportMessage = ""
            withSessionPermissions(bike, false) { launchSession(SceneSource.DEMO, target, dashName, key) }
        }

        androidx.activity.compose.BackHandler(enabled = diagnostics) { diagnostics = false }
        if (session.active && session.source == SceneSource.NAVIGATION && !diagnostics) {
            val bike = session.output == OutputTarget.TRIPPER
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                val frame = livePreview
                if (frame != null) {
                    Image(
                        bitmap = frame.asImageBitmap(),
                        contentDescription = "Full-screen Google Maps",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Column(
                        Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(color = Accent)
                        Text(session.message.ifBlank { "Starting Google Maps…" }, color = Color.White)
                    }
                }
                // Floating top status pill
                Surface(
                    modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.statusBars)
                        .padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = Color(0xCC101418)
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(if (bike) "TFT Circular Stream Active" else "Phone Preview (No Bike)", color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("${session.frames} frames" + if (bike) " · ${session.packets} pkts" else "", color = Muted, fontSize = 12.sp)
                        }
                        TextButton(onClick = { diagnostics = true }) { Text("Diagnostics") }
                    }
                }
                // Floating bottom control bar
                Surface(
                    modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(horizontal = 16.dp, vertical = 16.dp).fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    color = Color(0xDD101418)
                ) {
                    Row(
                        Modifier.padding(12.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { startService(Intent(this@MainActivity, RideService::class.java).setAction(RideService.STOP)) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Stop") }
                        OutlinedButton(
                            onClick = {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")).setPackage("com.google.android.apps.maps")
                                runCatching { startActivity(intent) }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Open Maps") }
                    }
                }
            }
            return
        }
        val scroll = rememberScrollState()
        LaunchedEffect(diagnostics, session.active) { scroll.scrollTo(0) }
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(scroll)
                .padding(horizontal = 24.dp).padding(top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("RIDESYNC", letterSpacing = 3.sp, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = { diagnostics = !diagnostics }, contentPadding = PaddingValues(0.dp)) { Text(if (diagnostics) "Back" else "Diagnostics") }
            }
            if (exportMessage.isNotBlank()) Text(exportMessage, color = Accent, fontSize = 13.sp)
            if (diagnostics) {
                Text("Display checks", fontSize = 22.sp)
                Text("Send a moving pattern without starting a route. A phone check runs in the background.", color = Muted, fontSize = 14.sp)
                OutlinedButton(onClick = { startDemo(OutputTarget.TRIPPER) }, enabled = canStart && !dashName.isNullOrBlank(), modifier = Modifier.fillMaxWidth()) { Text("Test bike display") }
                OutlinedButton(onClick = { startDemo(OutputTarget.SIMULATOR) }, enabled = canStart, modifier = Modifier.fillMaxWidth()) { Text("Test phone encoder") }
                if (BuildConfig.FLAVOR == "gmaps") GmapsDiagnostics(
                    canStart,
                    onVdashDemo = { launchSession(SceneSource.DEMO, OutputTarget.VDASH, null, "") },
                    onVdashMaps = { withSessionPermissions(false, true) { launchSession(SceneSource.NAVIGATION, OutputTarget.VDASH, null, "", destination = destination.trim().takeIf { it.isNotEmpty() }) } }
                )
                if (pairedDash != null) TextButton(enabled = canStart, onClick = { app.savePairedDash(null) }) { Text("Forget saved bike") }
                TextButton(enabled = canStart, onClick = { manualWifi = !manualWifi }) { Text(if (manualWifi) "Use saved bike instead" else "Manual bike Wi-Fi setup") }
                if (manualWifi) {
                    OutlinedTextField(ssid, { ssid = it }, Modifier.fillMaxWidth(), label = { Text("Dashboard Wi-Fi name") }, singleLine = true, enabled = canStart)
                    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Wi-Fi password (blank for open)") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), enabled = canStart)
                }
                HorizontalDivider()
                Diagnostics(session)
            } else if (session.active) {
                val bike = session.output == OutputTarget.TRIPPER
                val streaming = session.phase == SessionPhase.STREAMING
                Text(when {
                    !streaming -> "Getting ready"
                    bike -> "Bike connected"
                    session.source == SceneSource.NAVIGATION -> "Google Maps active"
                    else -> "Checking the encoder"
                }, fontSize = 28.sp, fontWeight = FontWeight.Medium)
                Text(session.message, color = Accent)
                if (streaming) {
                    Text(if (bike) "Live Google Maps stream active on Tripper Dash." else "Streaming live Google Maps to virtual dashboard.", color = Muted)
                    Text("${session.frames} frames encoded" + if (bike) " · ${session.packets} packets sent" else "", fontSize = 13.sp)
                }
                Button(onClick = { startService(Intent(this@MainActivity, RideService::class.java).setAction(RideService.STOP)) }, modifier = Modifier.fillMaxWidth()) { Text(if (streaming) "Stop" else "Cancel") }
                OutlinedButton(onClick = { app.recorder.markIssue(); exportMessage = "Issue timestamp recorded" }, modifier = Modifier.fillMaxWidth()) { Text("Mark issue") }
                OutlinedButton(onClick = {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")).setPackage("com.google.android.apps.maps")
                    runCatching { startActivity(intent) }
                }, modifier = Modifier.fillMaxWidth()) { Text("Open Google Maps on phone") }
            } else {
                Text("Guerrilla 450", fontSize = 30.sp, fontWeight = FontWeight.Medium)
                if (session.phase == SessionPhase.ERROR) Text(session.message, color = Color(0xffffcb82))
                Surface(shape = MaterialTheme.shapes.medium, color = Color(0xff192127)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (dashName.isNullOrBlank()) {
                            Text("With the bike parked, open Phone setup on the dash. Then choose its RE_ Wi-Fi network when Android asks.", fontSize = 14.sp)
                            Button(enabled = canStart, modifier = Modifier.fillMaxWidth(), onClick = {
                                app.recorder.event("ui.pair_requested", critical = true)
                                manualWifi = false; exportMessage = ""
                                withSessionPermissions(real = true, navigation = false) {
                                    launchSession(SceneSource.DEMO, OutputTarget.TRIPPER, null, "", RideService.PAIR)
                                }
                            }) { Text("Connect my bike") }
                        } else {
                            Text(if (manualWifi) "Manual Wi-Fi · $dashName" else "Saved bike · $dashName", color = Accent)
                            Text("Disconnected. Starting Google Maps connects to the bike automatically.", color = Muted, fontSize = 14.sp)
                        }
                    }
                }
                if (BuildConfig.FLAVOR == "gmaps") {
                    GmapsChecklist(
                        canStart = canStart,
                        hasBike = !dashName.isNullOrBlank(),
                        destination = destination,
                        onDestinationChange = { destination = it },
                        onBike = { dest ->
                            withSessionPermissions(true, true) {
                                launchSession(
                                    SceneSource.NAVIGATION,
                                    OutputTarget.TRIPPER,
                                    dashName,
                                    if (manualWifi) password else TRIPPER_FACTORY_PASSPHRASE,
                                    destination = dest
                                )
                            }
                        },
                        onPhone = { dest ->
                            withSessionPermissions(false, true) {
                                launchSession(
                                    SceneSource.NAVIGATION,
                                    OutputTarget.SIMULATOR,
                                    null,
                                    "",
                                    destination = dest
                                )
                            }
                        }
                    )
                } else {
                    Text("Open Diagnostics to test the display.", color = Muted)
                }
            }
            Text("${BuildConfig.VERSION_NAME}", color = Muted, fontSize = 10.sp, letterSpacing = 1.sp)
        }
    }

    @Composable private fun Diagnostics(session: SessionState) {
        val lines by app.recorder.lines.collectAsStateWithLifecycle()
        var clear by remember { mutableStateOf(false) }
        Text("Test recorder", fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
        Text("Recording automatically on this phone. Mark an issue when it happens. Save the ZIP after your test, before older logs rotate out (8 MB or 7 days). No PC needed.", color = Muted)
        Text("Connection, auth, codec, frame freshness, screen/power state, networks and crash traces. No passwords, keys, map links or precise locations.", fontSize = 13.sp, color = Muted)
        Button(onClick = { app.recorder.markIssue(); exportMessage = "Issue timestamp recorded" }, modifier = Modifier.fillMaxWidth()) { Text("Mark issue now") }
        Button(onClick = { saveZip.launch("ridesync-diagnostics.zip") }, modifier = Modifier.fillMaxWidth()) { Text("Save diagnostic ZIP") }
        OutlinedButton(onClick = {
            lifecycleScope.launch {
                try {
                    val file = withContext(Dispatchers.IO) { app.recorder.export() }
                    val uri = FileProvider.getUriForFile(this@MainActivity, "${BuildConfig.APPLICATION_ID}.files", file)
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share RideSync diagnostics"))
                } catch (t: Throwable) { app.recorder.error("diagnostics.share", t); exportMessage = "Could not share ZIP; use Save instead" }
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Share ZIP") }
        Text("RECENT EVENTS", fontSize = 12.sp, color = Muted, letterSpacing = 1.sp)
        lines.takeLast(20).reversed().forEach { Text(it, fontSize = 11.sp, lineHeight = 15.sp, color = Muted) }
        TextButton(onClick = { clear = true }, enabled = !session.active) { Text("Clear local logs") }
        if (clear) AlertDialog(
            onDismissRequest = { clear = false },
            title = { Text("Clear recorded logs?") },
            text = { Text("Export first if this test needs investigation. Saved ZIP files outside the app remain.") },
            confirmButton = { TextButton(onClick = { app.recorder.clear(); clear = false }) { Text("Clear") } },
            dismissButton = { TextButton(onClick = { clear = false }) { Text("Cancel") } }
        )
    }
}
