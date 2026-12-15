package app.ridesync.navigation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import app.ridesync.RideSyncApp
import app.ridesync.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

internal data class PhoneGuidance(
    val maps: OnlineMaps, val center: RoutePoint, val route: OfflineRoute,
    val instruction: String, val remaining: String, val nextMeters: Int?, val state: FixState
)

@Composable
internal fun PhoneNavigation(
    guidance: StateFlow<PhoneGuidance?>, onStop: () -> Unit, onDiagnostics: () -> Unit
) {
    val app = LocalContext.current.applicationContext as RideSyncApp
    val session by app.session.collectAsStateWithLifecycle()
    val current by guidance.collectAsStateWithLifecycle()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val nav = current
    val bike = session.output == OutputTarget.TRIPPER
    var zoom by rememberSaveable { mutableIntStateOf(MAP_ZOOM) }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(Modifier.fillMaxWidth().padding(horizontal=20.dp, vertical=12.dp)) {
            Text(when {
                session.phase == SessionPhase.RECONNECTING -> "Reconnecting to bike…"
                bike -> "Phone + bike"
                else -> "Phone navigation"
            }, color=MaterialTheme.colorScheme.primary, fontSize=14.sp, fontWeight=FontWeight.Medium)
            Text(nav?.instruction ?: "Loading route…", fontSize=22.sp, lineHeight=26.sp,
                fontWeight=FontWeight.SemiBold, maxLines=3)
            if (nav?.nextMeters != null && nav.state == FixState.CURRENT) {
                Text("Next maneuver in ${nav.nextMeters} m", color=Color(0xffb9cbd1), fontSize=15.sp)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
            if (nav != null && lifecycle.isAtLeast(Lifecycle.State.RESUMED) && constraints.maxHeight > 0) {
                val scale = maxOf(constraints.maxWidth, constraints.maxHeight) / 768f
                val width = (constraints.maxWidth / scale).roundToInt().coerceAtLeast(1)
                val height = (constraints.maxHeight / scale).roundToInt().coerceAtLeast(1)
                key(width, height, zoom, nav.maps) { MapSurface(nav, width, height, zoom) }
                Column(Modifier.align(Alignment.CenterEnd).padding(12.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    for (step in listOf(1,-1)) {
                        FilledIconButton(
                            onClick={ zoom += step }, enabled=zoom+step in 13..18,
                            modifier=Modifier.size(48.dp).semantics { contentDescription=if(step>0) "Zoom in" else "Zoom out" },
                            shape=CircleShape, colors=IconButtonDefaults.filledIconButtonColors(
                                containerColor=Color(0xff15232b), contentColor=Color.White)
                        ) { Text(if(step>0) "+" else "−", fontSize=26.sp) }
                    }
                }
                Surface(Modifier.align(Alignment.BottomStart), color=Color(0xe6101418)) {
                    Text("© OpenStreetMap contributors", Modifier.padding(horizontal=8.dp, vertical=3.dp),
                        color=Color.White, fontSize=12.sp)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp, vertical=10.dp),
            verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(nav?.remaining ?: "—", fontSize=22.sp, fontWeight=FontWeight.SemiBold)
                Text("remaining", fontSize=13.sp, color=Color(0xffb9cbd1))
            }
            TextButton(onClick=onDiagnostics) { Text("Diagnostics") }
            Button(onClick=onStop) { Text("Stop") }
        }
    }
}

@Composable
private fun MapSurface(nav: PhoneGuidance, width: Int, height: Int, zoom: Int) {
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    val frame = remember { OnlineMapFrame(nav.maps, scope, width, height, zoom) { revision++ } }
    DisposableEffect(frame) { onDispose { frame.close() } }
    var complete by remember { mutableStateOf(false) }
    LaunchedEffect(complete) {
        while (!complete) { delay(1000); revision++ }
    }
    Canvas(Modifier.fillMaxSize().semantics { contentDescription="Live route map, centered on your last GPS position" }) {
        @Suppress("UNUSED_EXPRESSION")
        revision
        val canvas = drawContext.canvas.nativeCanvas
        val saved = canvas.save()
        try {
            canvas.scale(size.width / width, size.height / height)
            complete = frame.draw(canvas, nav.center, nav.route.points, nav.route.stops.last())
        } finally {
            canvas.restoreToCount(saved)
        }
    }
    if (!complete) Surface(color=Color(0xe6101418)) {
        Text("Waiting for map tiles…", Modifier.padding(8.dp), color=Color.White, fontSize=13.sp)
    }
}
