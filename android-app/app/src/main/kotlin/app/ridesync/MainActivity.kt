package app.ridesync

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import app.ridesync.core.*
import app.ridesync.navigation.NavigationProvider
import app.ridesync.navigation.OfflineFiles
import app.ridesync.navigation.ShortLinkResolver
import app.ridesync.session.RideService
import app.ridesync.tft.TRIPPER_FACTORY_PASSPHRASE
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

private val Background=Color(0xff101418)
private val Accent=Color(0xff72d5e6)
private val Muted=Color(0xffa5b2ba)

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

class MainActivity:ComponentActivity() {
    private val app get()=application as RideSyncApp
    private val shared=MutableStateFlow("")
    private var exportMessage by mutableStateOf("")
    private var dataMessage by mutableStateOf("")
    private var importingData by mutableStateOf(false)
    private var onPermissionReady: (() -> Unit)? = null
    private var requiredPermissions = emptyList<String>()
    private val importOfflineData=registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if(uris.isNotEmpty()) lifecycleScope.launch {
            importingData=true;dataMessage="Importing offline data…"
            try {
                withContext(Dispatchers.IO) { OfflineFiles.importDocuments(this@MainActivity,uris) }
                dataMessage=OfflineFiles.summary(this@MainActivity)
            } catch(e:CancellationException) { throw e }
            catch(t:Throwable) { app.recorder.error("offline.import",t);dataMessage=if(t is IllegalArgumentException || t is IllegalStateException) t.message ?: "Import failed" else "Import failed. Select valid .map and .rd5 files and check free storage." }
            finally { importingData=false }
        }
    }
    private val permissions=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        results.forEach { (permission,granted) -> app.recorder.event("permission.result",mapOf("permission" to permission,"granted" to granted)) }
        val ready=onPermissionReady
        onPermissionReady=null
        if(requiredPermissions.all { ContextCompat.checkSelfPermission(this,it)==PackageManager.PERMISSION_GRANTED }) {
            if(ready!=null) lifecycleScope.launch { lifecycle.withResumed { ready() } }
        } else exportMessage="Grant precise location and nearby Wi-Fi permissions to continue."
        requiredPermissions=emptyList()
    }
    private val saveZip=registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if(uri!=null) lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val archive=app.recorder.export()
                    contentResolver.openOutputStream(uri)?.use { out -> archive.inputStream().use { it.copyTo(out) } } ?: error("No export destination")
                }
                exportMessage="Diagnostic ZIP saved"
            } catch(t:Throwable) { app.recorder.error("diagnostics.save",t);exportMessage="Could not save ZIP" }
        }
    }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState);enableEdgeToEdge();receive(intent)
        setContent {
            MaterialTheme(colorScheme=darkColorScheme(primary=Accent,onPrimary=Background,background=Background,surface=Color(0xff192127),onSurface=Color(0xffedf3f5),outline=Color(0xff3a464e))) {
                Surface(Modifier.fillMaxSize()) { App() }
            }
        }
    }
    override fun onNewIntent(intent:Intent) { super.onNewIntent(intent);setIntent(intent);receive(intent) }
    private fun receive(intent:Intent?) {
        val value=intent?.sharedLocation()
        if(!value.isNullOrBlank()) shared.value=value
    }
    private fun withSessionPermissions(real:Boolean,navigation:Boolean,ready:()->Unit) {
        val required=mutableListOf<String>()
        if(real || navigation) { required+=Manifest.permission.ACCESS_FINE_LOCATION;required+=Manifest.permission.ACCESS_COARSE_LOCATION }
        if(real && Build.VERSION.SDK_INT>=33) required+=Manifest.permission.NEARBY_WIFI_DEVICES
        val candidates=required.toMutableList()
        if(Build.VERSION.SDK_INT>=33) candidates+=Manifest.permission.POST_NOTIFICATIONS
        val missing=candidates.filter { ContextCompat.checkSelfPermission(this,it)!=PackageManager.PERMISSION_GRANTED }
        if(missing.isEmpty()) ready() else {
            onPermissionReady=ready
            requiredPermissions=required
            permissions.launch(missing.toTypedArray())
        }
    }
    private fun launchSession(source:SceneSource,target:OutputTarget,ssid:String?,password:String,action:String?=null) {
        if(!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) { exportMessage="Return to RideSync and tap Start again";return }
        try {
            ContextCompat.startForegroundService(this,Intent(this,RideService::class.java).setAction(action).putExtra("source",source.name).putExtra("output",target.name).putExtra("ssid",ssid).putExtra("password",password))
        } catch(t:Throwable) { app.recorder.error("ui.start_service",t);exportMessage="Could not start session; export diagnostics" }
    }
    @Composable private fun App() {
        var diagnostics by rememberSaveable { mutableStateOf(false) }
        val session by app.session.collectAsStateWithLifecycle()
        val incoming by shared.collectAsStateWithLifecycle()
        val pairedDash by app.pairedDash.collectAsStateWithLifecycle()
        var link by rememberSaveable { mutableStateOf("") }
        var result by remember { mutableStateOf<ImportedRoute?>(null) }
        var confirmed by rememberSaveable { mutableStateOf(false) }
        var preview by remember { mutableStateOf(false) }
        var message by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var source by rememberSaveable { mutableStateOf(if(NavigationProvider.available) SceneSource.NAVIGATION else SceneSource.DEMO) }
        var target by rememberSaveable { mutableStateOf(if(pairedDash==null) OutputTarget.SIMULATOR else OutputTarget.TRIPPER) }
        var manualWifi by rememberSaveable { mutableStateOf(false) }
        var ssid by rememberSaveable { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        val scope=rememberCoroutineScope()
        fun parse(text:String) {
            if(busy) return
            busy=true;confirmed=false;preview=false;result=null
            scope.launch {
                try {
                    var parsed=MapsImport.parse(text)
                    if(parsed is ImportResult.Expand) { message="Resolving Google Maps link…";parsed=ShortLinkResolver.resolve(parsed.url) }
                    when(val value=parsed) {
                        is ImportResult.Ready -> { result=value.route;preview=true;message="";app.recorder.event("import.parsed",mapOf("count" to value.route.waypoints.size)) }
                        is ImportResult.Unsupported -> { result=null;message=value.reason;app.recorder.event("import.unsupported") }
                        is ImportResult.Expand -> { result=null;message="Could not expand this link" }
                    }
                } finally { busy=false }
            }
        }
        LaunchedEffect(incoming,session.active,busy) { if(incoming.isNotBlank() && !session.active && !busy) { link=incoming;parse(incoming);shared.value="" } }
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(top=16.dp,bottom=28.dp),verticalArrangement=Arrangement.spacedBy(20.dp)) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text("RIDESYNC",letterSpacing=3.sp,fontSize=15.sp,fontWeight=FontWeight.Bold)
                TextButton(onClick={ diagnostics=!diagnostics },contentPadding=PaddingValues(0.dp)) { Text(if(diagnostics) "Back" else "Diagnostics") }
            }
            if(diagnostics) Diagnostics(session) else {
                Text("Your route.\nOn your dash.",fontSize=36.sp,lineHeight=41.sp,fontWeight=FontWeight.SemiBold)
                Text("Set up here. Navigate on Tripper.",color=Muted)
                HorizontalDivider()
                Text("01  DESTINATION",fontSize=12.sp,letterSpacing=1.5.sp,color=Muted)
                if(confirmed && result!=null) {
                    Text(result!!.destination.display,fontSize=22.sp,fontWeight=FontWeight.Medium)
                    Text("${result!!.waypoints.size} intermediate stops · route recalculated by RideSync",color=Muted,fontSize=13.sp)
                    TextButton(enabled=!session.active,onClick={confirmed=false}) { Text("Change destination") }
                } else {
                    Text("In Google Maps, choose Share → RideSync.\nOr paste a Maps link / geo: location below.",color=Muted,fontSize=14.sp)
                    OutlinedTextField(link,{link=it;confirmed=false},Modifier.fillMaxWidth(),label={Text("Shared map link")},maxLines=3,enabled=!session.active && !busy)
                    OutlinedButton(onClick={parse(link)},enabled=link.isNotBlank() && !busy && !session.active,modifier=Modifier.fillMaxWidth()) { Text(if(busy) "Reading link…" else "Review destination") }
                }
                if(message.isNotBlank()) Text(message,color=Color(0xffffcb82),fontSize=13.sp)
                HorizontalDivider()
                Text("02  DISPLAY",fontSize=12.sp,letterSpacing=1.5.sp,color=Muted)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    FilterChip(target==OutputTarget.SIMULATOR,{target=OutputTarget.SIMULATOR},label={Text("Local test")},enabled=!session.active)
                    FilterChip(target==OutputTarget.TRIPPER,{target=OutputTarget.TRIPPER},label={Text("Tripper TFT")},enabled=!session.active)
                }
                if(target==OutputTarget.TRIPPER) {
                    if(pairedDash==null) {
                        Text("Turn on the dash and open its phone setup to pair.",color=Muted,fontSize=13.sp)
                        OutlinedButton(enabled=!session.active && !busy && !importingData,onClick={
                            message=""
                            withSessionPermissions(real=true,navigation=false) {
                                launchSession(SceneSource.DEMO,OutputTarget.TRIPPER,null,"",RideService.PAIR)
                            }
                        }) { Text("Pair dash") }
                    } else {
                        Text("Paired dash · $pairedDash",color=Accent,fontSize=13.sp)
                        TextButton(enabled=!session.active && !busy,onClick={app.savePairedDash(null)}) { Text("Forget dash") }
                    }
                    TextButton(enabled=!session.active && !busy,onClick={manualWifi=!manualWifi}) { Text(if(manualWifi) "Hide manual Wi-Fi setup" else "Enter Wi-Fi details manually") }
                    if(manualWifi) {
                        OutlinedTextField(ssid,{ssid=it},Modifier.fillMaxWidth(),label={Text("Dashboard Wi-Fi name")},singleLine=true,enabled=!session.active && !busy)
                        OutlinedTextField(password,{password=it},Modifier.fillMaxWidth(),label={Text("Wi-Fi password (blank for open)")},singleLine=true,visualTransformation=PasswordVisualTransformation(),enabled=!session.active && !busy)
                    }
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    FilterChip(source==SceneSource.NAVIGATION,{source=SceneSource.NAVIGATION},label={Text("Navigation")},enabled=!session.active && NavigationProvider.available)
                    FilterChip(source==SceneSource.DEMO,{source=SceneSource.DEMO},label={Text("Test pattern")},enabled=!session.active)
                }
                if(BuildConfig.FLAVOR=="offline") {
                    Text(dataMessage.ifBlank { OfflineFiles.summary(this@MainActivity) },color=Muted,fontSize=13.sp)
                    OutlinedButton(onClick={importOfflineData.launch(arrayOf("*/*"))},enabled=!session.active && !busy && !importingData,modifier=Modifier.fillMaxWidth()) { Text(if(importingData) "Importing…" else "Import offline map / routing files") }
                    Text("Download a regional Mapsforge .map and matching BRouter .rd5 files before your ride. No mapping API key or subscription required.",color=Muted,fontSize=13.sp)
                } else if(NavigationProvider.available) {
                    Text("Uses mobile internet for maps and routing. No regional map download required.",color=Muted,fontSize=13.sp)
                } else Text("Install the navigation build to use live maps.",color=Muted,fontSize=13.sp)
                Surface(shape=MaterialTheme.shapes.medium,color=Color(0xff192127)) {
                    Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        Text(session.phase.name.replace('_',' '),color=Accent,fontSize=12.sp,letterSpacing=1.sp)
                        Text(session.message,fontSize=16.sp)
                        if(session.active) Text("${session.frames} encoded frames · ${session.packets} packets sent",color=Muted,fontSize=12.sp)
                    }
                }
                if(session.active) {
                    Button(onClick={startService(Intent(this@MainActivity,RideService::class.java).setAction(RideService.STOP))},modifier=Modifier.fillMaxWidth()) { Text("Stop session",Modifier.padding(8.dp)) }
                    OutlinedButton(onClick={app.recorder.markIssue();exportMessage="Issue timestamp recorded"},modifier=Modifier.fillMaxWidth()) { Text("Mark issue") }
                } else Button(onClick={
                    val rideSource=source
                    val rideTarget=target
                    val dashName=if(manualWifi) ssid else pairedDash
                    val dashPassword=if(manualWifi) password else TRIPPER_FACTORY_PASSPHRASE
                    val rideRoute=result
                    if(rideTarget==OutputTarget.TRIPPER && dashName.isNullOrBlank()) { message="Pair your dash before starting";return@Button }
                    if(rideSource==SceneSource.NAVIGATION && (!confirmed || rideRoute==null)) { message="Review and confirm a destination first";return@Button }
                    withSessionPermissions(rideTarget==OutputTarget.TRIPPER,rideSource==SceneSource.NAVIGATION) {
                        if(rideSource==SceneSource.NAVIGATION && rideRoute!=null) {
                            busy=true;message="Preparing navigation…"
                            NavigationProvider.prepare(this@MainActivity,rideRoute) { ok,status ->
                                busy=false;message=status
                                if(ok) launchSession(rideSource,rideTarget,dashName,dashPassword)
                            }
                        } else launchSession(rideSource,rideTarget,dashName,dashPassword)
                    }
                },enabled=!busy && !importingData,modifier=Modifier.fillMaxWidth()) { Text(if(busy) "Preparing…" else if(source==SceneSource.DEMO) "Start display test" else "Start navigation",Modifier.padding(8.dp)) }
                Text("Screen-off streaming is experimental. A successful send does not confirm the TFT displayed it.",color=Muted,fontSize=12.sp)
            }
            if(exportMessage.isNotBlank()) Text(exportMessage,color=Accent,fontSize=13.sp)
            Text("PROTOTYPE 01 · ${BuildConfig.VERSION_NAME}",color=Muted,fontSize=10.sp,letterSpacing=1.sp)
        }
        if(preview && result!=null) AlertDialog(onDismissRequest={preview=false},title={Text("Confirm destination")},text={
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(result!!.destination.display)
                result!!.destination.latitude?.let { latitude -> Text("$latitude, ${result!!.destination.longitude}",fontSize=13.sp) }
                Text("${result!!.waypoints.size} intermediate stops")
                Text("Navigation starts at your current position. Shared links may not preserve Google's chosen roads. RideSync calculates a new route. Test pattern does not follow this destination.",fontSize=13.sp)
            }
        },confirmButton={TextButton(onClick={confirmed=true;preview=false}) {Text("Use destination")}},dismissButton={TextButton(onClick={preview=false}) {Text("Cancel")}})
    }
    @Composable private fun Diagnostics(session:SessionState) {
        val lines by app.recorder.lines.collectAsStateWithLifecycle()
        var clear by remember { mutableStateOf(false) }
        Text("Test recorder",fontSize=30.sp,fontWeight=FontWeight.SemiBold)
        Text("Logs stay on this phone. Export after your garage test; no live PC connection needed.",color=Muted)
        Text("Connection, auth, codec, frame freshness, screen/power state, networks and crash traces. No passwords, keys, map links or precise locations.",fontSize=13.sp,color=Muted)
        Button(onClick={app.recorder.markIssue();exportMessage="Issue timestamp recorded"},modifier=Modifier.fillMaxWidth()) {Text("Mark issue now")}
        Button(onClick={saveZip.launch("ridesync-diagnostics.zip")},modifier=Modifier.fillMaxWidth()) {Text("Save diagnostic ZIP")}
        OutlinedButton(onClick={lifecycleScope.launch {
            try {
                val file=withContext(Dispatchers.IO) { app.recorder.export() }
                val uri=FileProvider.getUriForFile(this@MainActivity,"${BuildConfig.APPLICATION_ID}.files",file)
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),"Share RideSync diagnostics"))
            } catch(t:Throwable) {app.recorder.error("diagnostics.share",t);exportMessage="Could not share ZIP; use Save instead"}
        }},modifier=Modifier.fillMaxWidth()) {Text("Share ZIP")}
        Text("RECENT EVENTS",fontSize=12.sp,color=Muted,letterSpacing=1.sp)
        lines.takeLast(20).reversed().forEach { Text(it,fontSize=11.sp,lineHeight=15.sp,color=Muted) }
        TextButton(onClick={clear=true},enabled=!session.active) {Text("Clear local logs")}
        if(clear) AlertDialog(onDismissRequest={clear=false},title={Text("Clear recorded logs?")},text={Text("Export first if this test needs investigation. Saved ZIP files outside the app remain.")},confirmButton={TextButton(onClick={app.recorder.clear();clear=false}){Text("Clear")}},dismissButton={TextButton(onClick={clear=false}){Text("Cancel")}})
    }
}
