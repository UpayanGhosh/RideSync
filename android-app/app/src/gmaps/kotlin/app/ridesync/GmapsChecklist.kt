package app.ridesync

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import rikka.shizuku.Shizuku

@Composable internal fun GmapsChecklist(
    canStart: Boolean,
    hasBike: Boolean,
    destination: String,
    onDestinationChange: (String) -> Unit,
    onBike: (String?) -> Unit,
    onPhone: (String?) -> Unit
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(Unit) {
        val listener = Shizuku.OnRequestPermissionResultListener { _, _ -> revision++ }
        Shizuku.addRequestPermissionResultListener(listener)
        onDispose { Shizuku.removeRequestPermissionResultListener(listener) }
    }
    val preferences = remember { context.getSharedPreferences("gmaps_privacy", 0) }
    var adaptiveReminder by remember { mutableStateOf(!preferences.getBoolean("adaptive_reminded", false)) }
    var secureScreenFallback by remember { mutableStateOf(preferences.getBoolean("secure_screen_fallback", false)) }
    var callerEnabled by remember { mutableStateOf(preferences.getBoolean("caller", false)) }
    var mediaEnabled by remember { mutableStateOf(preferences.getBoolean("media", false)) }
    val contacts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { revision++ }
    val connected = remember(revision) { Shizuku.pingBinder() }
    val granted = remember(revision, connected) { connected && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }
    val battery = remember(revision) { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
    val wifi = remember(revision) { context.applicationContext.getSystemService(WifiManager::class.java).isWifiEnabled }
    val location = remember(revision) { ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED }
    val nearby = remember(revision) { ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED }
    Surface(shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Google Maps navigation", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = destination,
                onValueChange = onDestinationChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Destination (optional — or start in Maps)") },
                singleLine = true,
                enabled = canStart
            )
            Text("Enter a place, address, or share a Google Maps link to RideSync to start two-wheeler navigation automatically. Leave blank to project an already-running Maps route.", style = MaterialTheme.typography.bodySmall)
            Text("Shizuku: " + if (!connected) "start Shizuku" else if (granted) "ready" else "permission needed")
            if (!connected) Text("Start Shizuku first, then return here. Google Maps remains available on your phone.")
            if (connected && !granted) OutlinedButton(onClick = { Shizuku.requestPermission(710); revision++ }) { Text("Allow Shizuku") }
            OutlinedButton(onClick = {
                val dest = destination.trim()
                val uri = if (dest.isNotEmpty()) Uri.parse("google.navigation:q=${Uri.encode(dest)}&mode=l") else Uri.parse("geo:0,0")
                val intent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.maps")
                try { context.startActivity(intent) } catch (_: android.content.ActivityNotFoundException) {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com")))
                }
            }) { Text("Open Google Maps on phone") }
            Text("Battery: " + if (battery) "unrestricted" else "optimization enabled")
            if (!battery) OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + context.packageName))) }) { Text("Allow background operation") }
            Text("Wi-Fi: " + if (wifi) "on" else "off")
            if (!wifi) OutlinedButton(onClick = { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }) { Text("Open Wi-Fi settings") }
            Text("Location: " + if (location) "granted" else "requested when starting")
            Text("Nearby devices: " + if (nearby) "granted" else "requested for bike connection")
            if (adaptiveReminder) {
                Text("Disable Adaptive Connectivity in phone settings if it interrupts the bike Wi-Fi connection.")
                TextButton(onClick = { adaptiveReminder = false; preferences.edit().putBoolean("adaptive_reminded", true).apply() }) { Text("Got it") }
            }
            OutlinedButton(onClick = { contacts.launch(Manifest.permission.READ_CONTACTS) }) { Text("Allow caller names (optional)") }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Show caller information")
                Switch(checked = callerEnabled, onCheckedChange = { callerEnabled = it; preferences.edit().putBoolean("caller", it).apply() })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Show media information")
                Switch(checked = mediaEnabled, onCheckedChange = { mediaEnabled = it; preferences.edit().putBoolean("media", it).apply() })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Power button compatibility")
                Switch(checked = secureScreenFallback, onCheckedChange = { secureScreenFallback = it; preferences.edit().putBoolean("secure_screen_fallback", it).apply() })
            }
            if (secureScreenFallback) Text("Keeps Android awake behind the secure lock screen and blanks the panel. Some devices may not support this.")
            Button(
                onClick = { onBike(destination.trim().takeIf { it.isNotEmpty() }) },
                enabled = canStart && hasBike && granted,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Start Google Maps on bike") }
            OutlinedButton(
                onClick = { onPhone(destination.trim().takeIf { it.isNotEmpty() }) },
                enabled = canStart && granted,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Preview Google Maps on phone (no bike)") }
        }
    }
}

@Composable internal fun GmapsDiagnostics(canStart: Boolean, onVdashDemo: () -> Unit, onVdashMaps: () -> Unit) {
    val granted = Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    Text("Developer loopback")
    OutlinedButton(onClick = onVdashDemo, enabled = canStart, modifier = Modifier.fillMaxWidth()) { Text("Send test pattern to vdash") }
    OutlinedButton(onClick = onVdashMaps, enabled = canStart && granted, modifier = Modifier.fillMaxWidth()) { Text("Send Google Maps to vdash") }
    Text("vdash must listen on this device at 127.0.0.1 ports 2100 and 5100. Google Maps requires Shizuku.")
}
